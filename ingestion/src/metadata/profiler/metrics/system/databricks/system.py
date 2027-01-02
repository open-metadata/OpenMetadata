import textwrap

from pydantic import TypeAdapter
from sqlalchemy.orm import Session

from metadata.generated.schema.entity.data.table import SystemProfile
from metadata.profiler.metrics.system.dml_operation import DatabaseDMLOperations
from metadata.profiler.metrics.system.system import (
    CacheProvider,
    SystemMetricsComputer,
    SystemMetricsWindow,
    register_system_metrics,
)
from metadata.profiler.orm.registry import PythonDialects
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.profiler_utils import QueryResult
from metadata.utils.sqa_utils import escape_identifier_for_text_clause
from metadata.utils.time_utils import datetime_to_timestamp

SYSTEM_QUERY = textwrap.dedent(
    """
    SELECT
        timestamp AS starttime,
        CASE operation
            WHEN '{merge}' THEN COALESCE(CAST({merge_column} AS BIGINT), 0)
            ELSE COALESCE(CAST({column} AS BIGINT), 0)
        END AS rows,
        {database_literal} AS database,
        {schema_literal} AS schema,
        {table_literal} AS table
    FROM (DESCRIBE HISTORY {database}.{schema}.{table})
    WHERE operation IN ({operations}) AND {history_filter}
    """
)


def _databricks_identifier(name: str | None) -> str:
    """Quote an identifier by doubling embedded backticks."""
    escaped = str(name).replace("`", "``")
    return escape_identifier_for_text_clause(f"`{escaped}`")


def _databricks_literal(value: str | None) -> str:
    """Quote a Databricks string literal using backslash escaping."""
    escaped = str(value).replace("\\", "\\\\").replace("'", "\\'")
    return escape_identifier_for_text_clause(f"'{escaped}'")


@register_system_metrics(PythonDialects.Databricks)
class DatabricksSystemMetricsComputer(SystemMetricsComputer, CacheProvider):
    """Databricks system metrics computer"""

    def __init__(self, session: Session, runner: QueryRunner, catalog: str, window: SystemMetricsWindow):
        self.session = session
        self.table = runner.table_name
        self.database = catalog
        self.history_filter = (
            f"timestamp >= timestamp_seconds({int(window.start.timestamp())}) "
            f"AND timestamp < timestamp_seconds({int(window.end.timestamp())})"
        )
        self.schema = runner.schema_name

    def _history_query(self, column: str, merge_column: str, operations: str) -> str:
        return SYSTEM_QUERY.format(
            column=column,
            merge_column=merge_column,
            merge=DatabaseDMLOperations.MERGE.value,
            database=_databricks_identifier(self.database),
            schema=_databricks_identifier(self.schema),
            table=_databricks_identifier(self.table),
            database_literal=_databricks_literal(self.database),
            schema_literal=_databricks_literal(self.schema),
            table_literal=_databricks_literal(self.table),
            operations=operations,
            history_filter=self.history_filter,
        )

    def _get_metrics_from_queries(self, ddls: list[QueryResult], operation: str) -> list[SystemProfile]:
        return TypeAdapter(list[SystemProfile]).validate_python(
            [
                {
                    "timestamp": datetime_to_timestamp(ddl.start_time, milliseconds=True),
                    "operation": operation,
                    "rowsAffected": ddl.rows,
                }
                for ddl in ddls
            ]
        )

    def get_inserts(self) -> list[SystemProfile]:
        operations = ", ".join(
            [
                f"'{DatabaseDMLOperations.WRITE.value}'",
                f"'{DatabaseDMLOperations.MERGE.value}'",
            ]
        )
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{self.table}.{DatabaseDMLOperations.INSERT.value}",
            self._get_query_results,
            self.session,
            self._history_query(
                column="operationMetrics.numOutputRows",
                merge_column="operationMetrics.numTargetRowsInserted",
                operations=operations,
            ),
            DatabaseDMLOperations.INSERT.value,
        )
        return self._get_metrics_from_queries(queries, DatabaseDMLOperations.INSERT.value)

    def get_deletes(self) -> list[SystemProfile]:
        operations = ", ".join(
            [
                f"'{DatabaseDMLOperations.DELETE.value}'",
                f"'{DatabaseDMLOperations.MERGE.value}'",
            ]
        )
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{self.table}.{DatabaseDMLOperations.DELETE.value}",
            self._get_query_results,
            self.session,
            self._history_query(
                column="operationMetrics.numDeletedRows",
                merge_column="operationMetrics.numTargetRowsDeleted",
                operations=operations,
            ),
            DatabaseDMLOperations.DELETE.value,
        )
        return self._get_metrics_from_queries(queries, DatabaseDMLOperations.DELETE.value)

    def get_updates(self) -> list[SystemProfile]:
        operations = ", ".join(
            [
                f"'{DatabaseDMLOperations.UPDATE.value}'",
                f"'{DatabaseDMLOperations.MERGE.value}'",
            ]
        )
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{self.table}.{DatabaseDMLOperations.UPDATE.value}",
            self._get_query_results,
            self.session,
            self._history_query(
                column="operationMetrics.numUpdatedRows",
                merge_column="operationMetrics.numTargetRowsUpdated",
                operations=operations,
            ),
            DatabaseDMLOperations.UPDATE.value,
        )
        return self._get_metrics_from_queries(queries, DatabaseDMLOperations.UPDATE.value)
