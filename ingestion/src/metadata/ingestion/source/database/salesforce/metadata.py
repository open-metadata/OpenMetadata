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
Salesforce source ingestion
"""

import traceback
from collections.abc import Iterable
from typing import Any, cast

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
    Constraint,
    DataType,
    Table,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.salesforceConnection import (
    SalesforceConnection,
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
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.connection import BaseConnection  # noqa: TC001
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
)
from metadata.ingestion.source.database.database_service import DatabaseServiceSource
from metadata.ingestion.source.database.stored_procedures_mixin import QueryByProcedure
from metadata.utils import fqn
from metadata.utils.constants import DEFAULT_DATABASE
from metadata.utils.filters import filter_by_table
from metadata.utils.logger import ingestion_logger
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init

logger = ingestion_logger()

SALESFORCE_DEFAULT_SCHEMA = "salesforce"


class SalesforceSource(DatabaseServiceSource):
    """
    Implements the necessary methods to extract
    Database metadata from Salesforce Source
    """

    def __init__(self, config, metadata: OpenMetadata):
        super().__init__()
        self.config = config
        self.source_config: DatabaseServiceMetadataPipeline = self.config.sourceConfig.config
        self.metadata = metadata
        self.service_connection: SalesforceConnection = self.config.serviceConnection.root.config
        self.ssl_manager: SSLManager = check_ssl_and_init(self.service_connection)
        if self.ssl_manager:
            self.service_connection = self.ssl_manager.setup_ssl(self.service_connection)
        self._connection = create_connection(self.service_connection)
        self.client = cast("BaseConnection", self._connection).client
        with close_on_failure(self._connection):
            self.test_connection()
        self.table_constraints = None
        self.database_source_state = set()

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: SalesforceConnection = config.serviceConnection.root.config
        if not isinstance(connection, SalesforceConnection):
            raise InvalidSourceException(f"Expected SalesforceConnection, but got {connection}")
        return cls(config, metadata)

    def get_database_names(self) -> Iterable[str]:
        """
        Default case with a single database.

        It might come informed - or not - from the source.

        Sources with multiple databases should overwrite this and
        apply the necessary filters.
        """
        database_name = self.service_connection.databaseName or DEFAULT_DATABASE
        yield database_name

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
        """
        yield SALESFORCE_DEFAULT_SCHEMA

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
        )
        yield Either(right=schema_request)
        self.register_record_schema_request(schema_request=schema_request)

    def get_tables_name_and_type(self) -> Iterable[tuple[str, str]] | None:
        """
        Handle table and views.

        Fetches them up using the context information and
        the inspector set when preparing the db.

        Priority:
        1. sobjectNames (array) - if specified, iterate over these
        2. All objects from describe()

        tableFilterPattern is applied in ALL cases.

        :return: tables or views, depending on config
        """
        schema_name = self.context.get().database_schema

        try:
            if self.service_connection.sobjectNames:
                object_names = list(self.service_connection.sobjectNames)

            else:
                object_names = [salesforce_object["name"] for salesforce_object in self.client.describe()["sobjects"]]

            for table_name in object_names:
                table_name = self.standardize_table_name(schema_name, table_name)  # noqa: PLW2901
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
                    (table_fqn if self.config.sourceConfig.config.useFqnForFiltering else table_name),  # pyright: ignore[reportAttributeAccessIssue]
                ):
                    self.status.filter(
                        table_fqn,
                        "Table Filtered Out",
                    )
                    continue

                yield table_name, TableType.Regular
        except Exception as exc:
            self.status.failed(
                StackTraceError(
                    name=schema_name,
                    error=f"Unexpected exception for schema name [{schema_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_table_description(self, table_name: str) -> str | None:
        """
        Method to get the table description for salesforce with Tooling API
        """
        table_description = None
        try:
            result = self.client.toolingexecute(
                f"query/?q=SELECT+Description+FROM+EntityDefinition+WHERE+QualifiedApiName='{table_name}'"
            )
            table_description = result["records"][0]["Description"]
        except KeyError as err:
            logger.warning(f"Unable to get required key from Tooling API response for table [{table_name}]: {err}")
        except IndexError as err:
            logger.warning(f"Unable to get row for table [{table_name}] from EntityDefinition: {err}")
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to get description with Tooling API for table [{table_name}]: {exc}")
        return table_description

    def get_table_column_description(self, table_name: str) -> list | None:
        """
        Method to get the all columns' (field) description for Salesforce with the Tooling API.
        """
        all_column_description = None
        try:
            result = self.client.toolingexecute(
                f"query/?q=SELECT+Description, QualifiedApiName+FROM+FieldDefinition+WHERE+"
                f"EntityDefinition.QualifiedApiName='{table_name}'"
            )
            all_column_description = result["records"]
        except KeyError as err:
            logger.warning(f"Unable to get required key from Tooling API response for table [{table_name}]: {err}")
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to get column description with Tooling API for table [{table_name}]: {exc}")
        return all_column_description

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        """
        From topology.
        Prepare a table request and pass it to the sink
        """
        table_name, table_type = table_name_and_type
        try:
            table_constraints = None
            salesforce_objects = self.client.restful(
                f"sobjects/{table_name}/describe/",
                params=None,
            )
            columns = self.get_columns(table_name, salesforce_objects.get("fields", []))
            table_request = CreateTableRequest(
                name=EntityName(table_name),
                displayName=salesforce_objects.get("label"),
                tableType=table_type,
                description=self.get_table_description(table_name),
                columns=columns,
                tableConstraints=table_constraints,
                databaseSchema=FullyQualifiedEntityName(
                    fqn.build(
                        metadata=self.metadata,
                        entity_type=DatabaseSchema,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=self.context.get().database_schema,
                    )
                ),
                sourceUrl=self.get_source_url(
                    table_name=table_name,
                ),
            )
            yield Either(right=table_request)
            self.register_record(table_request=table_request)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=table_name,
                    error=f"Unexpected exception for table [{table_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_columns(self, table_name: str, salesforce_fields: list):
        """
        Method to handle column details
        """
        row_order = 1
        columns = []
        column_description_mapping = {}
        all_column_description = self.get_table_column_description(table_name)
        if all_column_description:
            for item in all_column_description:
                try:
                    if item.get("Description") is not None:
                        column_name = item["QualifiedApiName"]
                        column_description_mapping.update({column_name: item["Description"]})
                except Exception as ex:
                    logger.debug(f"Error creating column description mapping: {str(ex)}")  # noqa: RUF010
        for column in salesforce_fields:
            col_constraint = None
            if column["nillable"]:
                col_constraint = Constraint.NULL
            elif not column["nillable"]:
                col_constraint = Constraint.NOT_NULL
            if column["unique"]:
                col_constraint = Constraint.UNIQUE if column["nillable"] else Constraint.NOT_NULL_UNIQUE

            column_description = column_description_mapping.get(column["name"])

            columns.append(
                Column(
                    name=column["name"],
                    displayName=column["label"],
                    description=column_description,
                    dataType=self.column_type(column["type"].upper()),
                    dataTypeDisplay=column["type"],
                    constraint=col_constraint,
                    ordinalPosition=row_order,
                    dataLength=column["length"],
                )
            )
            row_order += 1
        return columns

    def column_type(self, column_type: str):
        # Salesforce describe types mapped to catalog types; polymorphic and
        # compound types (anyType, location, complexValue, junctionIdList,
        # datacategorygroupreference) stay UNKNOWN.
        # ADR:2026-12-27-salesforce-field-types-map-to-catalog-types
        return {
            "ID": DataType.VARCHAR,
            "PHONE": DataType.VARCHAR,
            "EMAIL": DataType.VARCHAR,
            "ENCRYPTEDSTRING": DataType.VARCHAR,
            "COMBOBOX": DataType.VARCHAR,
            "URL": DataType.VARCHAR,
            "TEXTAREA": DataType.VARCHAR,
            "ADDRESS": DataType.VARCHAR,
            "REFERENCE": DataType.VARCHAR,
            "STRING": DataType.VARCHAR,
            "PICKLIST": DataType.VARCHAR,
            "MULTIPICKLIST": DataType.VARCHAR,
            "BOOLEAN": DataType.BOOLEAN,
            "INT": DataType.INT,
            "LONG": DataType.BIGINT,
            "DOUBLE": DataType.DOUBLE,
            "PERCENT": DataType.DOUBLE,
            "CURRENCY": DataType.DECIMAL,
            "DATE": DataType.DATE,
            "DATETIME": DataType.DATETIME,
            "TIME": DataType.TIME,
            "BASE64": DataType.BYTES,
        }.get(column_type.upper(), DataType.UNKNOWN).value

    def yield_tag(self, schema_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """No tags to pick up"""

    def get_stored_procedures(self) -> Iterable[Any]:
        """Not implemented"""

    def yield_stored_procedure(self, stored_procedure: Any) -> Iterable[Either[CreateStoredProcedureRequest]]:
        """Not implemented"""

    def get_stored_procedure_queries(self) -> Iterable[QueryByProcedure]:
        """Not Implemented"""

    def standardize_table_name(  # pylint: disable=unused-argument
        self, schema: str, table: str
    ) -> str:
        return table

    def prepare(self):
        """Nothing to prepare"""

    def get_source_url(
        self,
        table_name: str | None = None,
    ) -> str | None:
        """
        Method to get the source url for salesforce
        """
        try:
            instance_url = self.client.sf_instance
            if instance_url:
                return f"https://{instance_url}/lightning/o/{table_name}/list"
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to get source url for {table_name}: {exc}")
        return None
