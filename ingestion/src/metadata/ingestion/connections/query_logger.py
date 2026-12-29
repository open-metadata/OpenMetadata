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
#  pylint: disable=W0613

"""
Query tracking implementation using SQLAlchemy event listeners
"""

from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel, ConfigDict
from sqlalchemy.event import listen
from sqlalchemy.sql.elements import TextClause

from metadata.ingestion.connections.headers import FIRST_WORD, _executable_start
from metadata.utils.logger import ingestion_logger
from metadata.utils.operation_metrics import OperationMetricsState

logger = ingestion_logger()


class QueryInfo(BaseModel):
    """Class to store information about a query execution"""

    model_config = ConfigDict(arbitrary_types_allowed=True)

    statement: str | TextClause
    parameters: dict[str, Any] | tuple[Any, ...] | None
    start_time: datetime
    end_time: datetime | None = None
    duration_ms: float | None = None
    error: Exception | None = None


class QueryLogger:
    """Class to track SQL query execution using SQLAlchemy event listeners"""

    def __init__(self):
        self._current_query: QueryInfo | None = None

    def before_cursor_execute(
        self,
        conn: Any,
        cursor: Any,
        statement: str | TextClause,
        parameters: dict[str, Any] | None,
        context: Any,
        executemany: bool,
    ) -> tuple[str | TextClause, dict[str, Any] | None]:
        """Event listener for before cursor execute"""
        query = QueryInfo(
            statement=statement,
            parameters=parameters,
            start_time=datetime.now(timezone.utc),
        )
        # Store on the per-execution context so concurrent executions on a shared
        # engine don't overwrite each other (an engine-wide slot would let the next
        # ``before_cursor_execute`` clobber a still-running query). Fall back to the
        # instance slot only when context is unavailable (direct unit-test calls).
        if context is not None:
            context._om_query_info = query
        else:
            self._current_query = query
        return statement, parameters

    def after_cursor_execute(
        self,
        conn: Any,
        cursor: Any,
        statement: str | TextClause,
        parameters: dict[str, Any] | None,
        context: Any,
        executemany: bool,
    ) -> None:
        """Event listener for after cursor execute"""
        if context is not None:
            query = getattr(context, "_om_query_info", None)
            context._om_query_info = None
        else:
            query = self._current_query
            self._current_query = None
        if query:
            query.end_time = datetime.now(timezone.utc)
            query.duration_ms = (query.end_time - query.start_time).total_seconds() * 1000

            logger.debug(
                "Query execution details:\n"
                f"  Start Time: {query.start_time}\n"
                f"  End Time: {query.end_time}\n"
                f"  Duration: {query.duration_ms:.2f} ms\n"
                f"  Query: {query.statement}\n"
                f"  Parameters: {query.parameters}"
            )

            operation_type = self._extract_query_type(query.statement)
            OperationMetricsState().record_operation(
                category="source_db_queries",
                operation=operation_type,
                duration_ms=query.duration_ms,
            )

    @staticmethod
    def _extract_query_type(statement: str | TextClause) -> str:
        """Extract the query type (SELECT, INSERT, etc.) from a SQL statement.

        Leading comments are skipped first: the OpenMetadata query-comment
        header (``/* {...} */``) that ``inject_query_header`` prepends to every
        statement, or a comment written by the user, must not become the
        recorded operation.
        """
        if isinstance(statement, TextClause):
            statement = str(statement)

        if not statement:
            return "UNKNOWN"

        start = _executable_start(statement)
        if start is None:
            return "UNKNOWN"

        match = FIRST_WORD.search(statement, start)
        return match.group(0).upper() if match else "UNKNOWN"


def attach_query_tracker(engine: Any) -> QueryLogger:
    """
    Attach query tracking event listeners to a SQLAlchemy engine

    Args:
        engine: SQLAlchemy engine to attach listeners to

    Returns:
        QueryLogger instance that can be used to access query execution data
    """
    tracker = QueryLogger()

    listen(
        engine,
        "before_cursor_execute",
        tracker.before_cursor_execute,
        retval=True,
    )
    listen(
        engine,
        "after_cursor_execute",
        tracker.after_cursor_execute,
    )

    return tracker
