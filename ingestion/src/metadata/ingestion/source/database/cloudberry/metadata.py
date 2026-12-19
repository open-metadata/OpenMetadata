#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""Metadata ingestion for Apache Cloudberry."""

import traceback
from collections.abc import Generator, Iterable
from typing import Any

from sqlalchemy import text
from sqlalchemy.engine.reflection import Inspector
from sqlalchemy.exc import SQLAlchemyError

from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    CompressionStrategy,
    CompressionType,
    ConstraintType,
    PartitionColumnDetails,
    PartitionIntervalTypes,
    Table,
    TableConstraint,
    TablePartition,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.cloudberryConnection import (
    CloudberryConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import StackTraceError
from metadata.generated.schema.metadataIngestion.workflow import Source as WorkflowSource
from metadata.ingestion.api.delete import delete_entity_from_source
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.api.topology_runner import PerSourceState
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.cloudberry.connection import SYSTEM_SCHEMAS
from metadata.ingestion.source.database.common_db_source import (
    CommonDbSourceService,
    TableNameAndType,
)
from metadata.ingestion.source.database.common_pg_mappings import (
    INTERVAL_TYPE_MAP,
    RELKIND_MAP,
)
from metadata.ingestion.source.database.database_service import DatabaseServiceTopology
from metadata.utils import fqn
from metadata.utils.filters import validate_regex
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

GET_DATABASES = text("""
    SELECT datname
    FROM pg_catalog.pg_database
    WHERE NOT datistemplate
    ORDER BY datname
""")

GET_CONNECTABLE_DATABASES = text("""
    SELECT datname
    FROM pg_catalog.pg_database
    WHERE datallowconn AND NOT datistemplate
      AND pg_catalog.has_database_privilege(oid, 'CONNECT')
    ORDER BY datname
""")

# The external table view is restricted; the FDW catalog identifies the same relations.
GET_TABLES = text("""
    SELECT c.relname, c.relkind, COALESCE(w.fdwname = 'gp_exttable_fdw', false) AS is_external
    FROM pg_catalog.pg_class c
    JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
    LEFT JOIN pg_catalog.pg_foreign_table f ON f.ftrelid = c.oid
    LEFT JOIN pg_catalog.pg_foreign_server s ON s.oid = f.ftserver
    LEFT JOIN pg_catalog.pg_foreign_data_wrapper w ON w.oid = s.srvfdw
    WHERE n.nspname = :schema AND c.relkind IN ('r', 'p', 'f') AND NOT c.relispartition
""")

GET_PARTITION_KEYS = text("""
    SELECT p.partstrat, a.attname
    FROM pg_catalog.pg_partitioned_table p
    JOIN pg_catalog.pg_class c ON c.oid = p.partrelid
    JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
    CROSS JOIN LATERAL unnest(p.partattrs) WITH ORDINALITY AS k(attnum, position)
    LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = k.attnum
      AND NOT a.attisdropped
    WHERE n.nspname = :schema AND c.relname = :table
    ORDER BY k.position
""")

GET_DISTRIBUTION_KEYS = text("""
    SELECT a.attname
    FROM pg_catalog.gp_distribution_policy p
    JOIN pg_catalog.pg_class c ON c.oid = p.localoid
    JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
    CROSS JOIN LATERAL unnest(p.distkey) WITH ORDINALITY AS k(attnum, position)
    JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = k.attnum
    WHERE n.nspname = :schema AND c.relname = :table AND p.policytype = 'p'
      AND NOT a.attisdropped
    ORDER BY k.position
""")

GET_COMPRESSION = text("""
    SELECT c.relname, a.compresstype, a.compresslevel
    FROM pg_catalog.pg_class c
    JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
    JOIN pg_catalog.pg_am m ON m.oid = c.relam
    LEFT JOIN pg_catalog.pg_appendonly a ON a.relid = c.oid
    WHERE n.nspname = :schema AND c.relkind IN ('r', 'm') AND NOT c.relispartition
      AND m.amname IN ('heap', 'ao_row', 'ao_column')
""")

GET_VIEW_DEFINITION = text("""
    SELECT pg_catalog.pg_get_viewdef(c.oid)
    FROM pg_catalog.pg_class c
    JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = :schema AND c.relname = :table AND c.relkind IN ('v', 'm')
""")

PARTITION_STRATEGIES = {"l": "list", "h": "hash", "r": "range"}
COMPRESSION_FIELDS = {"compressionEnabled": True, "compressionCodec": True, "compressionStrategy": True}
CLOUDBERRY_TOPOLOGY = DatabaseServiceTopology()
CLOUDBERRY_TOPOLOGY.databaseSchema.post_process = [
    *(CLOUDBERRY_TOPOLOGY.databaseSchema.post_process or []),
    "yield_table_compression",
]


class CloudberrySource(CommonDbSourceService):
    service_connection: CloudberryConnection
    topology = CLOUDBERRY_TOPOLOGY
    _complete_table_schemas = PerSourceState(set)
    _failed_table_extractions = PerSourceState(set)

    @classmethod
    def create(cls, config_dict: dict[str, Any], metadata: OpenMetadata, pipeline_name: str | None = None):
        config = WorkflowSource.model_validate(config_dict)
        if config.serviceConnection is None or not isinstance(
            config.serviceConnection.root.config, CloudberryConnection
        ):
            raise InvalidSourceException("Expected a Cloudberry connection")
        return cls(config, metadata)

    def get_database_names_raw(self) -> Iterable[str]:
        if not self.service_connection.ingestAllDatabases:
            yield self.service_connection.database
            return
        yield from self.connection.execute(GET_DATABASES).scalars().all()

    def get_database_names(self) -> Iterable[str]:
        if not self.service_connection.ingestAllDatabases:
            yield self.service_connection.database
            return
        connectable = set(self.connection.execute(GET_CONNECTABLE_DATABASES).scalars())
        for database in self._get_filtered_database_names():
            if database not in connectable:
                logger.warning("Skipping Cloudberry database %s without CONNECT access", database)
                continue
            try:
                self.set_inspector(database)
                _ = self.inspector
            except (SQLAlchemyError, OSError):
                logger.warning("Could not connect to Cloudberry database %s", database, exc_info=True)
                continue
            yield database

    def get_raw_database_schema_names(self) -> Iterable[str]:
        return (
            name
            for name in super().get_raw_database_schema_names()
            if name not in SYSTEM_SCHEMAS and not name.startswith("pg_")
        )

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        for name, kind, external in self.connection.execute(GET_TABLES, {"schema": schema_name}):
            yield TableNameAndType(name=name, type_=TableType.External if external else RELKIND_MAP[kind])

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        # Propagate listing failures so a partial view inventory cannot authorize cleanup.
        yield from super().query_view_names_and_types(schema_name)
        for name in self.inspector.get_materialized_view_names(schema_name) or []:
            yield TableNameAndType(name=name, type_=TableType.MaterializedView)

    def get_tables_name_and_type(self) -> Iterable[tuple[str, TableType]]:
        context = vars(self.context.get())
        schema_fqn = fqn.build(
            self.metadata,
            entity_type=DatabaseSchema,
            service_name=context["database_service"],
            database_name=context["database"],
            schema_name=context["database_schema"],
            skip_es_search=True,
        )
        self._complete_table_schemas.discard(schema_fqn)
        table_filter = self.source_config.tableFilterPattern
        if table_filter:
            validate_regex(table_filter.includes)
            validate_regex(table_filter.excludes)
        yield from super().get_tables_name_and_type() or []
        # Tables and views share the deletion scope, so both inventories must be complete.
        if self.source_config.includeTables and self.source_config.includeViews:
            self._complete_table_schemas.add(schema_fqn)

    def mark_tables_as_deleted(self) -> Generator[Either[DeleteEntity], None, None]:
        context = vars(self.context.get())
        if not context.get("database"):
            raise ValueError("No Database found in the context. We cannot run the table deletion.")
        if self.source_config.markDeletedTables:
            for schema_fqn in self._complete_table_schemas:
                service, database, _ = map(fqn.unquote_name, fqn.split(schema_fqn))
                if (service, database) == (context["database_service"], context["database"]):
                    yield from delete_entity_from_source(
                        metadata=self.metadata,
                        entity_type=Table,
                        entity_source_state=self.database_source_state,
                        recursive=True,
                        params={"databaseSchema": schema_fqn},
                    )

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        table_name, _ = table_name_and_type
        context = vars(self.context.get())
        table_fqn = fqn.build(
            self.metadata,
            entity_type=Table,
            service_name=context["database_service"],
            database_name=context["database"],
            schema_name=context["database_schema"],
            table_name=table_name,
            skip_es_search=True,
        )
        # A failed physical-metadata lookup does not mean the discovered table was dropped.
        self.database_source_state.add(table_fqn)
        self._failed_table_extractions.add(table_fqn)
        for result in super().yield_table(table_name_and_type):
            if result.right is not None:
                self._failed_table_extractions.discard(table_fqn)
            yield result

    def update_table_constraints(
        self,
        table_name: str,
        schema_name: str,
        db_name: str,
        table_constraints: list[TableConstraint] | None,
        foreign_columns: list[dict[str, Any]],
        columns: list[Column],
    ) -> list[TableConstraint]:
        constraints = list(table_constraints or [])
        keys = (
            self.connection.execute(GET_DISTRIBUTION_KEYS, {"schema": schema_name, "table": table_name}).scalars().all()
        )
        if keys:
            constraints.append(TableConstraint(constraintType=ConstraintType.DIST_KEY, columns=list(keys)))
        return super().update_table_constraints(table_name, schema_name, db_name, constraints, foreign_columns, columns)

    def yield_table_compression(self) -> Iterable[Either[Barrier]]:
        # This hook runs on the main thread after schema workers; flush before reading tables to patch.
        yield Either(left=None, right=Barrier(reason="cloudberry_compression_flush"))
        context = vars(self.context.get())
        for schema_fqn in self.schema_entity_source_state:
            service, database, schema = map(fqn.unquote_name, fqn.split(schema_fqn))
            if (service, database) == (context["database_service"], context["database"]):
                try:
                    yield from self._patch_schema_compression(schema)
                except Exception as exc:
                    yield Either(
                        left=StackTraceError(
                            name=schema_fqn,
                            error=f"Could not read Cloudberry schema compression: {exc}",
                            stackTrace=traceback.format_exc(),
                        ),
                        right=None,
                    )

    def _patch_schema_compression(self, schema_name: str) -> Iterable[Either[Barrier]]:
        context = vars(self.context.get())
        for name, codec, level in self._read_schema_compression(schema_name):
            table_fqn = fqn.build(
                self.metadata,
                entity_type=Table,
                service_name=context["database_service"],
                database_name=context["database"],
                schema_name=schema_name,
                table_name=name,
                skip_es_search=True,
            )
            if not table_fqn or table_fqn not in self.database_source_state:
                continue
            try:
                self._patch_table_compression(table_fqn, codec, level)
            except Exception as exc:
                yield Either(
                    left=StackTraceError(
                        name=table_fqn,
                        error=f"Could not update Cloudberry table compression: {exc}",
                        stackTrace=traceback.format_exc(),
                    ),
                    right=None,
                )

    def _read_schema_compression(self, schema_name: str) -> list[tuple[str, str | None, int | None]]:
        # Release the catalog connection before making HTTP requests; closing also rolls back failed reads.
        with self.engine.connect() as connection:
            return [
                (name, codec, level)
                for name, codec, level in connection.execute(GET_COMPRESSION, {"schema": schema_name})
            ]

    def _patch_table_compression(self, table_fqn: str, codec: str | None, level: int | None) -> None:
        table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
        if table is None:
            if table_fqn in self._failed_table_extractions:
                return
            raise ValueError(f"Cloudberry table {table_fqn} was not persisted before compression metadata")
        updated = table.model_copy(deep=True)
        updated.compressionEnabled = bool(codec and codec != "none")
        updated.compressionCodec = codec if updated.compressionEnabled else None
        updated.compressionStrategy = (
            CompressionStrategy(
                compressionType=CompressionType.MANUAL,
                # Cloudberry permits ZSTD levels up to 19; OpenMetadata represents only 1-9.
                compressionLevel=level if level is not None and 1 <= level <= 9 else None,
            )
            if updated.compressionEnabled
            else None
        )
        self.metadata.patch(
            entity=Table,
            source=table,
            destination=updated,
            allowed_fields=COMPRESSION_FIELDS,
            skip_on_failure=False,
        )

    def get_table_partition_details(
        self, table_name: str, schema_name: str, inspector: Inspector
    ) -> tuple[bool, TablePartition | None]:
        keys = self.connection.execute(GET_PARTITION_KEYS, {"schema": schema_name, "table": table_name}).all()
        if not keys:
            return False, None
        if any(column is None for _, column in keys):
            return True, None
        columns = [
            PartitionColumnDetails(
                columnName=column,
                intervalType=INTERVAL_TYPE_MAP.get(
                    PARTITION_STRATEGIES.get(strategy, ""), PartitionIntervalTypes.COLUMN_VALUE
                ),
            )
            for strategy, column in keys
        ]
        return True, TablePartition(columns=columns)

    def get_schema_definition(
        self, table_type: TableType, table_name: str, schema_name: str, inspector: Inspector
    ) -> str | None:
        if table_type not in (TableType.View, TableType.MaterializedView):
            return super().get_schema_definition(table_type, table_name, schema_name, inspector)
        # Qualify user relations in the deparsed SQL for lineage across schemas.
        with self.engine.connect().execution_options(isolation_level="READ COMMITTED") as conn, conn.begin():
            conn.exec_driver_sql("SET LOCAL search_path = pg_catalog")
            return conn.execute(GET_VIEW_DEFINITION, {"schema": schema_name, "table": table_name}).scalar_one_or_none()
