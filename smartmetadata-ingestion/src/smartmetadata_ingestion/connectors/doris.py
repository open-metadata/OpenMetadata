# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Doris database connector (metadata + view lineage).

Aligns to Apache OpenMetadata Doris service tile / DorisSource.
"""

from __future__ import annotations

from collections.abc import Iterable
from functools import partial
from typing import Any

from smartmetadata_ingestion.column_helpers import (
    extract_child,
    extract_number,
    parse_complex_column_type,
)
from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import doris_common as doris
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
from smartmetadata_ingestion.connectors.doris_common import map_doris_table_type
from smartmetadata_ingestion.connectors.json_schema import (
    attach_json_schemas_for_schema,
    require_json_sampling_support,
)
from smartmetadata_ingestion.connectors.owners import resolve_owner_names
from smartmetadata_ingestion.connectors.parallel import map_ordered
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.connectors.select import (
    is_configured_schema,
    is_selected,
    is_selected_table,
)
from smartmetadata_ingestion.datatypes import check_col_length, map_doris_type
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


@register_source("doris")
class DorisSource:
    SERVICE_TYPE = "Doris"

    def __init__(
        self,
        config: SourceConfig,
        *,
        reader: doris.CatalogReader | None = None,
        connect=None,
    ) -> None:
        self._config = config
        self._reader = reader or (
            doris.CursorCatalogReader(connect) if connect is not None else None
        )
        self._deferred = DeferredForeignKeys()

    def deferred_table_constraints(self) -> list[DeferredTableConstraints]:
        """Foreign keys held back from create requests, for the post-scan
        patch (ADR:2026-11-25-fk-deferral)."""
        return self._deferred.deferred_tables()

    def prepare(self) -> None:
        doris.run_connection_test(self._config.connection or {})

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
        require_ddl_support(reader, "Doris", enabled=self._config.include_ddl)
        require_json_sampling_support(reader, "Doris", enabled=self._config.extract_json_schema)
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

    def _table_record(
        self,
        table: doris.TableRow,
        *,
        reader: doris.CatalogReader,
        database_name: str,
        schema: doris.SchemaRow,
        constraints: SchemaConstraints,
        schema_fqn: str,
    ) -> TableRecord | None:
        """One table's record, or None when the table is filtered out.

        Runs in a worker thread when ``threads > 1``: it only touches
        this table's rows plus read-only shared state and the
        lock-guarded deferred-keys store.
        """
        table_type = map_doris_table_type(table.table_type)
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
            "Doris",
            schema_name=schema.name,
            table_name=table.name,
            enabled=self._config.include_ddl,
        )
        attach_json_schemas_for_schema(
            reader,
            "Doris",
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
            table_partition=reader.get_table_partition_details(
                table.schema_name, table.name
            ),
        )

    def _service_record(self) -> DatabaseServiceRecord:
        connection = doris.build_service_connection_config(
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

        database, _ = resolve_connection_defaults(self._config.connection or {}, "doris")
        return str(database)

    def _require_reader(self) -> doris.CatalogReader:
        if self._reader is not None:
            return self._reader
        return doris.CursorCatalogReader(doris.doris_connect(self._config.connection or {}))

    def _selected_schemas(
        self, reader: doris.CatalogReader, database_name: str
    ) -> list[doris.SchemaRow]:
        database_schema = (self._config.connection or {}).get("databaseSchema")
        exclude = list(self._config.exclude_schemas) + list(doris.system_schemas())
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
        self, reader: doris.CatalogReader, table: doris.TableRow
    ) -> list[ColumnRecord]:
        columns = []
        for column in reader.list_columns(table.schema_name, table.name):
            raw_type = column.data_type
            data_type = map_doris_type(raw_type)
            array_data_type = None
            children = None
            lowered = raw_type.lower()
            if data_type == "ARRAY":
                element_type = extract_child(lowered)
                if element_type:
                    # Official arr_data_type is _parse_type(element). The
                    # recorded lookup-before-strip correction keeps IPV4
                    # / IPV6 as themselves instead of the official "I".
                    array_data_type = map_doris_type(element_type)
                    if array_data_type == "STRUCT":
                        children = _children_from_complex(element_type)
            elif data_type == "STRUCT":
                children = _children_from_complex(raw_type)
            char_length = _doris_char_length(data_type, raw_type, column.char_length)
            precision = None
            scale = None
            # Official _get_column sets precision/scale when DECIMAL has (p, s).
            if data_type == 'DECIMAL':
                numbers = extract_number(raw_type)
                if len(numbers) == 2:
                    precision, scale = numbers
            columns.append(
                ColumnRecord(
                    name=column.name,
                    constraint=column_constraint_from_nullable(column.is_nullable),
                    data_type=data_type,
                    data_type_display=raw_type,
                    description=column.comment,
                    ordinal_position=column.ordinal_position,
                    data_length=check_col_length(data_type, char_length),
                    array_data_type=array_data_type,
                    children=children,
                    precision=precision,
                    scale=scale,
                )
            )
        return columns


def _as_int(value: Any) -> int | None:
    if value is None:
        return None
    return int(value)


def _doris_char_length(
    mapped_type: str, raw_type: str, catalog_length: Any
) -> int | None:
    # Official _get_column uses extract_number for CHAR/VARCHAR lengths.
    if mapped_type in {"CHAR", "VARCHAR"}:
        numbers = extract_number(raw_type)
        if numbers:
            return numbers[0]
    return _as_int(catalog_length)


def _children_from_complex(type_str: str) -> list[ColumnRecord] | None:
    parsed = parse_complex_column_type(type_str)
    if not parsed or not parsed.get("children"):
        return None
    return [
        _column_from_parsed(ordinal, child)
        for ordinal, child in enumerate(parsed["children"])
    ]


def _column_from_parsed(ordinal: int, parsed: dict[str, Any]) -> ColumnRecord:
    # Official column_from_parsed, with the dataLength gate applied to
    # the mapped type (lengthed types only).
    data_type = str(parsed["dataType"])
    nested = parsed.get("children")
    children = (
        [_column_from_parsed(index, child) for index, child in enumerate(nested)]
        if nested
        else None
    )
    return ColumnRecord(
        name=str(parsed["name"]),
        data_type=data_type,
        data_type_display=parsed.get("dataTypeDisplay"),
        data_length=check_col_length(data_type, _as_int(parsed.get("dataLength"))),
        array_data_type=parsed.get("arrayDataType"),
        children=children,
        precision=_as_int(parsed.get("precision")),
        scale=_as_int(parsed.get("scale")),
        ordinal_position=ordinal,
    )
