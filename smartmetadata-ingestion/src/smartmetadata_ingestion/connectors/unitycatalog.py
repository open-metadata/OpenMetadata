# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Unity Catalog database connector (metadata + view lineage + metric-view flag).

Aligns to Apache OpenMetadata Unity Catalog service tile / UnitycatalogSource.
Separate from Databricks — not a subset.
"""

from __future__ import annotations

from collections.abc import Iterable
from functools import partial
from typing import TYPE_CHECKING, Any

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import databricks_common as dbx
from smartmetadata_ingestion.connectors.constraints import (
    SchemaConstraints,
    column_constraint_from_nullable,
    schema_constraints_for_database_schema,
)
from smartmetadata_ingestion.connectors.ddl import (
    require_ddl_support,
    table_ddl_for_database_schema,
)
from smartmetadata_ingestion.connectors.json_schema import (
    attach_json_schemas_for_database_schema,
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
from smartmetadata_ingestion.connectors.table_types import map_table_type
from smartmetadata_ingestion.connectors.tags import (
    UNITY_CATALOG_TAG_MAPPING,
    TagCollector,
)
from smartmetadata_ingestion.connectors.unitycatalog_incremental import (
    UnityCatalogIncrementalTableProcessor,
)
from smartmetadata_ingestion.datatypes import check_col_length, map_databricks_type
from smartmetadata_ingestion.fqn import build_fqn, quote_name
from smartmetadata_ingestion.records import (
    ColumnRecord,
    DatabaseRecord,
    DatabaseServiceRecord,
    SchemaRecord,
    TableRecord,
    WorkflowRecord,
)

if TYPE_CHECKING:
    from smartmetadata_ingestion.incremental import ResolvedIncremental


@register_source("unitycatalog")
class UnityCatalogSource:
    SERVICE_TYPE = "UnityCatalog"

    def __init__(
        self,
        config: SourceConfig,
        *,
        reader: dbx.CatalogReader | None = None,
        connect=None,
        incremental: ResolvedIncremental | None = None,
    ) -> None:
        self._config = config
        self._reader = reader or (
            dbx.CursorCatalogReader(connect) if connect is not None else None
        )
        self._incremental = incremental
        self._deleted_table_fqns: list[str] = []
        self._processors: dict[str, UnityCatalogIncrementalTableProcessor] = {}

    def prepare(self) -> None:
        # Official UnityCatalogConnection requires hostPort + authType; httpPath optional.
        dbx.run_connection_test(self._config.connection or {}, require_http_path=False)

    def close(self) -> None:
        return None

    def deleted_table_fqns(self) -> list[str]:
        """FQNs of tables the incremental detection reported as
        dropped (and not re-created) during this run (empty on a
        full run)."""
        return list(self._deleted_table_fqns)

    @property
    def include_metric_views(self) -> bool:
        raw = self._config.connection or {}
        if "includeMetricViews" in raw:
            return bool(raw["includeMetricViews"])
        return True

    def produce(self) -> Iterable[WorkflowRecord]:
        yield self._service_record()
        reader = self._require_reader()
        require_ddl_support(reader, "UnityCatalog", enabled=self._config.include_ddl)
        require_json_sampling_support(
            reader, "UnityCatalog", enabled=self._config.extract_json_schema
        )
        for database in self._selected_databases(reader):
            schemas = self._selected_schemas(reader, database.name)
            # Native tags of this catalog, defined before the entities
            # they label (pin unitycatalog/metadata.py yield_tag,
            # gated on includeTags).
            collector = dbx.collect_catalog_tags(
                reader,
                service_name=self._config.service_name,
                database_name=database.name,
                schemas=schemas,
                mapping=UNITY_CATALOG_TAG_MAPPING,
                include_tags=self._config.include_tags,
            )
            if collector is not None:
                yield from collector.definitions()
            database_fqn = build_fqn(self._config.service_name, database.name)
            self._build_incremental_processor(reader, database.name)
            yield DatabaseRecord(
                name=database.name,
                service=self._config.service_name,
                tags=collector.labels_for(database_fqn) if collector is not None else [],
            )
            for schema in schemas:
                schema_fqn = build_fqn(self._config.service_name, database.name, schema.name)
                yield SchemaRecord(
                    name=schema.name,
                    database=database_fqn,
                    tags=collector.labels_for(schema_fqn) if collector is not None else [],
                )
                self._record_deleted_tables(database.name, schema.name)
                constraints = schema_constraints_for_database_schema(
                    reader,
                    database.name,
                    service_name=self._config.service_name,
                    schema_name=schema.name,
                )
                for record in map_ordered(
                    self._tables_for_schema(reader, database.name, schema.name),
                    partial(
                        self._table_record,
                        reader=reader,
                        database_name=database.name,
                        schema=schema,
                        constraints=constraints,
                        schema_fqn=schema_fqn,
                        tags=collector,
                    ),
                    workers=self._config.threads,
                ):
                    if record is not None:
                        yield record

    def _build_incremental_processor(
        self, reader: dbx.CatalogReader, catalog: str
    ) -> None:
        """Build the change/delete detector for one catalog.

        On an incremental run the ``information_schema`` + audit
        detection replaces the full table listing: only changed
        tables are produced, and tables deleted without being
        re-created are recorded for the workflow's delete step
        instead (official ``UnityCatalogIncrementalTableProcessor``).
        """
        if self._incremental is None or not self._incremental.enabled:
            return
        start_ms = self._incremental.start_timestamp_ms
        if start_ms is None:
            return
        processor = UnityCatalogIncrementalTableProcessor(
            query_changed=reader.list_changed_tables,
            query_deleted=reader.list_deleted_tables,
        )
        processor.set_table_map(catalog, start_ms)
        self._processors[catalog] = processor

    def _record_deleted_tables(self, catalog: str, schema: str) -> None:
        """Record dropped-not-recreated tables for one schema."""
        processor = self._processors.get(catalog)
        if processor is None:
            return
        deleted = processor.get_deleted(schema) - processor.get_changed(schema)
        for table_name in sorted(deleted):
            self._deleted_table_fqns.append(
                build_fqn(
                    self._config.service_name, catalog, schema, table_name
                )
            )

    def _tables_for_schema(
        self, reader: dbx.CatalogReader, catalog: str, schema: str
    ) -> list[dbx.TableRow]:
        tables = list(reader.list_tables(catalog, schema))
        processor = self._processors.get(catalog)
        if processor is None:
            return tables
        changed = processor.get_changed(schema)
        return [table for table in tables if table.name in changed]

    def _table_record(
        self,
        table: dbx.TableRow,
        *,
        reader: dbx.CatalogReader,
        database_name: str,
        schema: dbx.SchemaRow,
        constraints: SchemaConstraints,
        schema_fqn: str,
        tags: TagCollector | None = None,
    ) -> TableRecord | None:
        """One table's record, or None when the table is filtered out.

        Runs in a worker thread when ``threads > 1``: it only touches
        this table's rows plus read-only shared state.
        """
        table_type = map_table_type(table.table_type)
        if (
            not self.include_metric_views
            and str(table.table_type).upper() == "METRIC_VIEW"
        ):
            return None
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
        ddl = table_ddl_for_database_schema(
            reader,
            "UnityCatalog",
            database_name,
            schema_name=schema.name,
            table_name=table.name,
            enabled=self._config.include_ddl,
        )
        attach_json_schemas_for_database_schema(
            reader,
            "UnityCatalog",
            database_name,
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
        table_fqn = f"{schema_fqn}.{quote_name(table.name)}"
        if tags is not None:
            for column in columns:
                column.tags = tags.labels_for(
                    f"{table_fqn}.{quote_name(column.name)}"
                )
        return TableRecord(
            name=table.name,
            database_schema=schema_fqn,
            table_type=table_type,
            description=table.comment,
            columns=columns,
            table_constraints=constraints.for_table(table.name),
            owner_names=owner_names,
            schema_definition=ddl,
            tags=tags.labels_for(table_fqn) if tags is not None else [],
        )

    def _service_record(self) -> DatabaseServiceRecord:
        connection = dbx.build_service_connection_config(
            service_type=self.SERVICE_TYPE,
            raw=self._config.connection or {},
        )
        return DatabaseServiceRecord(
            name=self._config.service_name,
            service_type=self.SERVICE_TYPE,
            display_name=self._config.service_display_name,
            connection=connection,
        )

    def _require_reader(self) -> dbx.CatalogReader:
        if self._reader is not None:
            return self._reader
        return dbx.CursorCatalogReader(dbx.databricks_connect(self._config.connection or {}))

    def _include_databases(self) -> list[str]:
        if self._config.include_databases:
            return list(self._config.include_databases)
        catalog = (self._config.connection or {}).get("catalog")
        return [str(catalog)] if catalog else []

    def _selected_databases(self, reader: dbx.CatalogReader) -> list[dbx.DatabaseRow]:
        exclude = list(self._config.exclude_databases) + list(dbx.system_catalogs())
        return [
            database
            for database in reader.list_databases()
            if is_selected(
                database.name,
                include=self._include_databases(),
                exclude=exclude,
                fqn=build_fqn(self._config.service_name, database.name),
                use_fqn=self._config.use_fqn_for_filtering,
            )
        ]

    def _selected_schemas(
        self, reader: dbx.CatalogReader, database: str
    ) -> list[dbx.SchemaRow]:
        database_schema = (self._config.connection or {}).get("databaseSchema")
        exclude = list(self._config.exclude_schemas) + list(dbx.system_schemas())
        return [
            row
            for row in reader.list_schemas(database)
            if is_configured_schema(row.name, database_schema)
            and is_selected(
                row.name,
                include=self._config.include_schemas,
                exclude=exclude,
                fqn=build_fqn(self._config.service_name, database, row.name),
                use_fqn=self._config.use_fqn_for_filtering,
            )
        ]

    def _columns(
        self, reader: dbx.CatalogReader, table: dbx.TableRow
    ) -> list[ColumnRecord]:
        columns = []
        for column in reader.list_columns(
            table.database_name, table.schema_name, table.name
        ):
            data_type = map_databricks_type(column.data_type)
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
