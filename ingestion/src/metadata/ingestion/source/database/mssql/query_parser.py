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
MSSQL usage module
"""

import traceback
from abc import ABC
from collections.abc import Iterator
from copy import deepcopy

from sqlalchemy import text
from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.services.connections.database.mssqlConnection import (
    MssqlConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.mssql.queries import (
    MSSQL_GET_QUERY_STORE_DATABASES,
    MSSQL_SQL_STATEMENT_CURRENT_DB,
    MSSQL_SQL_STATEMENT_FROM_QUERY_STORE,
    MSSQL_SQL_STATEMENT_FROM_TABLE,
)
from metadata.ingestion.source.database.mssql.utils import is_query_store_enabled
from metadata.ingestion.source.database.query_parser_source import QueryParserSource
from metadata.utils.filters import filter_by_database
from metadata.utils.logger import ingestion_logger
from metadata.utils.ssl_manager import get_ssl_connection

logger = ingestion_logger()


class MssqlQueryParserSource(QueryParserSource, ABC):
    """
    MSSQL base for Usage and Lineage
    """

    filters: str
    engine: Engine
    _query_store_enabled: bool | None = None
    # Query Store state of the engine currently being iterated in the ingest-all
    # per-database path. None means the single-engine path (use the global decision).
    _active_query_store: bool | None = None

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        """Create class instance"""
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: MssqlConnection = config.serviceConnection.root.config
        if not isinstance(connection, MssqlConnection):
            raise InvalidSourceException(f"Expected MssqlConnection, but got {connection}")
        return cls(config, metadata)

    def uses_query_store(self) -> bool:
        """
        Auto-detect (once per run) whether to read query history from Query Store
        (durable) or the plan-cache DMVs (volatile), logging the chosen source.
        """
        if self._query_store_enabled is None:
            self._query_store_enabled = is_query_store_enabled(self.engine)
            if self._query_store_enabled:
                logger.info("MSSQL query history: Query Store is enabled, using it (durable).")
            else:
                logger.info(
                    "MSSQL query history: Query Store is not enabled or not accessible, using "
                    "plan-cache DMVs which are volatile. Enable Query Store for durable history."
                )
        return self._query_store_enabled

    def resolve_query_log_statement(self) -> str:
        """
        The query-log statement template shared by lineage and usage. In the ingest-all
        per-database path each engine is routed by its own Query Store state: the Query
        Store variant when that database has it, otherwise the database-scoped DMV read.
        On the single-engine path the global decision picks the Query Store variant or
        the instance-wide DMV statement.
        """
        if self.service_connection.queryHistoryTable:
            statement = MSSQL_SQL_STATEMENT_FROM_TABLE
        elif self._active_query_store is None:
            statement = MSSQL_SQL_STATEMENT_FROM_QUERY_STORE if self.uses_query_store() else self.sql_stmt
        elif self._active_query_store:
            statement = MSSQL_SQL_STATEMENT_FROM_QUERY_STORE
        else:
            statement = MSSQL_SQL_STATEMENT_CURRENT_DB
        return statement

    def get_engine(self):
        """
        Query Store is a per-database feature, so when ingesting all databases we read
        each database through its own connection, using its own Query Store when enabled
        and a database-scoped DMV read otherwise. Routing is decided per database, never
        by the initially connected database, so a Query Store database is still used even
        when the connection database has Query Store off. Every database is covered, and
        no database with Query Store is downgraded because another one lacks it. The single
        instance-wide connection is used only for single-database runs. A query history
        table is read once through the service connection.
        """
        if self.service_connection.queryHistoryTable:
            self._active_query_store = None
            yield self.engine
        else:
            yield from self.get_query_history_engines()

    def get_query_history_engines(self) -> Iterator[Engine]:
        if getattr(self.service_connection, "ingestAllDatabases", False):
            yield from self._per_database_engines()
        else:
            self._active_query_store = None
            yield self.engine

    def _per_database_engines(self) -> Iterator[Engine]:
        try:
            databases = list(self._databases_to_scan())
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                "Could not enumerate MSSQL databases for query history, falling back to the "
                "single instance-wide connection: %s",
                exc,
            )
            databases = []
        if not databases:
            self._active_query_store = None
            yield self.engine
            return
        for database in databases:
            try:
                engine = self._engine_for_database(database)
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning("Skipping MSSQL database %s for query history: %s", database, exc)
                continue
            self._active_query_store = is_query_store_enabled(engine)
            if self._active_query_store:
                logger.info(
                    "MSSQL query history for database %s: Query Store is enabled.",
                    database,
                )
            else:
                logger.info(
                    "MSSQL query history for database %s: Query Store is not enabled or not accessible, "
                    "using plan-cache DMVs.",
                    database,
                )
            try:
                yield engine
            finally:
                engine.dispose()
        self._active_query_store = None

    def _databases_to_scan(self) -> Iterator[str]:
        with self.engine.connect() as conn:
            rows = conn.execute(text(MSSQL_GET_QUERY_STORE_DATABASES)).fetchall()
        database_filter = getattr(self.source_config, "databaseFilterPattern", None)
        for row in rows:
            database = row[0]
            if not filter_by_database(database_filter, database):
                yield database

    def _engine_for_database(self, database: str) -> Engine:
        connection = deepcopy(self.service_connection)
        connection.database = database
        return get_ssl_connection(connection)
