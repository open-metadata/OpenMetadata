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
"""
Pinecone source methods.

A Pinecone project maps onto the database topology as:

    database  -> the project the API key belongs to
    schemas   -> indexes
    tables    -> namespaces
    columns   -> the record ID, the vector, and the metadata fields found in a
                 sample of the namespace's records

With ``sourceUriField`` set, lineage runs from the storage containers holding
the files the records were embedded from to each namespace.
"""

from __future__ import annotations

import traceback
from typing import TYPE_CHECKING
from uuid import UUID

from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    ConstraintType,
    DataType,
    Table,
    TableConstraint,
)
from metadata.generated.schema.entity.services.connections.database.pineconeConnection import (
    PineconeConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import Markdown, Uuid
from metadata.generated.schema.type.entityLineage import EntitiesEdge
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.delete import delete_entity_from_source
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.step import WorkflowFatalError
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.common_nosql_source import (
    CommonNoSQLSource,
    TableNameAndType,
)
from metadata.ingestion.source.database.pinecone.lineage import (
    ContainerResolver,
    NamespaceSources,
    collect_sources,
    connector_edge_sources,
    drawn_sources,
    is_stale,
    lineage_requests,
)
from metadata.ingestion.source.database.pinecone.models import (
    DENSE_VECTOR_DISPLAY,
    ID_COLUMN,
    SPARSE_VECTOR_DISPLAY,
    VECTOR_COLUMN,
)
from metadata.utils import fqn
from metadata.utils.logger import ingestion_logger

if TYPE_CHECKING:
    from collections.abc import Iterable

    from metadata.generated.schema.api.data.createDatabaseSchema import (
        CreateDatabaseSchemaRequest,
    )
    from metadata.generated.schema.api.data.createTable import CreateTableRequest
    from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
    from metadata.generated.schema.entity.data.table import TableType
    from metadata.ingestion.ometa.ometa_api import OpenMetadata
    from metadata.ingestion.source.database.pinecone.client import PineconeClient
    from metadata.ingestion.source.database.pinecone.models import IndexDescription

logger = ingestion_logger()

DEFAULT_SAMPLE_SIZE = 100
DEFAULT_LINEAGE_RECORD_LIMIT = 1000


def describe_index(index: IndexDescription) -> str:
    if index.spec.serverless:
        location = f"Serverless index on {index.spec.serverless.cloud} {index.spec.serverless.region}"
    elif index.spec.pod:
        location = f"Pod-based index on {index.spec.pod.environment} ({index.spec.pod.pod_type})"
    else:
        location = "Index"
    shape = f"{index.dimension}-dimension {index.vector_type}" if index.dimension else index.vector_type
    description = f"{location}, holding {shape} vectors compared by {index.metric or 'an unknown'} metric."
    if index.embed and index.embed.model:
        description += f" Pinecone embeds records with the `{index.embed.model}` model."
    return description


def vector_column(index: IndexDescription) -> Column:
    if index.is_dense:
        display = f"{DENSE_VECTOR_DISPLAY}({index.dimension})" if index.dimension else DENSE_VECTOR_DISPLAY
        kind = "Dense embedding"
    else:
        display = SPARSE_VECTOR_DISPLAY
        kind = "Sparse embedding"
    return Column(
        name=ColumnName(VECTOR_COLUMN),
        dataType=DataType.ARRAY,
        arrayDataType=DataType.FLOAT,
        dataTypeDisplay=display,
        description=Markdown(f"{kind} of the record. Vector values are not ingested."),
    )


class PineconeSource(CommonNoSQLSource):
    """
    Implements the necessary methods to extract
    Database metadata from Pinecone
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__(config, metadata)
        self.client: PineconeClient = self.connection_obj
        # The indexes of the project being processed, read once per run.
        self._indexes: dict[str, IndexDescription] = {}
        uri_field = self.service_connection.sourceUriField
        self._resolver = ContainerResolver(metadata) if uri_field else None
        # Sources each namespace's records cite, held until its table exists to receive the edges.
        self._namespace_sources: dict[tuple[str, str, str], NamespaceSources] = {}
        # Earlier edges the records no longer support, removed once every namespace has been read.
        self._stale_edges: list[EntitiesEdge] = []
        # Listed record counts by (index, namespace), held from the listing until lineage reads the namespace.
        # Keyed by index, since with threads another index can be listed in between.
        self._record_counts: dict[tuple[str, str], int] = {}
        # Indexes whose namespaces could not be listed, which fail the run once it is done.
        self._unlisted_indexes: list[str] = []

    @classmethod
    def create(cls, config_dict: dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection = config.serviceConnection.root.config if config.serviceConnection else None
        if not isinstance(connection, PineconeConnection):
            raise InvalidSourceException(f"Expected PineconeConnection, but got {connection}")
        return cls(config, metadata)

    @property
    def sample_size(self) -> int:
        return self.service_connection.sampleSize or DEFAULT_SAMPLE_SIZE

    @property
    def records_to_read(self) -> int:
        """Lineage reads past the schema sample, and the two share one read."""
        if self._resolver is None:
            return self.sample_size
        return max(self.sample_size, self.service_connection.lineageRecordLimit or DEFAULT_LINEAGE_RECORD_LIMIT)

    def get_schema_name_list(self) -> list[str]:
        self._indexes = {index.name: index for index in self.client.list_indexes()}
        return sorted(self._indexes)

    def yield_database_schema(self, schema_name: str) -> Iterable[Either[CreateDatabaseSchemaRequest]]:
        index = self._indexes.get(schema_name)
        for either in super().yield_database_schema(schema_name):
            if either.right is not None and index is not None:
                either.right.description = Markdown(describe_index(index))
            yield either

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        index = self._indexes.get(schema_name)
        if index is None:
            return []
        try:
            namespaces = self.client.list_namespaces(index)
        except Exception as exc:
            self._report_unlisted_index(schema_name, exc)
            return []
        if self._resolver is not None:
            self._record_counts.update(
                {(schema_name, namespace.name): namespace.record_count for namespace in namespaces}
            )
        return [TableNameAndType(name=namespace.name) for namespace in namespaces]

    def _report_unlisted_index(self, schema_name: str, error: Exception) -> None:
        """Record an index whose namespaces could not be listed, so its tables are left as they are.

        See ADR:2026-12-08-a-pinecone-namespace-that-cannot-be-read-keeps-its-table.
        """
        schema_fqn = self._fqn(DatabaseSchema, self.context.get().database, schema_name)  # pyright: ignore[reportAttributeAccessIssue]
        self.status.failed(
            StackTraceError(
                name=schema_fqn,
                error=f"Could not list the namespaces of index [{schema_name}], so its tables are kept as they "
                f"are: {error}",
                stackTrace=traceback.format_exc(),
            )
        )
        self._unlisted_indexes.append(schema_name)

    def mark_tables_as_deleted(self):
        """Mark deleted the tables of every index whose namespaces were listed, and of no other.

        A failed listing proves nothing about which namespaces still exist, so the index is left out of
        the sweep rather than vouched for table by table.
        """
        if not self.source_config.markDeletedTables:
            return
        unlisted = set(self._unlisted_indexes)
        database_name = self.context.get().database  # pyright: ignore[reportAttributeAccessIssue]
        for schema_name in self._get_filtered_schema_names(add_to_status=False):
            if schema_name in unlisted:
                logger.info("Not marking the tables of index [%s] deleted: its namespaces were not listed", schema_name)
                continue
            yield from delete_entity_from_source(
                metadata=self.metadata,
                entity_type=Table,
                entity_source_state=self.database_source_state,
                recursive=self.source_config.markDeletedTables,
                params={"databaseSchema": self._fqn(DatabaseSchema, database_name, schema_name)},
            )

    def _iter(self) -> Iterable[Either]:
        """Fail a run that could not list every index's namespaces, whatever the success threshold.

        Raised once the topology is done, after those indexes' tables were kept, because the runner
        only records a producer's exception and reconciles anyway.
        """
        yield from super()._iter()
        if self._unlisted_indexes:
            raise WorkflowFatalError(
                f"The namespaces of indexes [{', '.join(self._unlisted_indexes)}] could not be listed, "
                "so their tables were kept as they were and this run failed."
            )

    def get_table_columns_dict(self, schema_name: str, table_name: str) -> list[dict]:
        index = self._indexes.get(schema_name)
        if index is None:
            return []
        records = self.client.sample_records(index, table_name, self.records_to_read)
        uri_field = self.service_connection.sourceUriField
        if self._resolver is not None and uri_field:
            self._collect_lineage(schema_name, table_name, records, uri_field, self._resolver)
        return [record.as_row() for record in records[: self.sample_size]]

    def _collect_lineage(
        self, schema_name: str, table_name: str, records: list, uri_field: str, resolver: ContainerResolver
    ) -> None:
        sources = collect_sources(records, uri_field, resolver)
        if sources.unresolved:
            example, _ = sources.unresolved.most_common(1)[0]
            logger.info(
                "%d source URIs of namespace [%s.%s] match no ingested container, such as [%s]; ingest the "
                "storage service holding them to get their lineage",
                len(sources.unresolved),
                schema_name,
                table_name,
                example,
            )
        database_name = self.context.get().database  # pyright: ignore[reportAttributeAccessIssue]
        # Absence proves nothing unless every record was read; a short read means the listing ran out.
        listed = self._record_counts.pop((schema_name, table_name), None)
        read_all = listed is not None and listed <= len(records) < self.records_to_read
        if read_all:
            self._stale_edges.extend(self._stale_edges_of(database_name, schema_name, table_name, sources))
        else:
            logger.debug(
                "Read %d records of namespace [%s.%s], not all of them; its earlier lineage is kept",
                len(records),
                schema_name,
                table_name,
            )
        if sources.chunks:
            # The stale check above needed every source; only the most cited become edges.
            self._namespace_sources[(database_name, schema_name, table_name)] = NamespaceSources(
                chunks=drawn_sources(sources)
            )

    def _table_fqn(self, database_name: str, schema_name: str, table_name: str) -> str:
        return self._fqn(Table, database_name, schema_name, table_name)

    def _fqn(self, entity_type: type, database_name: str, schema_name: str, table_name: str | None = None) -> str:
        parts = {
            "service_name": self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
            "database_name": database_name,
            "schema_name": schema_name,
        }
        if table_name is not None:
            parts.update(table_name=table_name, skip_es_search=True)
        built = fqn.build(self.metadata, entity_type=entity_type, **parts)
        if built is None:
            raise ValueError(f"Could not build the fully qualified name of [{schema_name}.{table_name}]")
        return built

    def _stale_edges_of(
        self, database_name: str, schema_name: str, table_name: str, sources: NamespaceSources
    ) -> list[EntitiesEdge]:
        """Edges an earlier run drew into the namespace's table that the records no longer support."""
        table_fqn = self._table_fqn(database_name, schema_name, table_name)
        try:
            stale = self._find_stale_edges(table_fqn, sources)
        except Exception as exc:
            # A failed check only leaves stale edges in place; it must not fail the ingestion.
            logger.warning("Could not check [%s] for stale lineage: %s", table_fqn, exc)
            logger.debug(traceback.format_exc())
            stale = []
        return stale

    def _find_stale_edges(self, table_fqn: str, sources: NamespaceSources) -> list[EntitiesEdge]:
        table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
        if table is None:
            return []
        table_id = model_str(table.id)
        lineage = self.metadata.get_lineage_by_id(entity=Table, entity_id=table_id, up_depth=1, down_depth=0)
        stale = []
        for container_id in connector_edge_sources(lineage, table_id):
            container = self.metadata.get_by_id(entity=Container, entity_id=container_id)
            if container is not None and is_stale(container_id, container.fullPath, sources):
                stale.append(
                    EntitiesEdge(
                        fromEntity=EntityReference(id=Uuid(UUID(container_id)), type="container"),
                        toEntity=EntityReference(id=Uuid(UUID(table_id)), type="table"),
                    )
                )
        return stale

    def get_table_columns(self, schema_name: str, table_name: str) -> list[Column]:
        metadata_columns = [
            column for column in super().get_table_columns(schema_name, table_name) if column.name.root != ID_COLUMN
        ]
        columns = [Column(name=ColumnName(ID_COLUMN), dataType=DataType.STRING)]
        index = self._indexes.get(schema_name)
        clashes = any(column.name.root == VECTOR_COLUMN for column in metadata_columns)
        if index is not None and not clashes:
            columns.append(vector_column(index))
        return columns + metadata_columns

    def get_table_constraints(
        self,
        db_name: str,
        schema_name: str,
        table_name: str,
    ) -> list[TableConstraint] | None:
        return [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=[ID_COLUMN])]

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        schema_name = self.context.get().database_schema  # pyright: ignore[reportAttributeAccessIssue]
        namespace = table_name_and_type[0]
        for either in super().yield_table(table_name_and_type):
            if either.right is not None:
                either.right.description = Markdown(
                    f"Namespace `{namespace}` of index `{schema_name}`. Its columns are the record ID, "
                    f"the vector, and the metadata fields found in up to {self.sample_size} sampled records."
                )
            else:
                # A failed read of the records must not let the end-of-run cleanup mark the table deleted.
                database_name = self.context.get().database  # pyright: ignore[reportAttributeAccessIssue]
                self.database_source_state.add(self._table_fqn(database_name, schema_name, namespace))
            yield either

    def yield_external_table_lineage(self) -> Iterable[Either[AddLineageRequest]]:
        for edge in self._stale_edges:
            source_id, table_id = edge.fromEntity.id.root, edge.toEntity.id.root
            logger.info("Removing stale lineage from container [%s] to table [%s]", source_id, table_id)
            try:
                self.metadata.delete_lineage_edge(edge, raise_on_error=True)
            except Exception as exc:
                # One failed delete must not cost every namespace its lineage; the next run retries it.
                yield Either(  # pyright: ignore[reportCallIssue]
                    left=StackTraceError(
                        name=f"{source_id} -> {table_id}",
                        error=f"Failed to remove stale lineage from container [{source_id}] to table [{table_id}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )
        self._stale_edges.clear()
        uri_field = self.service_connection.sourceUriField
        for (database_name, schema_name, table_name), sources in self._namespace_sources.items():
            table_fqn = self._table_fqn(database_name, schema_name, table_name)
            try:
                table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
                if table is None:
                    logger.debug("Table [%s] not found; skipping its lineage", table_fqn)
                    continue
                for request in lineage_requests(sources, table.id, uri_field):
                    yield Either(right=request)  # pyright: ignore[reportCallIssue]
            except Exception as exc:
                yield Either(  # pyright: ignore[reportCallIssue]
                    left=StackTraceError(
                        name=table_fqn,
                        error=f"Failed to yield lineage for [{table_fqn}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )
        self._namespace_sources.clear()
