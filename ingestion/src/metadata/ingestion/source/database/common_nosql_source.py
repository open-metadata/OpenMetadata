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
Common NoSQL source methods.
"""

import traceback
from abc import ABC, abstractmethod
from collections.abc import Iterable
from typing import TYPE_CHECKING, Any

from pydantic import BaseModel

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
    DataType,
    Table,
    TableConstraint,
    TableType,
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
from metadata.generated.schema.type.basic import EntityName, FullyQualifiedEntityName
from metadata.ingestion.api.models import Either
from metadata.ingestion.connections.secrets import copy_connection_settings
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
    get_connection,
)
from metadata.ingestion.source.database.database_service import DatabaseServiceSource
from metadata.ingestion.source.database.stored_procedures_mixin import QueryByProcedure
from metadata.utils import fqn
from metadata.utils.constants import DEFAULT_DATABASE
from metadata.utils.datalake.datalake_utils import GenericDataFrameColumnParser
from metadata.utils.filters import filter_by_schema, filter_by_table
from metadata.utils.helpers import retry_with_docker_host
from metadata.utils.logger import ingestion_logger
from metadata.utils.schema_inference import InferenceLimits, InferenceReport
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init

if TYPE_CHECKING:
    from pandas import DataFrame

logger = ingestion_logger()


SAMPLE_SIZE = 1000


class NoSQLDataFrameColumnParser(GenericDataFrameColumnParser):
    """Preserve native string values in NoSQL documents instead of parsing their contents.

    The generic DataFrame parser deliberately guesses CSV/datalake column types from
    text (including numeric-looking strings). MongoDB and other NoSQL drivers
    provide typed values: a BSON string such as "01051" must stay STRING.
    """

    @classmethod
    def fetch_col_types(cls, data_frame: "DataFrame", column_name: str) -> DataType:
        non_null = data_frame[column_name].dropna()
        if len(non_null) and non_null.dtype.name == "object":
            values = non_null.values[:SAMPLE_SIZE]
            if all(isinstance(value, str) for value in values):
                return DataType.STRING
        return super().fetch_col_types(data_frame, column_name)


class TableNameAndType(BaseModel):
    """
    Helper model for passing down
    names and types of tables
    """

    name: str
    type_: TableType = TableType.Regular


class CommonNoSQLSource(DatabaseServiceSource, ABC):
    """
    Implements the necessary methods to extract
    Database metadata from NoSQL source
    """

    @retry_with_docker_host()
    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__()
        self.config = config
        self.source_config: DatabaseServiceMetadataPipeline = self.config.sourceConfig.config
        self.inference_limits = InferenceLimits.from_source_config(self.source_config)
        self.metadata = metadata
        assert self.config.serviceConnection is not None
        self.service_connection = copy_connection_settings(self.config.serviceConnection.root.config)
        manager = check_ssl_and_init(self.service_connection)
        self.ssl_manager = manager if isinstance(manager, SSLManager) else None
        self._connection = None
        try:
            if self.ssl_manager:
                self.service_connection = self.ssl_manager.setup_ssl(self.service_connection)
            self._connection = create_connection(self.service_connection)
            self.connection_obj = (
                self._connection.client if self._connection else get_connection(self.service_connection)
            )
            self.test_connection()
        except Exception:
            try:
                with close_on_failure(self._connection):
                    raise
            finally:
                if self.ssl_manager:
                    self.ssl_manager.cleanup_temp_files()

    def prepare(self):
        """
        by default there is nothing to prepare
        """

    def get_database_names(self) -> Iterable[str]:
        """
        Default case with a single database.

        It might come informed - or not - from the source.

        Sources with multiple databases should overwrite this and
        apply the necessary filters.
        """
        yield self.service_connection.__dict__.get("databaseName") or DEFAULT_DATABASE

    def yield_database(self, database_name: str) -> Iterable[Either[CreateDatabaseRequest]]:
        """
        From topology.
        Prepare a database request and pass it to the sink
        """

        database_request = CreateDatabaseRequest(
            name=EntityName(database_name),
            service=self.context.get().database_service,
            sourceUrl=self.get_source_url(database_name=database_name),
        )

        yield Either(
            right=database_request,
        )
        self.register_record_database_request(database_request=database_request)

    @abstractmethod
    def get_schema_name_list(self) -> list[str]:
        """
        Method to get list of schema names available within NoSQL db
        need to be overridden by sources
        """

    def get_raw_database_schema_names(self) -> Iterable[str]:
        """List schemas without filtering or reporting; mark-deleted filters them itself."""
        yield from self.get_schema_name_list()

    def get_database_schema_names(self) -> Iterable[str]:
        for schema in self.get_schema_name_list():
            schema_fqn = fqn.build(
                self.metadata,
                entity_type=DatabaseSchema,
                service_name=self.context.get().database_service,
                database_name=self.context.get().database,
                schema_name=schema,
            )

            if filter_by_schema(
                self.source_config.schemaFilterPattern,
                schema_fqn if self.source_config.useFqnForFiltering else schema,
            ):
                self.status.filter(schema_fqn, "Schema Filtered Out")
                continue

            yield schema

    def yield_database_schema(self, schema_name: str) -> Iterable[Either[CreateDatabaseSchemaRequest]]:
        """
        From topology.
        Prepare a database schema request and pass it to the sink
        """

        schema_request = CreateDatabaseSchemaRequest(
            name=EntityName(schema_name),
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

    @abstractmethod
    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Method to get list of table names and types available within schema db
        need to be overridden by sources
        """

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Method to get list of materialized view names and types available within schema db
        need to be overridden by sources if views are supported by the database.
        """

    def get_tables_name_and_type(self) -> Iterable[tuple[str, TableType]] | None:
        """
        Handle table and views.

        Fetches them up using the context information and
        the inspector set when preparing the db.

        :return: tables or views, depending on config
        """
        schema_name = self.context.get().database_schema

        try:
            for table_and_type_fn, flag in {
                self.query_table_names_and_types: self.source_config.includeTables,
                self.query_view_names_and_types: self.source_config.includeViews,
            }.items():
                if not flag:
                    continue

                for table_and_type in table_and_type_fn(schema_name=schema_name) or []:
                    table_name, table_type = table_and_type.name, table_and_type.type_

                    table_fqn = fqn.build(
                        self.metadata,
                        entity_type=Table,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=self.context.get().database_schema,
                        table_name=table_name,
                        skip_es_search=True,
                    )
                    if filter_by_table(
                        self.source_config.tableFilterPattern,
                        (table_fqn if self.source_config.useFqnForFiltering else table_name),
                    ):
                        self.status.filter(
                            table_fqn,
                            "Table Filtered Out",
                        )
                        continue
                    yield table_name, table_type
        except Exception as err:
            logger.warning(f"Fetching tables names failed for schema {schema_name} due to - {err}")
            logger.debug(traceback.format_exc())

    def get_table_columns_dict(self, schema_name: str, table_name: str) -> list[dict] | dict:
        """
        Method to get actual data available within table
        need to be overridden by sources
        """

    def get_table_constraints(
        self,
        db_name: str,
        schema_name: str,
        table_name: str,
    ) -> list[TableConstraint] | None:
        # pylint: disable=unused-argument
        return None

    def get_table_columns(self, schema_name: str, table_name: str) -> list[Column]:
        """
        Method to return all columns of a table
        """
        import pandas as pd  # pylint: disable=import-outside-toplevel

        df = pd.DataFrame.from_records(list(self.get_table_columns_dict(schema_name, table_name)))
        inference_report = InferenceReport()
        column_parser = NoSQLDataFrameColumnParser(df, limits=self.inference_limits, report=inference_report)
        columns = column_parser.get_columns()
        inference_report.emit(self.status, f"{schema_name}.{table_name}", self.inference_limits)
        return columns

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        """
        From topology.
        Prepare a table request and pass it to the sink
        """

        table_name, table_type = table_name_and_type
        schema_name = self.context.get().database_schema
        try:
            table_request = CreateTableRequest(
                name=EntityName(table_name),
                tableType=table_type,
                columns=self.get_table_columns(schema_name, table_name),
                tableConstraints=self.get_table_constraints(
                    schema_name=schema_name,
                    table_name=table_name,
                    db_name=self.context.get().database,
                ),
                databaseSchema=FullyQualifiedEntityName(
                    fqn.build(
                        metadata=self.metadata,
                        entity_type=DatabaseSchema,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=schema_name,
                    )
                ),
                sourceUrl=self.get_source_url(
                    database_name=self.context.get().database,
                    schema_name=schema_name,
                    table_name=table_name,
                    table_type=table_type,
                ),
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

    def yield_tag(self, schema_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        tags are not supported with NoSQL
        """

    def get_stored_procedures(self) -> Iterable[Any]:
        """Not implemented"""

    def yield_stored_procedure(self, stored_procedure: Any) -> Iterable[Either[CreateStoredProcedureRequest]]:
        """Not implemented"""

    def get_stored_procedure_queries(self) -> Iterable[QueryByProcedure]:
        """Not Implemented"""

    def get_source_url(
        self,
        database_name: str | None = None,
        schema_name: str | None = None,
        table_name: str | None = None,
        table_type: TableType | None = None,
    ) -> str | None:
        """
        By default the source url is not supported for
        """

    def close(self):
        try:
            if self._connection is not None:
                self._connection.close()
        finally:
            if self.ssl_manager:
                self.ssl_manager.cleanup_temp_files()
                self.ssl_manager = None
