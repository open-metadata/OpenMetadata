#  Copyright 2025 OpenMetadata
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
# pyright: reportCallIssue=false, reportAttributeAccessIssue=false
"""
Odoo source ingestion.

Every Odoo model (`ir.model`) is a table and every field (`ir.model.fields`) a column,
all under a single `odoo` schema of the configured Odoo database.
"""

import copy
import traceback
from collections.abc import Iterable
from inspect import cleandoc
from typing import Any, NamedTuple, cast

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
    ConstraintType,
    DataType,
    RelationshipType,
    Table,
    TableConstraint,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.odooConnection import (
    OdooConnection,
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
from metadata.generated.schema.type.basic import EntityName, FullyQualifiedEntityName, Markdown
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.connection import BaseConnection  # noqa: TC001
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.patch_request import PatchedEntity, PatchRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
)
from metadata.ingestion.source.database.database_service import DatabaseServiceSource
from metadata.ingestion.source.database.odoo.client import OdooClient  # noqa: TC001
from metadata.ingestion.source.database.odoo.constants import (
    ID_FIELD,
    MANY_TO_ONE,
    ODOO_BASE_MODEL_DOCSTRING,
    ODOO_SCHEMA_NAME,
    ODOO_TYPE_MAP,
    TO_MANY_TYPES,
)
from metadata.ingestion.source.database.stored_procedures_mixin import QueryByProcedure
from metadata.utils import fqn
from metadata.utils.filters import filter_by_table
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


class PendingForeignKey(NamedTuple):
    """
    A many2one field waiting for every table to exist: the server rejects
    a foreign key to a table that has not been created yet
    """

    table_name: str
    column_name: str
    referred_table_name: str


def text_or_none(value: Any) -> str | None:
    """
    Odoo answers `False`, not null, for an empty text field
    """
    return value if isinstance(value, str) and value else None


def markdown_or_none(value: Any) -> Markdown | None:
    text = text_or_none(value)
    return Markdown(text) if text else None


def model_description(info: Any) -> Markdown | None:
    """
    The docstring of a model, without the indentation Python gives it and without the base class
    docstring Odoo reports for models that have none
    """
    text = cleandoc(info) if text_or_none(info) else None
    return None if not text or text.startswith(ODOO_BASE_MODEL_DOCSTRING) else Markdown(text)


class OdooSource(DatabaseServiceSource):
    """
    Implements the necessary methods to extract
    Database metadata from an Odoo instance
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__()
        self.config = config
        self.source_config: DatabaseServiceMetadataPipeline = self.config.sourceConfig.config
        self.metadata = metadata
        self.service_connection: OdooConnection = self.config.serviceConnection.root.config  # pyright: ignore[reportOptionalMemberAccess]
        self._connection = create_connection(self.service_connection)
        self.client: OdooClient = cast("BaseConnection", self._connection).client
        with close_on_failure(self._connection):
            self.test_connection()
        self.database_source_state = set()
        self.pending_foreign_keys: list[PendingForeignKey] = []
        # The ir.model row listed with a table name, handed to yield_table and dropped there
        self.model_info: dict[str, dict] = {}

    @classmethod
    def create(cls, config_dict: dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection = config.serviceConnection.root.config  # pyright: ignore[reportOptionalMemberAccess]
        if not isinstance(connection, OdooConnection):
            raise InvalidSourceException(f"Expected OdooConnection, but got {connection}")
        return cls(config, metadata)

    def get_database_names(self) -> Iterable[str]:
        yield self.service_connection.odooDatabase

    def yield_database(self, database_name: str) -> Iterable[Either[CreateDatabaseRequest]]:
        database_request = CreateDatabaseRequest(
            name=EntityName(database_name),
            service=self.context.get().database_service,
        )
        yield Either(right=database_request)
        self.register_record_database_request(database_request=database_request)

    def get_database_schema_names(self) -> Iterable[str]:
        yield ODOO_SCHEMA_NAME

    def yield_database_schema(self, schema_name: str) -> Iterable[Either[CreateDatabaseSchemaRequest]]:
        schema_request = CreateDatabaseSchemaRequest(
            name=EntityName(schema_name),
            database=FullyQualifiedEntityName(
                fqn.build(  # pyright: ignore[reportArgumentType]
                    metadata=self.metadata,
                    entity_type=Database,
                    service_name=self.context.get().database_service,
                    database_name=self.context.get().database,
                )
            ),
        )
        yield Either(right=schema_request)
        self.register_record_schema_request(schema_request=schema_request)

    def get_tables_name_and_type(self) -> Iterable[tuple[str, TableType]] | None:
        """
        Every Odoo model that passes the table filter.

        The whole listing is read before any table is yielded: a page that fails halfway would
        otherwise leave the tables of the later pages out of the run, and mark-deleted would
        soft-delete them. A failed listing yields nothing, and an empty run deletes nothing.
        """
        schema_name = self.context.get().database_schema
        try:
            for odoo_model in list(self.client.list_models()):
                table_name = odoo_model["model"]
                table_fqn = fqn.build(
                    self.metadata,
                    entity_type=Table,
                    service_name=self.context.get().database_service,
                    database_name=self.context.get().database,
                    schema_name=schema_name,
                    table_name=table_name,
                )
                if filter_by_table(
                    self.source_config.tableFilterPattern,
                    (table_fqn or table_name) if self.source_config.useFqnForFiltering else table_name,
                ):
                    self.status.filter(table_fqn, "Table Filtered Out")
                else:
                    self.model_info[table_name] = odoo_model
                    yield table_name, TableType.Regular
        except Exception as exc:
            self.status.failed(
                StackTraceError(
                    name=schema_name,
                    error=f"Unexpected exception listing the Odoo models: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        table_name, table_type = table_name_and_type
        try:
            odoo_model = self.model_info.pop(table_name, {})
            odoo_fields = list(self.client.list_fields(table_name))
            table_request = CreateTableRequest(
                name=EntityName(table_name),
                displayName=text_or_none(odoo_model.get("name")),
                tableType=table_type,
                description=model_description(odoo_model.get("info")),
                columns=self.get_columns(odoo_fields),
                tableConstraints=self.get_primary_key(odoo_fields),
                databaseSchema=FullyQualifiedEntityName(
                    fqn.build(  # pyright: ignore[reportArgumentType]
                        metadata=self.metadata,
                        entity_type=DatabaseSchema,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=self.context.get().database_schema,
                    )
                ),
            )
            yield Either(right=table_request)
            self.register_record(table_request=table_request)
            self.queue_foreign_keys(table_name, odoo_fields)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=table_name,
                    error=f"Unexpected exception for table [{table_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_columns(self, odoo_fields: list[dict]) -> list[Column]:
        return [self.build_column(position, odoo_field) for position, odoo_field in enumerate(odoo_fields, start=1)]

    @staticmethod
    def build_column(position: int, odoo_field: dict) -> Column:
        field_type = odoo_field["ttype"]
        data_type = ODOO_TYPE_MAP.get(field_type, DataType.UNKNOWN)
        relation = text_or_none(odoo_field.get("relation"))
        return Column(
            name=odoo_field["name"],
            displayName=text_or_none(odoo_field.get("field_description")),
            description=markdown_or_none(odoo_field.get("help")),
            dataType=data_type,
            arrayDataType=DataType.INT if field_type in TO_MANY_TYPES else None,
            dataTypeDisplay=f"{field_type}({relation})" if relation else field_type,
            constraint=Constraint.NOT_NULL if odoo_field.get("required") else Constraint.NULL,
            ordinalPosition=position,
        )

    @staticmethod
    def get_primary_key(odoo_fields: list[dict]) -> list[TableConstraint] | None:
        has_id = any(odoo_field["name"] == ID_FIELD for odoo_field in odoo_fields)
        return [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=[ID_FIELD])] if has_id else None

    def queue_foreign_keys(self, table_name: str, odoo_fields: list[dict]) -> None:
        self.pending_foreign_keys.extend(
            PendingForeignKey(table_name, odoo_field["name"], odoo_field["relation"])
            for odoo_field in odoo_fields
            if odoo_field["ttype"] == MANY_TO_ONE and text_or_none(odoo_field.get("relation"))
        )

    def yield_table_constraints(self) -> Iterable[Either[PatchedEntity]]:  # pyright: ignore[reportIncompatibleMethodOverride]
        """
        Once every table exists, attach the many2one links as foreign keys, one patch per table
        """
        keys_by_table: dict[str, list[PendingForeignKey]] = {}
        for pending in self.pending_foreign_keys:
            keys_by_table.setdefault(pending.table_name, []).append(pending)

        for table_name, pending_keys in keys_by_table.items():
            try:
                patch_request = self.build_constraints_patch(table_name, pending_keys)
                if patch_request:
                    yield Either(right=patch_request)
            except Exception as exc:
                yield Either(
                    left=StackTraceError(
                        name=table_name,
                        error=f"Error adding the foreign keys of [{table_name}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def build_constraints_patch(self, table_name: str, pending_keys: list[PendingForeignKey]) -> PatchRequest | None:
        table = self.metadata.get_by_name(
            entity=Table, fqn=self.build_table_fqn(table_name), fields=["tableConstraints"]
        )
        constraints = [
            constraint for pending in pending_keys if (constraint := self.build_foreign_key(pending)) is not None
        ]
        patch_request = None
        if table and constraints:
            new_table = copy.deepcopy(table)
            new_table.tableConstraints = (new_table.tableConstraints or []) + constraints
            patch_request = PatchRequest(original_entity=table, new_entity=new_table, override_metadata=True)
        return patch_request

    def build_foreign_key(self, pending: PendingForeignKey) -> TableConstraint | None:
        """
        None when the referred model was filtered out, is transient, or cannot be read by the user
        """
        referred_table = self.metadata.get_by_name(entity=Table, fqn=self.build_table_fqn(pending.referred_table_name))
        referred_id = next(
            (column for column in (referred_table.columns if referred_table else []) if column.name.root == ID_FIELD),
            None,
        )
        constraint = None
        if referred_id:
            constraint = TableConstraint(
                constraintType=ConstraintType.FOREIGN_KEY,
                columns=[pending.column_name],
                referredColumns=[FullyQualifiedEntityName(model_str(referred_id.fullyQualifiedName))],
                relationshipType=RelationshipType.MANY_TO_ONE,
            )
        else:
            logger.debug(
                "Skipping [%s.%s]: [%s] not ingested",
                pending.table_name,
                pending.column_name,
                pending.referred_table_name,
            )
        return constraint

    def build_table_fqn(self, table_name: str) -> str:
        table_fqn = fqn.build(
            self.metadata,
            entity_type=Table,
            service_name=self.context.get().database_service,
            database_name=self.service_connection.odooDatabase,
            schema_name=ODOO_SCHEMA_NAME,
            table_name=table_name,
        )
        if table_fqn is None:
            raise ValueError(f"Cannot build the fully qualified name of table [{table_name}]")
        return table_fqn

    def yield_tag(self, schema_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """No tags to pick up"""
        yield from ()

    def get_stored_procedures(self) -> Iterable[Any]:
        """Not implemented"""
        yield from ()

    def yield_stored_procedure(self, stored_procedure: Any) -> Iterable[Either[CreateStoredProcedureRequest]]:
        """Not implemented"""
        yield from ()

    def get_stored_procedure_queries(self) -> Iterable[QueryByProcedure]:
        """Not Implemented"""
        yield from ()

    def prepare(self):
        """Nothing to prepare"""
