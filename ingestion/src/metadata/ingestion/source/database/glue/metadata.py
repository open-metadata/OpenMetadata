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
Glue source methods.
"""

import traceback
from collections.abc import Iterable
from typing import TYPE_CHECKING, Any, cast

from metadata.generated.schema.api.data.createDatabase import CreateDatabaseRequest
from metadata.generated.schema.api.data.createDatabaseSchema import (
    CreateDatabaseSchemaRequest,
)
from metadata.generated.schema.api.data.createStoredProcedure import (
    CreateStoredProcedureRequest,
)
from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    FileFormat,
    PartitionColumnDetails,
    PartitionIntervalTypes,
    Table,
    TablePartition,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.glueConnection import (
    GlueConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,  # noqa: TC001
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import (
    EntityExtension,
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SqlQuery,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.topology import TopologyNode
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
)
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.ingestion.source.database.column_type_parser import (
    NUMERIC_TYPES_SUPPORTING_PRECISION,
    ColumnTypeParser,
)
from metadata.ingestion.source.database.custom_property_extension_mixin import (
    CustomPropertyExtensionMixin,
)
from metadata.ingestion.source.database.database_service import (
    DatabaseServiceSource,
    DatabaseServiceTopology,
)
from metadata.ingestion.source.database.external_table_lineage_mixin import (
    ExternalTableLineageMixin,
)
from metadata.ingestion.source.database.glue.connection import TABLE_NAME_MAX_LENGTH, GlueFilters
from metadata.ingestion.source.database.glue.data_quality import GlueDataQualityMixin
from metadata.ingestion.source.database.glue.models import Column as GlueColumn
from metadata.ingestion.source.database.glue.models import (
    DatabasePage,
    GlueTable,
    StorageDetails,
    TablePage,
    TableParameters,
)
from metadata.ingestion.source.database.glue.utils import get_schema_definition
from metadata.ingestion.source.database.stored_procedures_mixin import QueryByProcedure
from metadata.utils import fqn
from metadata.utils.filters import filter_by_database, filter_by_schema, filter_by_table
from metadata.utils.logger import ingestion_logger

if TYPE_CHECKING:
    from metadata.ingestion.connections.connection import BaseConnection
    from metadata.ingestion.source.database.glue.connection import GlueConnection as GlueClientConnection


logger = ingestion_logger()


class GlueServiceTopology(DatabaseServiceTopology):
    """Data Quality test cases point at tables, so they are ingested once every table is."""

    root: TopologyNode = DatabaseServiceTopology.model_fields["root"].default.model_copy(
        update={
            "post_process": [
                *DatabaseServiceTopology.model_fields["root"].default.post_process,
                "yield_glue_data_quality",
            ]
        }
    )


class GlueSource(
    GlueDataQualityMixin,
    ExternalTableLineageMixin,
    CustomPropertyExtensionMixin,
    DatabaseServiceSource,
):
    """
    Implements the necessary methods to extract
    Database metadata from Glue Source
    """

    topology = GlueServiceTopology()

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__()
        self.config = config
        self.source_config: DatabaseServiceMetadataPipeline = self.config.sourceConfig.config
        self.metadata = metadata
        self.service_connection = cast("GlueConnection", self.config.serviceConnection.root.config)  # pyright: ignore[reportOptionalMemberAccess]
        self._connection = create_connection(self.service_connection)
        self.glue_filters = GlueFilters.of_pipeline(
            self.service_connection, self.source_config, self.config.serviceName
        )
        # The startup test connection must probe what this pipeline ingests, not the connection's defaults.
        cast("GlueClientConnection", self._connection).scope_to(self.glue_filters)
        self.glue = cast("BaseConnection", self._connection).client

        self.schema_description_map = {}
        self.schema_catalog_id_map = {}
        # A Glue database name can repeat across catalogs; the single-value map above keeps only the last.
        self.schema_catalog_ids: dict[str, set[str]] = {}
        self.external_location_map = {}
        self._init_custom_properties()
        with close_on_failure(self._connection):
            self.test_connection()

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: GlueConnection = config.serviceConnection.root.config
        if not isinstance(connection, GlueConnection):
            raise InvalidSourceException(f"Expected GlueConnection, but got {connection}")
        return cls(config, metadata)

    def _get_glue_database_and_schemas(self):
        paginator = self.glue.get_paginator("get_databases")
        paginator_response = paginator.paginate()
        for page in paginator_response:
            yield DatabasePage(**page)

    def _get_glue_tables(self):
        schema_name = self.context.get().database_schema
        paginator = self.glue.get_paginator("get_tables")
        # Name the schema's own catalog. Defaulting to the caller's catalog reads the
        # wrong tables, or none, for a schema that came from another one.
        paginate_args = {"DatabaseName": schema_name}
        catalog_id = self.schema_catalog_id_map.get(schema_name)
        if catalog_id:
            paginate_args["CatalogId"] = catalog_id
        paginator_response = paginator.paginate(**paginate_args)
        for page in paginator_response:
            yield TablePage(**page)

    def get_database_names(self) -> Iterable[str]:
        """
        Default case with a single database.

        It might come informed - or not - from the source.

        Sources with multiple databases should overwrite this and
        apply the necessary filters.

        Catalog ID -> Database
        """
        if self.service_connection.databaseName:
            yield self.service_connection.databaseName
        else:
            database_names = set()
            for page in self._get_glue_database_and_schemas() or []:
                for schema in page.DatabaseList:
                    try:
                        database_fqn = fqn.build(
                            self.metadata,
                            entity_type=Database,
                            service_name=self.context.get().database_service,
                            database_name=schema.CatalogId,
                        )
                        if filter_by_database(
                            self.config.sourceConfig.config.databaseFilterPattern,  # pyright: ignore[reportAttributeAccessIssue]
                            database_fqn if self.config.sourceConfig.config.useFqnForFiltering else schema.CatalogId,  # pyright: ignore[reportAttributeAccessIssue]
                        ):
                            self.status.filter(
                                database_fqn,
                                "Database (Catalog ID) Filtered Out",
                            )
                            continue
                        if schema.CatalogId in database_names:
                            continue
                        database_names.add(schema.CatalogId)
                    except Exception as exc:
                        self.status.failed(
                            StackTraceError(
                                name=schema.CatalogId,
                                error=f"Unexpected exception to get database name [{schema.CatalogId}]: {exc}",
                                stackTrace=traceback.format_exc(),
                            )
                        )

            yield from database_names

    def yield_database(self, database_name: str) -> Iterable[Either[CreateDatabaseRequest]]:
        """
        From topology.
        Prepare a database request and pass it to the sink
        """
        database_request = CreateDatabaseRequest(
            name=database_name,
            service=self.context.get().database_service,
        )
        yield Either(right=database_request)
        self.register_record_database_request(database_request=database_request)

    def get_database_schema_names(self) -> Iterable[str]:
        """
        return schema names

        Without databaseName the OpenMetadata database is the Glue Catalog ID, so a
        schema from another catalog belongs to a different database. databaseName only
        labels the single database we create, so every visible Glue database is one of
        its schemas.
        """
        database_name = self.context.get().database
        custom_database_name = self.service_connection.databaseName
        catalog_ids_seen = set()
        for page in self._get_glue_database_and_schemas() or []:
            for schema in page.DatabaseList:
                try:
                    if not custom_database_name and schema.CatalogId != database_name:
                        continue
                    schema_fqn = fqn.build(
                        self.metadata,
                        entity_type=DatabaseSchema,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=schema.Name,
                    )
                    if filter_by_schema(
                        self.config.sourceConfig.config.schemaFilterPattern,  # pyright: ignore[reportAttributeAccessIssue]
                        schema_fqn if self.config.sourceConfig.config.useFqnForFiltering else schema.Name,  # pyright: ignore[reportAttributeAccessIssue]
                    ):
                        self.status.filter(schema_fqn, "Schema Filtered Out")
                        continue
                    if schema.Description:
                        self.schema_description_map[schema.Name] = Markdown(schema.Description)
                    if schema.CatalogId:
                        self.schema_catalog_id_map[schema.Name] = schema.CatalogId
                        self.schema_catalog_ids.setdefault(schema.Name, set()).add(schema.CatalogId)
                        catalog_ids_seen.add(schema.CatalogId)
                    yield schema.Name
                except Exception as exc:
                    self.status.failed(
                        StackTraceError(
                            name=schema.Name,
                            error=f"Unexpected exception to get database schema [{schema.Name}]: {exc}",
                            stackTrace=traceback.format_exc(),
                        )
                    )
        if len(catalog_ids_seen) > 1:
            self.status.warning(
                database_name,
                "AWS returned Glue databases from more than one catalog "
                f"({', '.join(sorted(catalog_ids_seen))}), and all of them were "
                f"ingested into '{database_name}' because the 'Database Name' field is set on this service. "
                "If two of those Glue databases share a name, one overwrites the other and its tables go missing. "
                "Clear the 'Database Name' field to get one OpenMetadata database per AWS catalog instead.",
            )

    def yield_database_schema(self, schema_name: str) -> Iterable[Either[CreateDatabaseSchemaRequest]]:
        """
        From topology.
        Prepare a database schema request and pass it to the sink
        """
        schema_request = CreateDatabaseSchemaRequest(
            name=EntityName(schema_name),
            description=self.schema_description_map.get(schema_name),
            database=FullyQualifiedEntityName(
                fqn.build(
                    metadata=self.metadata,
                    entity_type=Database,
                    service_name=self.context.get().database_service,
                    database_name=self.context.get().database,
                )
            ),
            sourceUrl=self.get_source_url(
                database_name=self.context.get().database,
                schema_name=schema_name,
            ),
        )
        yield Either(right=schema_request)
        self.register_record_schema_request(schema_request=schema_request)

    def get_tables_name_and_type(self) -> Iterable[tuple[str, str]] | None:
        """
        Handle table and views.

        Fetches them up using the context information and
        the inspector set when preparing the db.

        :return: tables or views, depending on config
        """
        schema_name = self.context.get().database_schema

        for page in self._get_glue_tables():
            for table in page.TableList:
                try:
                    table_name = table.Name
                    table_name = self.standardize_table_name(schema_name, table_name)
                    # Glue types a view as VIRTUAL_VIEW whatever the table format underneath is,
                    # so this stays the one answer to "is this a view" that the source works from.
                    is_view = table.TableType == "VIRTUAL_VIEW"
                    if is_view and not self.source_config.includeViews:
                        logger.debug("Skipping view [%s]: includeViews is off", table_name)
                        continue
                    if not is_view and not self.source_config.includeTables:
                        logger.debug("Skipping table [%s]: includeTables is off", table_name)
                        continue
                    table_fqn = fqn.build(
                        self.metadata,
                        entity_type=Table,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=self.context.get().database_schema,
                        table_name=table_name,
                    )
                    if filter_by_table(
                        self.config.sourceConfig.config.tableFilterPattern,  # pyright: ignore[reportAttributeAccessIssue]
                        table_fqn if self.config.sourceConfig.config.useFqnForFiltering else table_name,  # pyright: ignore[reportAttributeAccessIssue]
                    ):
                        self.status.filter(
                            table_fqn,
                            "Table Filtered Out",
                        )
                        continue

                    parameters = table.Parameters

                    table_type: TableType = TableType.Regular
                    if parameters and parameters.table_type == "ICEBERG":
                        # iceberg tables need to pass a key/value pair in the DDL `'table_type'='ICEBERG'`
                        # https://docs.aws.amazon.com/athena/latest/ug/querying-iceberg-creating-tables.html
                        table_type = TableType.Iceberg
                    elif table.TableType != "VIRTUAL_VIEW" and self._is_delta_table(parameters):
                        # Kept after the Iceberg check so a UniForm table carrying both markers
                        # stays Iceberg. Athena DDL writes table_type=DELTA, Spark and the crawler
                        # write spark.sql.sources.provider=delta; producers disagree on case.
                        table_type = TableType.DeltaLake
                    elif table.TableType == "EXTERNAL_TABLE":
                        table_type = TableType.External
                    elif table.TableType == "VIRTUAL_VIEW":
                        table_type = TableType.View

                    self.context.get().table_data = table
                    yield table_name, table_type
                except Exception as exc:
                    self.status.failed(
                        StackTraceError(
                            name=table.Name,
                            error=f"Unexpected exception to get table [{table.Name}]: {exc}",
                            stackTrace=traceback.format_exc(),
                        )
                    )

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        """
        From topology.
        Prepare a table request and pass it to the sink
        """
        table_name, table_type = table_name_and_type
        table = self.context.get().table_data
        table_constraints = None
        # A view can come back with an explicit null storage descriptor, which the model default
        # does not cover, and this runs before the try below that would report the failure.
        storage_descriptor = table.StorageDescriptor or StorageDetails()
        database_name = self.context.get().database
        schema_name = self.context.get().database_schema
        if storage_descriptor.Location:
            self.external_location_map[(database_name, schema_name, table_name)] = storage_descriptor.Location
        try:
            columns = self.get_columns(storage_descriptor)
            # An Iceberg view is typed Iceberg rather than View, so keying off the Glue type
            # keeps it from being the one kind of view that loses its definition.
            is_view = table.TableType == "VIRTUAL_VIEW"
            schema_definition = get_schema_definition(table, schema_name, table_name) if is_view else None
            table_request = CreateTableRequest(
                name=EntityName(table_name),
                tableType=table_type,
                description=table.Description,
                schemaDefinition=SqlQuery(schema_definition) if schema_definition else None,
                columns=list(columns),
                tableConstraints=table_constraints,
                tablePartition=self.get_table_partition(table),
                databaseSchema=FullyQualifiedEntityName(
                    fqn.build(
                        metadata=self.metadata,
                        entity_type=DatabaseSchema,
                        service_name=self.context.get().database_service,
                        database_name=database_name,
                        schema_name=schema_name,
                    )
                ),
                sourceUrl=self.get_source_url(
                    table_name=table_name,
                    schema_name=self.context.get().database_schema,
                    database_name=self.context.get().database,
                ),
                fileFormat=self.get_format(storage_descriptor),
                locationPath=storage_descriptor.Location,
                extension=EntityExtension(extensions) if (extensions := self.get_table_extensions(table)) else None,
            )
            yield Either(right=table_request)
            self.register_record(table_request=table_request)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=table_name,
                    error=f"Unexpected exception to yield table [{table_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    @staticmethod
    def get_table_partition(table: GlueTable) -> TablePartition | None:
        """Glue PartitionKeys are Hive-style value partitions: one directory per distinct value."""
        if not table.PartitionKeys:
            return None
        return TablePartition(
            columns=[
                PartitionColumnDetails(
                    columnName=truncate_column_name(key.Name),
                    intervalType=PartitionIntervalTypes.COLUMN_VALUE,
                    interval=None,
                )
                for key in table.PartitionKeys
            ]
        )

    def get_table_extensions(self, table: GlueTable) -> dict[str, str] | None:
        """Glue table Parameters as custom properties.

        Takes the table rather than a name, unlike the CommonDbSourceService hook of the same
        name: GlueSource does not inherit that hook, and yield_table already holds the table.
        """
        if not self.custom_properties_enabled or not table.Parameters:
            return None
        return self.build_entity_extension(
            table.Parameters.model_dump(),
            source_label="Glue table parameters",
        )

    def prepare(self):
        super().prepare()
        self._load_string_property_type_ref()

    def _get_column_object(self, column: GlueColumn) -> Column:
        try:
            if column.Type.lower().startswith("union"):
                column.Type = column.Type.replace(" ", "")
            parsed = ColumnTypeParser._parse_datatype_string(  # pylint: disable=protected-access
                column.Type.lower()
            )
            # A union parses to a list of its member types, which has no single dataType to report.
            parsed_string: dict[str, Any] = (
                {"dataTypeDisplay": str(column.Type), "dataType": "UNION"}
                if isinstance(parsed, list)
                else cast("dict[str, Any]", parsed)
            )
        except Exception as exc:
            # A type outside the Hive grammar, such as the unnamed [...] group a DynamoDB-sourced
            # table carries, would otherwise drop the whole table along with its other columns.
            table_name = self.context.get().table_data.Name  # pyright: ignore[reportAttributeAccessIssue]
            reason = f"Column [{column.Name}] has a type that could not be parsed, ingesting it as UNKNOWN: {exc}"
            logger.debug(traceback.format_exc())
            logger.warning("Table [%s]: %s", table_name, reason)
            parsed_string = {"dataTypeDisplay": str(column.Type), "dataType": "UNKNOWN"}
        parsed_string["name"] = truncate_column_name(column.Name)
        parsed_string["displayName"] = column.Name
        # A numeric carries precision and scale instead, so defaulting a length here would
        # put a meaningless 1 on every decimal column.
        if parsed_string.get("dataType") not in NUMERIC_TYPES_SUPPORTING_PRECISION:
            parsed_string["dataLength"] = parsed_string.get("dataLength", 1)
        parsed_string["description"] = column.Comment
        return Column(**parsed_string)

    def get_columns(self, column_data: StorageDetails) -> Iterable[Column] | None:
        """
        Get columns from Glue, yielding each column name at most once.

        A name can reach us twice for two reasons: Glue lists a partition key in
        StorageDescriptor.Columns as well as in PartitionKeys, and Glue lower cases column names
        on write, so a column DT declared alongside a partition key dt arrives as dt twice.
        Either way the server rejects the whole table with "Column name <name> is repeated".
        A repeat is skipped before parsing, so an unparseable type warns once per ingested column.
        """
        table_name = self.context.get().table_data.Name  # pyright: ignore[reportAttributeAccessIssue]
        seen_column_names = set()
        for glue_column in self._iter_columns(column_data):
            column_name = truncate_column_name(glue_column.Name)
            if column_name in seen_column_names:
                logger.debug(
                    f"Table [{table_name}]: keeping the first [{column_name}]. Glue repeats a name when a "
                    f"partition key is also in StorageDescriptor.Columns, or when lower casing merges two names."
                )
                continue
            seen_column_names.add(column_name)
            yield self._get_column_object(glue_column)

    def _iter_columns(self, column_data: StorageDetails) -> Iterable[GlueColumn]:
        """
        Yield the raw Glue columns, regular ones first and partition keys last.

        Iceberg keeps a dropped field in the table schema flagged current=false, so emitting
        every column would resurrect it. GetTables already carries that flag on each column,
        which is why this needs neither a per-table GetTable nor a glue:GetTable grant.
        Only regular columns can carry it: Glue rejects parameters on a partition key, and
        Iceberg writes every field, partition sources included, to StorageDescriptor.Columns.
        """
        table = self.context.get().table_data
        is_iceberg = bool(table.Parameters and table.Parameters.table_type == "ICEBERG")
        # Glue sends an explicit null rather than an empty list for a table with neither.
        for column in column_data.Columns or []:
            if is_iceberg and not column.is_current_iceberg_field():
                logger.debug("Table [%s]: dropping retired Iceberg column [%s].", table.Name, column.Name)
                continue
            yield column
        yield from table.PartitionKeys or []

    @staticmethod
    def _is_delta_table(parameters: TableParameters | None) -> bool:
        """A Glue Delta table is marked by table_type=DELTA (Athena DDL) or
        spark.sql.sources.provider=delta (Spark/crawler). Producers disagree on case, so both
        keys are compared case-insensitively. The provider key is dotted, so it is only reachable
        through the extra-allowed dump, not attribute access."""
        if not parameters:
            return False
        values = parameters.model_dump()
        return any(
            isinstance(values.get(key), str) and values[key].lower() == "delta"
            for key in ("table_type", "spark.sql.sources.provider")
        )

    @classmethod
    def get_format(cls, storage: StorageDetails) -> FileFormat | None:
        library = storage.SerdeInfo.SerializationLibrary if storage.SerdeInfo else None
        if library is None:
            return None
        if library.endswith(".LazySimpleSerDe"):
            return (
                FileFormat.tsv if storage.SerdeInfo.Parameters.get("serialization.format") == "\t" else FileFormat.csv
            )
        return next((fmt for fmt in FileFormat if fmt.value in library.lower()), None)

    def standardize_table_name(self, _: str, table: str) -> str:
        return table[:TABLE_NAME_MAX_LENGTH]

    def yield_tag(self, schema_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """We don't pick up tags from Glue"""

    def get_stored_procedures(self) -> Iterable[Any]:
        """Not implemented"""

    def yield_stored_procedure(self, stored_procedure: Any) -> Iterable[Either[CreateStoredProcedureRequest]]:
        """Not implemented"""

    def get_stored_procedure_queries(self) -> Iterable[QueryByProcedure]:
        """Not Implemented"""

    def get_source_url(
        self,
        database_name: str | None,
        schema_name: str | None = None,
        table_name: str | None = None,
    ) -> str | None:
        """
        Method to get the source url for dynamodb
        """
        try:
            if schema_name:
                base_url = (
                    f"https://{self.service_connection.awsConfig.awsRegion}.console.aws.amazon.com/"
                    f"glue/home?region={self.service_connection.awsConfig.awsRegion}#/v2/data-catalog/"
                )

                schema_url = f"{base_url}databases/view/{schema_name}?catalogId={database_name}"
                if not table_name:
                    return schema_url
                table_url = (
                    f"{base_url}tables/view/{table_name}"
                    f"?database={schema_name}&catalogId={database_name}&versionId=latest"
                )
                return table_url  # noqa: RET504
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to get source url: {exc}")
        return None
