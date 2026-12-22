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

import traceback
from collections.abc import Iterable
from threading import Lock
from typing import TYPE_CHECKING, cast

from metadata.generated.schema.api.data.createDatabase import CreateDatabaseRequest
from metadata.generated.schema.api.data.createDatabaseSchema import CreateDatabaseSchemaRequest
from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Column, ConstraintType, Table, TableConstraint, TableType
from metadata.generated.schema.entity.services.connections.database.sapS4HanaApplicationConnection import (
    SapS4HanaApplicationConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import StackTraceError
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import DatabaseServiceMetadataPipeline
from metadata.generated.schema.metadataIngestion.workflow import Source as WorkflowSource
from metadata.generated.schema.type.basic import EntityName, FullyQualifiedEntityName
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.patch_request import PatchRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import close_on_failure, create_connection
from metadata.ingestion.source.database.database_service import DatabaseServiceSource
from metadata.ingestion.source.database.saps4hanaapplication.client import RejectedService, Service
from metadata.ingestion.source.database.saps4hanaapplication.parser import EntitySet
from metadata.utils import fqn
from metadata.utils.filters import filter_by_table
from metadata.utils.logger import ingestion_logger

if TYPE_CHECKING:
    from metadata.ingestion.models.topology import TopologyContext
    from metadata.ingestion.source.database.saps4hanaapplication.client import SapClient

    class DatabaseContext(TopologyContext):
        database_service: str
        database: str
        database_schema: str


logger = ingestion_logger()


class SapS4HanaApplicationSource(DatabaseServiceSource):
    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__()
        self.config = config
        self.metadata = metadata
        if not isinstance(config.sourceConfig.config, DatabaseServiceMetadataPipeline):
            raise InvalidSourceException("Expected a database metadata pipeline")
        if config.serviceConnection is None or not isinstance(
            config.serviceConnection.root.config, SapS4HanaApplicationConnection
        ):
            raise InvalidSourceException("Expected an SAP S/4HANA Application connection")
        self.source_config = config.sourceConfig.config
        self.service_connection = config.serviceConnection.root.config
        self._connection = create_connection(self.service_connection)
        if self._connection is None:
            raise InvalidSourceException("Missing SAP S/4HANA Application connection class")
        self.services: dict[str, Service] = {}
        self._deferred: list[tuple[str, list[TableConstraint]]] = []
        self._deferred_lock = Lock()
        with close_on_failure(self._connection):
            self.test_connection()

    @classmethod
    def create(cls, config_dict: dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config = WorkflowSource.model_validate(config_dict)
        return cls(config, metadata)

    @property
    def _client(self) -> "SapClient":
        if self._connection is None:
            raise RuntimeError("SAP connection is closed")
        return self._connection.client

    def _database_context(self) -> "DatabaseContext":
        return cast("DatabaseContext", self.context.get())

    def get_database_names(self) -> Iterable[str]:
        name = "Client_" + (self.service_connection.clientNumber or "100")
        if not self._is_database_filtered(name):
            yield name

    def yield_database(self, database_name: str) -> Iterable[Either[CreateDatabaseRequest]]:
        request = CreateDatabaseRequest(
            name=EntityName(database_name), service=FullyQualifiedEntityName(self._database_context().database_service)
        )
        yield Either(left=None, right=request)
        self.register_record_database_request(request)

    def get_raw_database_schema_names(self) -> Iterable[str]:
        yield from self.services

    def get_database_schema_names(self) -> Iterable[str]:
        candidates: dict[str, set[Service]] = {}
        for service in self._client.services():
            if isinstance(service, RejectedService):
                logger.warning("Skipped SAP Gateway entry %s: %s", service.entry, service.reason)
                self.status.warning(service.entry, f"Skipped SAP Gateway entry: {service.reason}")
            else:
                candidates.setdefault(service.name, set()).add(service)
        # A schema name shared by different paths has no stable owner, so neither service is ingested.
        # The recorded failure blocks schema and table deletion, so a skipped service keeps its existing assets.
        for name, services in candidates.items():
            if len(services) > 1:
                paths = ", ".join(sorted(service.path for service in services))
                self.status.failed(StackTraceError(name=name, error=f"SAP services share the schema name: {paths}"))
        self.services = {name: next(iter(found)) for name, found in candidates.items() if len(found) == 1}
        if not self.services:
            raise ValueError("No SAP services discovered")
        yield from self._get_filtered_schema_names()

    def yield_database_schema(self, schema_name: str) -> Iterable[Either[CreateDatabaseSchemaRequest]]:
        ctx = self._database_context()
        request = CreateDatabaseSchemaRequest(
            name=EntityName(schema_name),
            database=FullyQualifiedEntityName.model_validate(
                fqn.build(
                    self.metadata, entity_type=Database, service_name=ctx.database_service, database_name=ctx.database
                )
            ),
        )
        yield Either(left=None, right=request)
        self.register_record_schema_request(request)

    # The paired topology stages pass the parsed entity set to avoid fetching the same metadata for each table.
    def get_tables_name_and_type(self) -> Iterable[EntitySet]:  # pyright: ignore[reportIncompatibleMethodOverride]
        if not self.source_config.includeTables:
            return
        ctx = self._database_context()
        try:
            tables = self._client.tables(self.services[ctx.database_schema])
        except Exception as exc:
            self.status.failed(
                StackTraceError(name=ctx.database_schema, error=str(exc), stackTrace=traceback.format_exc())
            )
            return
        included = {}
        for table in tables:
            name = table.name
            if self.source_config.useFqnForFiltering:
                name = self._table_fqn(table.name)
            if filter_by_table(self.source_config.tableFilterPattern, name):
                self.status.filter(name, "Table Filtered Out")
            else:
                included[table.name] = table
        for table in included.values():
            table.references = [ref for ref in table.references if ref.target in included]
            yield table

    def yield_table(self, table: EntitySet) -> Iterable[Either[CreateTableRequest]]:  # pyright: ignore[reportIncompatibleMethodOverride]
        ctx = self._database_context()
        constraints = []
        if table.keys:
            constraints.append(TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=table.keys))
        pending = []
        for reference in table.references:
            referred = [
                FullyQualifiedEntityName.model_validate(
                    fqn.build(
                        self.metadata,
                        entity_type=Column,
                        service_name=ctx.database_service,
                        database_name=ctx.database,
                        schema_name=ctx.database_schema,
                        table_name=reference.target,
                        column_name=column,
                    )
                )
                for column in reference.referred
            ]
            constraint = TableConstraint(
                constraintType=ConstraintType.FOREIGN_KEY, columns=reference.columns, referredColumns=referred
            )
            target = self._table_fqn(reference.target)
            try:
                parent = self.metadata.get_by_name(entity=Table, fqn=target)
            except Exception as exc:
                self.status.failed(StackTraceError(name=target, error=str(exc), stackTrace=traceback.format_exc()))
                parent = None
            if parent and set(reference.referred).issubset(column.name.root for column in parent.columns):
                constraints.append(constraint)
            else:
                pending.append(constraint)
        if pending:
            with self._deferred_lock:
                self._deferred.append((self._table_fqn(table.name), pending))
        request = CreateTableRequest(
            name=EntityName(table.name),
            displayName=table.label,
            tableType=TableType.External,
            columns=table.columns,
            databaseSchema=FullyQualifiedEntityName.model_validate(
                fqn.build(
                    self.metadata,
                    entity_type=DatabaseSchema,
                    service_name=ctx.database_service,
                    database_name=ctx.database,
                    schema_name=ctx.database_schema,
                )
            ),
            tableConstraints=constraints or None,
        )
        yield Either(left=None, right=request)
        self.register_record(request)

    def _table_fqn(self, name: str) -> str:
        ctx = self._database_context()
        result = fqn.build(
            self.metadata,
            entity_type=Table,
            service_name=ctx.database_service,
            database_name=ctx.database,
            schema_name=ctx.database_schema,
            table_name=name,
            skip_es_search=True,
        )
        if not result:
            raise ValueError(f"Could not build table FQN for {name}")
        return result

    def yield_table_constraints(self) -> Iterable[Either]:
        with self._deferred_lock:
            deferred, self._deferred = self._deferred, []
        # The server validates referenced columns before creating a table, even within the same bulk request.
        if deferred:
            yield Either(left=None, right=Barrier(reason="sap_s4hana_deferred_foreign_keys"))
        for name, constraints in deferred:
            try:
                table = self.metadata.get_by_name(entity=Table, fqn=name, fields=["tableConstraints"])
                if table is None:
                    yield Either(
                        right=None, left=StackTraceError(name=name, error=f"Table {name} unavailable after ingestion")
                    )
                    continue
                existing = table.tableConstraints or []
                additions = [key for key in constraints if key not in existing]
                if additions:
                    updated = table.model_copy(update={"tableConstraints": existing + additions}, deep=True)
                    yield Either(
                        left=None, right=PatchRequest(original_entity=table, new_entity=updated, override_metadata=True)
                    )
            except Exception as exc:
                yield Either(
                    right=None, left=StackTraceError(name=name, error=str(exc), stackTrace=traceback.format_exc())
                )

    def mark_tables_as_deleted(self):
        # An inaccessible service must never look like an empty schema.
        if self.source_config.includeTables and not self.status.failures:
            yield from super().mark_tables_as_deleted()

    def mark_schemas_as_deleted(self):
        # A skipped or unreadable service must never look like a removed schema.
        if not self.status.failures:
            yield from super().mark_schemas_as_deleted()

    def get_stored_procedures(self):
        return iter(())

    def yield_stored_procedure(self, stored_procedure: object):
        return iter(())

    def yield_tag(self, schema_name: str):
        return iter(())
