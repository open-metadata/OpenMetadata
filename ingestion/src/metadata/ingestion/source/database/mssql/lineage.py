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
MSSQL lineage module
"""

from datetime import datetime
from typing import Iterator  # noqa: UP035

from sqlalchemy.engine import Engine

from metadata.ingestion.source.database.lineage_source import LineageSource
from metadata.ingestion.source.database.mssql.constants import (
    DEFAULT_DATETIME_FORMAT,
    MSSQL_DATEFORMAT_DATETIME_MAP,
)
from metadata.ingestion.source.database.mssql.queries import (
    MSSQL_GET_STORED_PROCEDURE_QUERIES,
    MSSQL_GET_STORED_PROCEDURE_QUERIES_FROM_QUERY_STORE,
    MSSQL_SQL_STATEMENT,
)
from metadata.ingestion.source.database.mssql.query_parser import MssqlQueryParserSource
from metadata.ingestion.source.database.mssql.utils import (
    get_sqlalchemy_engine_dateformat,
)
from metadata.ingestion.source.database.stored_procedures_mixin import (
    StoredProcedureLineageMixin,
)
from metadata.utils.helpers import get_start_and_end


class MssqlLineageSource(MssqlQueryParserSource, StoredProcedureLineageMixin, LineageSource):
    sql_stmt = MSSQL_SQL_STATEMENT

    filters = """
        AND (
            lower(t.text) LIKE '%%select%%into%%'
            OR lower(t.text) LIKE '%%insert%%into%%select%%'
            OR lower(t.text) LIKE '%%update%%'
            OR lower(t.text) LIKE '%%merge%%'
        )
        AND lower(t.text) NOT LIKE '%%create%%procedure%%'
        AND lower(t.text) NOT LIKE '%%create%%function%%'
        AND lower(t.text) NOT LIKE '%%declare%%'
    """

    def get_sql_statement(self, start_time: datetime, end_time: datetime) -> str:
        """
        returns sql statement to fetch query logs.
        """
        server_date_format = get_sqlalchemy_engine_dateformat(self.engine)
        current_datetime_format = MSSQL_DATEFORMAT_DATETIME_MAP.get(server_date_format, DEFAULT_DATETIME_FORMAT)
        return self.resolve_query_log_statement().format(
            start_time=start_time.strftime(current_datetime_format),
            end_time=end_time.strftime(current_datetime_format),
            filters=self.get_filters(),
            query_history_table=self.service_connection.queryHistoryTable,
            result_limit=self.source_config.resultLimit,
        )

    def get_stored_procedure_sql_statement(self) -> str:
        """
        Return the SQL statement to get the stored procedure queries.

        Uses Query Store when enabled (durable, per-statement text tied to the
        parent procedure via object_id), otherwise the plan-cache DMV query, which
        cannot reliably attribute a procedure's DML statements to it.
        """
        start, _ = get_start_and_end(self.source_config.queryLogDuration)
        server_date_format = get_sqlalchemy_engine_dateformat(self.engine)
        current_datetime_format = MSSQL_DATEFORMAT_DATETIME_MAP.get(server_date_format, DEFAULT_DATETIME_FORMAT)
        start = start.strftime(current_datetime_format)
        use_query_store = self._active_query_store if self._active_query_store is not None else self.uses_query_store()
        template = (
            MSSQL_GET_STORED_PROCEDURE_QUERIES_FROM_QUERY_STORE
            if use_query_store
            else MSSQL_GET_STORED_PROCEDURE_QUERIES
        )
        return template.format(start_date=start)

    def get_stored_procedure_engines(self) -> Iterator[Engine]:
        """
        Read stored-procedure query history per database, mirroring get_engine so
        Query Store coverage spans every database on an ingest-all-databases run. A query
        history table replaces only the query log, never the stored-procedure history.
        """
        yield from self.get_query_history_engines()
