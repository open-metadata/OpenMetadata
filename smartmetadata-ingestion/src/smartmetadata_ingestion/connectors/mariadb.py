# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""MariaDB database connector (metadata + view lineage).

Aligns to Apache OpenMetadata MariaDB service tile / MariaDBSource.
"""

from __future__ import annotations

from collections.abc import Iterable
from functools import partial
from typing import Any

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import mariadb_common as mariadb
from smartmetadata_ingestion.connectors.constraints import (
    DeferredForeignKeys,
    DeferredTableConstraints,
    SchemaConstraints,
    column_constraint_from_nullable,
    schema_constraints_for_schema,
)
from smartmetadata_ingestion.connectors.ddl import (
    require_ddl_support,
    table_ddl_for_schema,
)
from smartmetadata_ingestion.connectors.json_schema import (
    attach_json_schemas_for_schema,
    require_json_sampling_support,
)
from smartmetadata_ingestion.connectors.owners import (
    owner_names_resolver,
    resolve_owner_names,
)
from smartmetadata_ingestion.connectors.parallel import map_ordered
from smartmetadata_ingestion.connectors.procedures import procedures_for_schema
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.connectors.select import (
    is_configured_schema,
    is_selected,
    is_selected_table,
)
from smartmetadata_ingestion.connectors.table_types import map_table_type
from smartmetadata_ingestion.datatypes import check_col_length, map_mysql_type
from smartmetadata_ingestion.fqn import build_fqn, quote_name
from smartmetadata_ingestion.records import (
    ColumnRecord,
    DatabaseRecord,
    DatabaseServiceRecord,
    SchemaRecord,
    TableRecord,
    WorkflowRecord,
    life_cycle_from_ms,
)


@register_source("mariadb")
class MariaDBSource:
    SERVICE_TYPE = "MariaDB"

    def __init__(
        self,
        config: SourceConfig,
        *,
        reader: mariadb.CatalogReader | None = None,
        connect=None,
    ) -> None:
        self._config = config
        self._reader = reader or (
            mariadb.CursorCatalogReader(connect) if connect is not None else None
        )
        self._deferred = DeferredForeignKeys()

    def deferred_table_constraints(self) -> list[DeferredTableConstraints]:
        """Foreign keys held back from create requests, for the post-scan
        patch (ADR:2026-11-25-fk-deferral)."""
        return self._deferred.deferred_tables()

    def prepare(self) -> None:
        mariadb.run_connection_test(self._config.connection or {})

    def close(self) -> None:
        return None

    def produce(self) -> Iterable[WorkflowRecord]:
        yield self._service_record()
        database_name = self._database_name()
        if not is_selected(
            database_name,
            include=self._config.include_databases,
            exclude=self._config.exclude_databases,
            fqn=build_fqn(self._config.service_name, database_name),
            use_fqn=self._config.use_fqn_for_filtering,
        ):
            # A filtered-out single database yields the service
            # record only: nothing below it was listed.
            return
        yield DatabaseRecord(name=database_name, service=self._config.service_name)
        reader = self._require_reader()
        require_ddl_support(reader, "MariaDB", enabled=self._config.include_ddl)
        require_json_sampling_support(reader, "MariaDB", enabled=self._config.extract_json_schema)
        for schema in self._selected_schemas(reader, database_name):
            database_fqn = build_fqn(self._config.service_name, database_name)
            yield SchemaRecord(name=schema.name, database=database_fqn)
            schema_fqn = build_fqn(self._config.service_name, database_name, schema.name)
            constraints = schema_constraints_for_schema(
                reader,
                service_name=self._config.service_name,
                database_name=database_name,
                schema_name=schema.name,
            )
            for record in map_ordered(
                reader.list_tables(schema.name),
                partial(
                    self._table_record,
                    reader=reader,
                    database_name=database_name,
                    schema=schema,
                    constraints=constraints,
                    schema_fqn=schema_fqn,
                ),
                workers=self._config.threads,
            ):
                if record is not None:
                    yield record
            yield from procedures_for_schema(
                reader,
                schema_fqn=schema_fqn,
                schema_name=schema.name,
                include=self._config.include_stored_procedures,
                exclude=self._config.exclude_stored_procedures,
                enabled=self._config.include_stored_procedures_enabled,
                use_fqn=self._config.use_fqn_for_filtering,
                owner_names_for=owner_names_resolver(
                    self._config.owner_config,
                    service_name=self._config.service_name,
                    database_name=database_name,
                    schema_name=schema.name,
                ),
            )

    def _table_record(
        self,
        table: mariadb.TableRow,
        *,
        reader: mariadb.CatalogReader,
        database_name: str,
        schema: mariadb.SchemaRow,
        constraints: SchemaConstraints,
        schema_fqn: str,
    ) -> TableRecord | None:
        """One table's record, or None when the table is filtered out.

        Runs in a worker thread when ``threads > 1``: it only touches
        this table's rows plus read-only shared state and the
        lock-guarded deferred-keys store.
        """
        table_type = map_table_type(table.table_type)
        if not is_selected_table(
            table.name,
            table_type,
            include_tables=self._config.include_tables,
            exclude_tables=self._config.exclude_tables,
            include_views=self._config.include_views,
            include_tables_enabled=self._config.include_tables_enabled,
            fqn=f"{schema_fqn}.{quote_name(table.name)}",
            use_fqn=self._config.use_fqn_for_filtering,
        ):
            return None
        columns = self._columns(reader, table)
        constraints.apply(table.name, columns)
        # Foreign keys stay out of the create request: the server
        # rejects a create whose referred table is not cataloged
        # yet, and the referred table may land later in this run
        # (ADR:2026-11-25-fk-deferral). The held-back keys are
        # patched on after the scan, once every table has landed.
        table_fqn = f"{schema_fqn}.{quote_name(table.name)}"
        table_constraints = self._deferred.hold_foreign_keys(
            table_fqn, constraints.for_table(table.name)
        )
        ddl = table_ddl_for_schema(
            reader,
            "MariaDB",
            schema_name=schema.name,
            table_name=table.name,
            enabled=self._config.include_ddl,
        )
        attach_json_schemas_for_schema(
            reader,
            "MariaDB",
            schema.name,
            table.name,
            columns,
            self._config,
        )
        owner_names = resolve_owner_names(
            self._config.owner_config,
            service_name=self._config.service_name,
            database_name=database_name,
            schema_name=schema.name,
            entity_name=table.name,
        )
        return TableRecord(
            name=table.name,
            database_schema=schema_fqn,
            table_type=table_type,
            description=table.comment,
            columns=columns,
            table_constraints=table_constraints,
            owner_names=owner_names,
            schema_definition=ddl,
            life_cycle=life_cycle_from_ms(table.created_ms, table.updated_ms),
        )

    def _service_record(self) -> DatabaseServiceRecord:
        connection = mariadb.build_service_connection_config(
            raw=self._config.connection or {},
        )
        return DatabaseServiceRecord(
            name=self._config.service_name,
            service_type=self.SERVICE_TYPE,
            display_name=self._config.service_display_name,
            connection=connection,
        )

    def _database_name(self) -> str:
        from smartmetadata_ingestion.naming import resolve_connection_defaults

        database, _ = resolve_connection_defaults(self._config.connection or {}, "mariadb")
        return str(database)

    def _require_reader(self) -> mariadb.CatalogReader:
        if self._reader is not None:
            return self._reader
        return mariadb.CursorCatalogReader(mariadb.mariadb_connect(self._config.connection or {}))

    def _selected_schemas(
        self, reader: mariadb.CatalogReader, database_name: str
    ) -> list[mariadb.SchemaRow]:
        database_schema = (self._config.connection or {}).get("databaseSchema")
        exclude = list(self._config.exclude_schemas) + list(mariadb.system_schemas())
        return [
            schema
            for schema in reader.list_schemas()
            if is_configured_schema(schema.name, database_schema)
            and is_selected(
                schema.name,
                include=self._config.include_schemas,
                exclude=exclude,
                fqn=build_fqn(self._config.service_name, database_name, schema.name),
                use_fqn=self._config.use_fqn_for_filtering,
            )
        ]

    def _columns(
        self, reader: mariadb.CatalogReader, table: mariadb.TableRow
    ) -> list[ColumnRecord]:
        columns = []
        for column in reader.list_columns(table.schema_name, table.name):
            data_type = map_mysql_type(column.data_type)
            columns.append(
                ColumnRecord(
                    name=column.name,
                    constraint=column_constraint_from_nullable(column.is_nullable),
                    data_type=data_type,
                    data_type_display=column.data_type,
                    description=column.comment,
                    ordinal_position=column.ordinal_position,
                    data_length=check_col_length(data_type, _as_int(column.char_length)),
                )
            )
        return columns


def _as_int(value: Any) -> int | None:
    if value is None:
        return None
    return int(value)
