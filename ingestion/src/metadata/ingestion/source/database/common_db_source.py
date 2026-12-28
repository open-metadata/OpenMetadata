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
Generic source to build SQL connectors.
"""

import copy
import traceback
from abc import ABC
from collections import OrderedDict
from collections.abc import Iterable
from copy import deepcopy
from typing import Any, cast

from pydantic import BaseModel
from sqlalchemy.engine import Connection
from sqlalchemy.engine.base import Engine
from sqlalchemy.engine.reflection import Inspector
from sqlalchemy.inspection import inspect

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
    ConstraintType,
    Table,
    TableConstraint,
    TablePartition,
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
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SourceUrl,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.session import create_and_bind_thread_safe_session
from metadata.ingestion.models.custom_basemodel_validation import replace_separators
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.patch_request import PatchedEntity, PatchRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
    get_connection,
)
from metadata.ingestion.source.database.database_service import DatabaseServiceSource
from metadata.ingestion.source.database.sql_column_handler import SqlColumnHandlerMixin
from metadata.ingestion.source.database.sqlalchemy_source import SqlAlchemySource
from metadata.ingestion.source.database.stored_procedures_mixin import QueryByProcedure
from metadata.utils import fqn
from metadata.utils.constraints import (
    get_relationship_type,
    resolve_column_names,
    resolve_name,
)
from metadata.utils.filters import filter_by_table
from metadata.utils.helpers import retry_with_docker_host
from metadata.utils.logger import ingestion_logger
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init

logger = ingestion_logger()

_SCHEMA_TABLE_CACHE_MAX_SIZE = 256


def _resolve_referred_table_by_case(
    metadata: OpenMetadata,
    schema_fqn: str,
    referred_table_name: str,
    schema_table_cache: OrderedDict[str, list[tuple[str, str]]] | None = None,
) -> tuple[Table | None, str | None]:
    """
    Resolve a referred table case-insensitively within `schema_fqn` when an exact FQN
    lookup misses (e.g. SQLite `REFERENCES country(id)` targeting table `Country`).
    """
    if schema_table_cache is not None and schema_fqn in schema_table_cache:
        schema_table_cache.move_to_end(schema_fqn)
        entries = schema_table_cache[schema_fqn]
    else:
        entries = [
            (
                model_str(table.name),
                model_str(table.fullyQualifiedName) or f"{schema_fqn}.{model_str(table.name)}",
            )
            for table in metadata.list_all_entities(entity=Table, params={"databaseSchema": schema_fqn})
            if table.name
        ]
        if schema_table_cache is not None:
            schema_table_cache[schema_fqn] = entries
            if len(schema_table_cache) > _SCHEMA_TABLE_CACHE_MAX_SIZE:
                schema_table_cache.popitem(last=False)

    matched_name = resolve_name(referred_table_name, (name for name, _ in entries))
    if not matched_name or matched_name == referred_table_name:
        return None, None
    matched_fqn = next(table_fqn for name, table_fqn in entries if name == matched_name)
    return metadata.get_by_name(entity=Table, fqn=matched_fqn, fields=["tableConstraints"]), matched_fqn


class ColumnAndReferredColumn(BaseModel):
    table_name: str
    schema_name: str
    db_name: str | None
    column: dict


class TableNameAndType(BaseModel):
    """
    Helper model for passing down
    names and types of tables
    """

    name: str
    type_: TableType = TableType.Regular


# pylint: disable=too-many-public-methods
class CommonDbSourceService(DatabaseServiceSource, SqlColumnHandlerMixin, SqlAlchemySource, ABC):
    """
    - fetch_column_tags implemented at SqlColumnHandler. Sources should override this when needed
    """

    @retry_with_docker_host()
    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        self.config = config
        self.source_config: DatabaseServiceMetadataPipeline = self.config.sourceConfig.config

        self.metadata = metadata

        # It will be one of the Unions. We don't know the specific type here.
        self.service_connection = self.config.serviceConnection.root.config

        self.ssl_manager = None
        self.ssl_manager: SSLManager = check_ssl_and_init(self.service_connection)
        if self.ssl_manager:
            self.service_connection = self.ssl_manager.setup_ssl(self.service_connection)

        self._connection_map = {}  # Lazy init as well
        self._inspector_map = {}

        self._connection = create_connection(self.service_connection)
        self.engine: Engine = self._select_engine(self._connection, self.service_connection)
        self.session = create_and_bind_thread_safe_session(self.engine)

        # Flag the connection for the test connection
        self.connection_obj = self.engine
        try:
            with close_on_failure(self._connection):
                self.test_connection()
        except Exception:
            # The engine of a connector with no connection_class is unowned, and
            # the SSL temp files are the source's rather than the owner's until
            # they move into a BaseConnection hook. Both are released here.
            if self._connection is None:
                self._release_engine()
            if self.ssl_manager:
                self.ssl_manager.cleanup_temp_files()
            raise

        self.table_constraints = None
        self.database_source_state = set()
        self.context.get_global().table_constrains = []
        self.context.get_global().foreign_tables = []
        self.context.set_threads(self.source_config.threads)
        super().__init__()

    def _select_engine(self, connection: BaseConnection | None, service_connection: BaseModel) -> Engine:
        """Engine for metadata extraction. Sources with a separate metadata
        endpoint (e.g. Hive metastore) override this; the connection's default
        client stays the data-plane engine for profiler/data quality."""
        return connection.client if connection else get_connection(service_connection)

    def set_inspector(self, database_name: str) -> None:
        """
        When sources override `get_database_names`, they will need
        to setup multiple inspectors. They can use this function.
        :param database_name: new database to set
        """

        self._release_engine()
        logger.info(f"Ingesting from database: {database_name}")

        new_service_connection = deepcopy(self.service_connection)
        new_service_connection.database = database_name
        self._connection = create_connection(new_service_connection)
        self.engine = self._select_engine(self._connection, new_service_connection)
        self.session = create_and_bind_thread_safe_session(self.engine)
        self.connection_obj = self.engine

    def _release_engine(self) -> None:
        # Close fairies first so _ConnectionRecord drops its pool reference;
        # dispose alone leaves them orphaned and causes _finalize_fairy
        # RecursionErrors at GC time. Clearing _inspector_map is what
        # actually frees Inspector.info_cache — dispose() does not.
        if getattr(self, "engine", None) is None:
            return
        for conn in self._connection_map.values():
            try:
                conn.close()
            except Exception:  # pylint: disable=broad-except
                logger.debug("Connection already closed", exc_info=True)
        self._connection_map = {}
        self._inspector_map = {}
        session = getattr(self, "session", None)
        if session is not None:
            try:
                session.remove()
            except Exception:  # pylint: disable=broad-except
                logger.debug("Session cleanup failed", exc_info=True)
            self.session = None
        try:
            self.engine.dispose()
        except Exception as exc:  # pylint: disable=broad-except
            logger.error(f"Failed to dispose engine: {exc}")
        self.engine = None
        self.connection_obj = None
        if self._connection is not None:
            self._connection.close()
            self._connection = None

    def get_database_names(self) -> Iterable[str]:
        """
        Default case with a single database.

        It might come informed - or not - from the source.

        Sources with multiple databases should overwrite this and
        apply the necessary filters.
        """
        custom_database_name = self.service_connection.__dict__.get("databaseName")

        database_name = self.service_connection.__dict__.get("database", custom_database_name or "default")

        yield database_name

    def get_database_description(self, database_name: str) -> str | None:
        """
        Method to fetch the database description
        by default there will be no database description
        """

    def get_schema_description(self, schema_name: str) -> str | None:
        """
        Method to fetch the schema description
        by default there will be no schema description
        """

    def get_stored_procedure_description(self, stored_procedure: str) -> str | None:
        """
        Method to fetch the stored procedure description
        by default there will be no stored procedure description
        """

    def yield_database(self, database_name: str) -> Iterable[Either[CreateDatabaseRequest]]:
        """
        From topology.
        Prepare a database request and pass it to the sink
        """

        description = (
            Markdown(db_description) if (db_description := self.get_database_description(database_name)) else None
        )
        source_url = SourceUrl(source_url) if (source_url := self.get_source_url(database_name=database_name)) else None

        # Store database owner in context BEFORE yielding (for multi-threading)
        # This ensures worker threads get the correct parent_owner when they copy context
        database_owner_ref = self.get_database_owner_ref(database_name)
        if database_owner_ref and database_owner_ref.root:
            # Store ALL owner names (support multiple owners for inheritance)
            database_owner_names = [owner.name for owner in database_owner_ref.root]
            # If only one owner, store as string; otherwise store as list
            database_owner = database_owner_names[0] if len(database_owner_names) == 1 else database_owner_names
            self.context.get().upsert("database_owner", database_owner)
        else:
            # Clear context to avoid residual owner from previous database
            self.context.get().upsert("database_owner", None)

        database_request = CreateDatabaseRequest(
            name=EntityName(database_name),
            service=FullyQualifiedEntityName(self.context.get().database_service),
            description=description,
            sourceUrl=source_url,
            tags=self.get_database_tag_labels(database_name=database_name),
            owners=database_owner_ref,
        )

        yield Either(right=database_request)
        self.register_record_database_request(database_request=database_request)

    def get_raw_database_schema_names(self) -> Iterable[str]:
        if self.service_connection.__dict__.get("databaseSchema"):
            yield self.service_connection.databaseSchema
        else:
            for schema_name in self.inspector.get_schema_names():  # noqa: UP028
                yield schema_name

    def get_database_schema_names(self) -> Iterable[str]:
        """
        return schema names
        """
        yield from self._get_filtered_schema_names()

    def yield_database_schema(self, schema_name: str) -> Iterable[Either[CreateDatabaseSchemaRequest]]:
        """
        From topology.
        Prepare a database schema request and pass it to the sink
        """

        description = Markdown(db_description) if (db_description := self.get_schema_description(schema_name)) else None
        source_url = (
            SourceUrl(source_url)
            if (source_url := self.get_source_url(database_name=self.context.get().database, schema_name=schema_name))
            else None
        )

        # Store schema owner in context BEFORE yielding (for multi-threading)
        # This ensures worker threads get the correct parent_owner when they copy context
        schema_owner_ref = self.get_schema_owner_ref(schema_name)
        if schema_owner_ref and schema_owner_ref.root:
            # Store ALL owner names (support multiple owners for inheritance)
            schema_owner_names = [owner.name for owner in schema_owner_ref.root]
            # If only one owner, store as string; otherwise store as list
            schema_owner = schema_owner_names[0] if len(schema_owner_names) == 1 else schema_owner_names
            self.context.get().upsert("schema_owner", schema_owner)
        else:
            # Clear schema_owner if not present, tables will inherit from database_owner
            self.context.get().upsert("schema_owner", None)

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
            description=description,
            sourceUrl=source_url,
            tags=self.get_schema_tag_labels(schema_name=schema_name),
            owners=schema_owner_ref,
        )

        yield Either(right=schema_request)
        self.register_record_schema_request(schema_request=schema_request)

    @staticmethod
    def get_table_description(schema_name: str, table_name: str, inspector: Inspector) -> str:
        description = None
        try:
            table_info: dict = inspector.get_table_comment(table_name, schema_name)
        # Catch any exception without breaking the ingestion
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Table description error for table [{schema_name}.{table_name}]: {exc}")
        else:
            description = table_info.get("text")
        return description

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Connect to the source database to get the table
        name and type. By default, use the inspector method
        to get the names and pass the Regular type.

        This is useful for sources where we need fine-grained
        logic on how to handle table types, e.g., external, foreign,...
        """

        return [TableNameAndType(name=table_name) for table_name in self.inspector.get_table_names(schema_name) or []]

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Connect to the source database to get the view
        name and type. By default, use the inspector method
        to get the names and pass the View type.

        This is useful for sources where we need fine-grained
        logic on how to handle table types, e.g., material views,...
        """

        return [
            TableNameAndType(name=table_name, type_=TableType.View)
            for table_name in self.inspector.get_view_names(schema_name) or []
        ]

    def get_tables_name_and_type(self) -> Iterable[tuple[str, TableType]] | None:
        """
        Handle table and views.

        Fetches them up using the context information and
        the inspector set when preparing the db.

        :return: tables or views, depending on config
        """
        schema_name = self.context.get().database_schema
        if self.source_config.includeTables:
            try:
                table_iter = self.query_table_names_and_types(schema_name)
            except Exception as err:
                logger.warning(f"Fetching table list failed for schema {schema_name} due to - {err}")
                logger.debug(traceback.format_exc())
                table_iter = []
            for table_and_type in table_iter:
                try:
                    table_name = self.standardize_table_name(schema_name, table_and_type.name)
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
                except Exception as err:
                    logger.warning(f"Skipping table {table_and_type.name!r} in schema {schema_name} due to - {err}")
                    logger.debug(traceback.format_exc())
                    continue
                yield table_name, table_and_type.type_

        if self.source_config.includeViews:
            try:
                view_iter = self.query_view_names_and_types(schema_name)
            except Exception as err:
                logger.warning(f"Fetching view list failed for schema {schema_name} due to - {err}")
                logger.debug(traceback.format_exc())
                view_iter = []
            for view_and_type in view_iter:
                try:
                    view_name = self.standardize_table_name(schema_name, view_and_type.name)
                    view_fqn = fqn.build(
                        self.metadata,
                        entity_type=Table,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=self.context.get().database_schema,
                        table_name=view_name,
                        skip_es_search=True,
                    )

                    if filter_by_table(
                        self.source_config.tableFilterPattern,
                        (view_fqn if self.source_config.useFqnForFiltering else view_name),
                    ):
                        self.status.filter(
                            view_fqn,
                            "Table Filtered Out",
                        )
                        continue
                except Exception as err:
                    logger.warning(f"Skipping view {view_and_type.name!r} in schema {schema_name} due to - {err}")
                    logger.debug(traceback.format_exc())
                    continue
                yield view_name, view_and_type.type_

    def get_schema_definition(
        self,
        table_type: TableType,
        table_name: str,
        schema_name: str,
        inspector: Inspector,
    ) -> str | None:
        """
        Get the DDL statement or View Definition for a table
        """
        try:
            schema_definition = None
            # Lineage qualified table types to be considered for view definition
            if table_type in (
                TableType.View,
                TableType.MaterializedView,
                TableType.SecureView,
                TableType.Dynamic,
                TableType.Stream,
            ):
                schema_definition = inspector.get_view_definition(table_name, schema_name)
            elif hasattr(inspector, "get_table_ddl") and self.source_config.includeDDL:
                schema_definition = inspector.get_table_ddl(self.connection, table_name, schema_name)
            schema_definition = str(schema_definition).strip() if schema_definition is not None else None
            return schema_definition  # noqa: RET504, TRY300

        except NotImplementedError:
            logger.debug("Schema definition not implemented")

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.debug(f"Failed to fetch schema definition for {table_name}: {exc}")
        return None

    def is_partition(  # pylint: disable=unused-argument
        self,
        table_name: str,
        schema_name: str,
        inspector: Inspector,
    ) -> bool:
        return False

    def get_table_partition_details(  # pylint: disable=unused-argument
        self,
        table_name: str,
        schema_name: str,
        inspector: Inspector,
    ) -> tuple[bool, TablePartition | None]:
        """
        check if the table is partitioned table and return the partition details
        """
        return False, None  # By default the table will be a Regular Table

    def should_preserve_table_type_when_partitioned(self, table_type: TableType) -> bool:
        return table_type in (TableType.View, TableType.MaterializedView)

    def yield_tag(self, schema_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        We don't have a generic source implementation for handling tags.

        Each source should implement its own when needed
        """

    def get_stored_procedures(self) -> Iterable[Any]:
        """Not implemented"""

    def yield_stored_procedure(self, stored_procedure: Any) -> Iterable[Either[CreateStoredProcedureRequest]]:
        """Not implemented"""

    def get_stored_procedure_queries(self) -> Iterable[QueryByProcedure]:
        """Not Implemented"""

    def get_location_path(self, table_name: str, schema_name: str) -> str | None:
        """
        Method to fetch the location path of the table
        by default there will be no location path
        """

    def get_table_extensions(
        self,
        table_name: str,  # pyright: ignore[reportUnusedParameter]
        table_type: TableType | None = None,  # pyright: ignore[reportUnusedParameter]
    ):
        """
        Method to fetch the extensions of the table
        """

    def get_table_aliases(
        self,
        table_name: str,  # pyright: ignore[reportUnusedParameter]
        schema_name: str,  # pyright: ignore[reportUnusedParameter]
    ) -> list[str] | None:
        """
        Alternate fully qualified SQL names that resolve to this table.

        Connectors that expose database-native alternate names for a table
        override this. The list is source-managed: it is recomputed from the
        source on every run and replaces whatever is stored.
        """

    def prepare_table_request(self, request: CreateTableRequest) -> CreateTableRequest:
        """Finalize catalog identity after physical metadata extraction."""
        return request

    def yield_table(self, table_name_and_type: tuple[str, TableType]) -> Iterable[Either[CreateTableRequest]]:
        """
        From topology.
        Prepare a table request and pass it to the sink
        """
        table_name, table_type = table_name_and_type
        schema_name = self.context.get().database_schema
        try:
            (
                columns,
                table_constraints,
                foreign_columns,
            ) = self.get_columns_and_constraints(
                schema_name=schema_name,
                table_type=table_type,
                table_name=table_name,
                db_name=self.context.get().database,
                inspector=self.inspector,
            )

            schema_definition = self.get_schema_definition(
                table_type=table_type,
                table_name=table_name,
                schema_name=schema_name,
                inspector=self.inspector,
            )

            table_constraints = self.update_table_constraints(
                schema_name=schema_name,
                table_name=table_name,
                db_name=self.context.get().database,
                table_constraints=table_constraints,
                foreign_columns=foreign_columns,
                columns=columns,
            )
            table_constraints = self.normalize_table_constraints(table_constraints, columns)

            description = (
                Markdown(db_description)
                if (
                    db_description := self.get_table_description(
                        schema_name=schema_name,
                        table_name=table_name,
                        inspector=self.inspector,
                    )
                )
                else None
            )

            table_aliases = self.get_table_aliases(table_name=table_name, schema_name=schema_name)

            table_request = CreateTableRequest(
                name=EntityName(table_name),
                tableType=table_type,
                description=description,
                columns=columns,
                tableConstraints=table_constraints,
                schemaDefinition=schema_definition,
                databaseSchema=FullyQualifiedEntityName(
                    fqn.build(
                        metadata=self.metadata,
                        entity_type=DatabaseSchema,
                        service_name=self.context.get().database_service,
                        database_name=self.context.get().database,
                        schema_name=schema_name,
                    )
                ),
                tags=self.get_tag_labels(table_name=table_name),
                sourceUrl=self.get_source_url(
                    table_name=table_name,
                    schema_name=schema_name,
                    database_name=self.context.get().database,
                    table_type=table_type,
                ),
                owners=self.get_owner_ref(table_name=table_name),
                locationPath=self.get_location_path(table_name=table_name, schema_name=schema_name),
                extension=self.get_table_extensions(table_name=table_name, table_type=table_type),
                aliases=([FullyQualifiedEntityName(alias) for alias in table_aliases] if table_aliases else None),
            )

            is_partitioned, partition_details = self.get_table_partition_details(
                table_name=table_name, schema_name=schema_name, inspector=self.inspector
            )
            if is_partitioned:
                if not self.should_preserve_table_type_when_partitioned(table_type):
                    # Preserve the existing string value; direct assignment does not run Pydantic enum coercion.
                    table_request.tableType = TableType.Partitioned.value  # pyright: ignore[reportAttributeAccessIssue]
                table_request.tablePartition = partition_details

            table_request = self.prepare_table_request(table_request)
            yield Either(right=table_request)

            # Register the request that we'll handle during the deletion checks
            self.register_record(table_request=table_request)

        except Exception as exc:
            error = (
                f"Unexpected exception to yield table "
                f"(database=[{self.context.get().database}], schema=[{schema_name}], table=[{table_name}]): {exc}"
            )
            yield Either(left=StackTraceError(name=table_name, error=error, stackTrace=traceback.format_exc()))

    def _prepare_foreign_constraints(  # pylint: disable=too-many-arguments, too-many-locals
        self,
        supports_database: bool,
        column: dict,
        table_name: str,
        schema_name: str,
        db_name: str,
        columns: list[Column],
        add_to_global: bool = True,
        schema_table_cache: OrderedDict[str, list[tuple[str, str]]] | None = None,
        table_constraints: list[TableConstraint] | None = None,
    ):
        """
        Method to prepare the foreign constraints
        """
        database_name = (column.get("referred_database") if supports_database else None) or self.context.get().database  # pyright: ignore[reportAttributeAccessIssue]

        referred_schema = column.get("referred_schema") or schema_name
        referred_table_name = column.get("referred_table")
        # Quote each part so a name with a dot (e.g. table "my.parent") matches its catalog FQN.
        schema_fqn = ".".join(
            fqn.quote_name(str(part))
            for part in (self.context.get().database_service, database_name, referred_schema)  # pyright: ignore[reportAttributeAccessIssue]
        )
        catalog_table_name = replace_separators(str(referred_table_name))
        referred_table_fqn = f"{schema_fqn}.{fqn.quote_name(catalog_table_name)}"
        referred_table = self.metadata.get_by_name(entity=Table, fqn=referred_table_fqn, fields=["tableConstraints"])
        if referred_table is None and not add_to_global and referred_table_name:
            resolved_table, resolved_fqn = _resolve_referred_table_by_case(
                self.metadata,
                schema_fqn,
                referred_table_name,
                schema_table_cache=schema_table_cache,
            )
            if resolved_table is not None and resolved_fqn is not None:
                referred_table = resolved_table
                referred_table_fqn = resolved_fqn
        referred_columns = (
            resolve_column_names(column["referred_columns"], referred_table.columns) if referred_table else None
        )
        if referred_table is None or referred_columns is None:
            # The referred table, or a column added to it in this run, may only reach the
            # server later in the run, so retry once every table has been ingested.
            if add_to_global:
                column_and_referred_columns = ColumnAndReferredColumn(
                    table_name=table_name,
                    schema_name=schema_name,
                    db_name=db_name,
                    column=column,
                )
                self.context.get_global().foreign_tables.append(column_and_referred_columns)
            elif referred_table:
                logger.warning(
                    "Skipping foreign key of [%s.%s]: referred columns %s don't each match exactly one column of [%s]",
                    schema_name,
                    table_name,
                    column["referred_columns"],
                    referred_table_fqn,
                )
            else:
                logger.warning(
                    "Skipping foreign key of [%s.%s]: referred table [%s] doesn't match a unique table in [%s]",
                    schema_name,
                    table_name,
                    referred_table_name,
                    schema_fqn,
                )
            return None
        referred_column_fqns = []
        for referred_column in referred_columns:
            column_segment = fqn.quote_name(replace_separators(referred_column))
            referred_column_fqns.append(FullyQualifiedEntityName(f"{referred_table_fqn}.{column_segment}"))
        relationship_type = get_relationship_type(
            {**column, "referred_columns": referred_columns},
            referred_table.columns,
            columns,
            referred_table_constraints=referred_table.tableConstraints,
            table_constraints=table_constraints,
        )
        return TableConstraint(
            constraintType=ConstraintType.FOREIGN_KEY,
            columns=column.get("constrained_columns"),
            referredColumns=referred_column_fqns,
            relationshipType=relationship_type,
        )

    def _get_foreign_constraints(
        self,
        table_name,
        schema_name,
        db_name,
        foreign_columns: list[dict],
        columns: list[Column],
        table_constraints: list[TableConstraint] | None = None,
    ) -> list[TableConstraint]:
        """
        Search the referred table for foreign constraints
        and get referred column fqn
        """
        supports_database = hasattr(self.service_connection, "supportsDatabase")

        foreign_constraints = []
        for column in foreign_columns:
            foreign_constraint = self._prepare_foreign_constraints(
                supports_database,
                column,
                table_name,
                schema_name,
                db_name,
                columns,
                table_constraints=table_constraints,
            )
            if foreign_constraint and foreign_constraint not in foreign_constraints:
                foreign_constraints.append(foreign_constraint)

        return foreign_constraints

    def update_table_constraints(
        self,
        table_name,
        schema_name,
        db_name,
        table_constraints,
        foreign_columns,
        columns,
    ) -> list[TableConstraint]:
        """
        From topology.
        process the table constraints of all tables
        """
        foreign_table_constraints = self._get_foreign_constraints(
            table_name, schema_name, db_name, foreign_columns, columns, table_constraints=table_constraints
        )
        if foreign_table_constraints:
            if table_constraints:
                table_constraints.extend(
                    constraint
                    for constraint in foreign_table_constraints
                    if constraint and constraint not in table_constraints
                )
            else:
                table_constraints = foreign_table_constraints
        return self._filter_invalid_constraints(columns, table_constraints)

    @property
    def connection(self) -> Connection:
        """
        Return the SQLAlchemy connection
        """
        thread_id = self.context.get_current_thread_id()

        if not self._connection_map.get(thread_id):
            self._connection_map[thread_id] = self.engine.connect()

        return self._connection_map[thread_id]

    @property
    def inspector(self) -> Inspector:
        thread_id = self.context.get_current_thread_id()

        if not self._inspector_map.get(thread_id):
            self._inspector_map[thread_id] = inspect(self.connection)

        return self._inspector_map[thread_id]

    def close(self):
        self._release_engine()
        if hasattr(self, "ssl_manager") and self.ssl_manager:
            self.ssl_manager = cast(SSLManager, self.ssl_manager)  # noqa: TC006
            self.ssl_manager.cleanup_temp_files()

    def fetch_table_tags(
        self,
        table_name: str,
        schema_name: str,
        inspector: Inspector,
    ) -> None:
        """
        Method to fetch tags associated with table
        """

    def standardize_table_name(self, schema_name: str, table: str) -> str:
        """
        This method is interesting to be maintained in case
        some connector, such as BigQuery, needs to perform
        some added logic here.

        Returning `table` is just the default implementation.
        """
        return table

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

    def yield_table_constraints(self) -> Iterable[Either[PatchedEntity]]:
        """
        Process remaining table constraints by patching the table
        """
        supports_database = hasattr(self.service_connection, "supportsDatabase")

        # One PATCH per table: fewer round trips than one per deferred FK.
        grouped: dict[str, list[ColumnAndReferredColumn]] = {}
        for foreign_table in self.context.get_global().foreign_tables or []:
            table_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Table,
                service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                database_name=foreign_table.db_name,
                schema_name=foreign_table.schema_name,
                table_name=foreign_table.table_name,
            )
            if not table_fqn:
                logger.warning(
                    "Could not build FQN for table [%s.%s], skipping its foreign key constraints",
                    foreign_table.schema_name,
                    foreign_table.table_name,
                )
                continue
            grouped.setdefault(table_fqn, []).append(foreign_table)

        schema_table_cache: OrderedDict[str, list[tuple[str, str]]] = OrderedDict()
        for table_fqn, foreign_table_list in grouped.items():
            try:
                # tableConstraints is not a default field: without it the table comes back with
                # tableConstraints=None, the patch becomes `add /tableConstraints` and replaces
                # every constraint already stored (PK/UNIQUE and FKs resolved at creation time).
                table = self.metadata.get_by_name(entity=Table, fqn=table_fqn, fields=["tableConstraints"])
                if not table:
                    continue

                foreign_constraints = []
                for foreign_table in foreign_table_list:
                    foreign_constraint = self._prepare_foreign_constraints(
                        supports_database,
                        foreign_table.column,
                        foreign_table.table_name,
                        foreign_table.schema_name,
                        foreign_table.db_name,  # pyright: ignore[reportArgumentType]
                        table.columns,
                        False,
                        schema_table_cache=schema_table_cache,
                        table_constraints=table.tableConstraints,
                    )
                    if foreign_constraint:
                        foreign_constraints.append(foreign_constraint)

                if foreign_constraints:
                    new_entity = copy.deepcopy(table)
                    new_entity.tableConstraints = (new_entity.tableConstraints or []) + foreign_constraints
                    patch_request = PatchRequest(
                        original_entity=table,
                        new_entity=new_entity,
                        override_metadata=True,
                    )
                    yield Either(right=patch_request)
            except Exception as exc:
                first = foreign_table_list[0]
                yield Either(
                    left=StackTraceError(
                        name=str(first.table_name),
                        error=f"Error to yield tableConstraints for {str(first.table_name)}: {exc}",  # noqa: RUF010
                        stackTrace=traceback.format_exc(),
                    )
                )
