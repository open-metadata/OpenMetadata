"""
Exasol system metrics implementation.
"""

import re

from pydantic import TypeAdapter
from sqlalchemy import text
from sqlalchemy.orm import Session

from metadata.generated.schema.entity.data.table import SystemProfile
from metadata.ingestion.source.database.exasol.queries import (
    EXASOL_SYSTEM_METRICS_QUERY,
)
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
from metadata.utils.time_utils import datetime_to_timestamp

DEFAULT_EXASOL_DATABASE = "DEFAULT"

# Exasol currently does not have a fine grain separation for
# DatabaseDMLOperations.MERGE.value into inserts, updates, & deletes.
# To prevent miscalculations, it is not mapped to these operations.


@register_system_metrics(PythonDialects.Exasol)
class ExasolSystemMetricsComputer(SystemMetricsComputer, CacheProvider):
    """Exasol system metrics computer."""

    def __init__(
        self,
        session: Session,
        runner: QueryRunner,
        window: SystemMetricsWindow,
    ):
        self.session = session
        self.window = window
        self.database = DEFAULT_EXASOL_DATABASE
        self.schema = runner.schema_name
        self.table = runner.table_name

    def get_inserts(self) -> list[SystemProfile]:
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{self.table}.{DatabaseDMLOperations.INSERT.value}",
            self._get_queries,
            operation=DatabaseDMLOperations.INSERT.value,
        )
        return get_metric_result(queries, self.table)

    def get_deletes(self) -> list[SystemProfile]:
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{self.table}.{DatabaseDMLOperations.DELETE.value}",
            self._get_queries,
            operation=DatabaseDMLOperations.DELETE.value,
        )
        return get_metric_result(queries, self.table)

    def get_updates(self) -> list[SystemProfile]:
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{self.table}.{DatabaseDMLOperations.UPDATE.value}",
            self._get_queries,
            operation=DatabaseDMLOperations.UPDATE.value,
        )
        return get_metric_result(queries, self.table)

    def _get_queries(self, operation: str) -> list[QueryResult]:
        if not self.schema or not self.table:
            return []

        schema_name = self.schema.upper()
        table_name = self.table.upper()
        table_match_pattern = self._get_table_match_pattern(schema_name, table_name)
        params: dict[str, object] = {
            "database_name": self.database,
            "schema": schema_name,
            "table": table_name,
            "operation": operation,
            "table_match_pattern": table_match_pattern,
            "window_start": self.window.start.replace(tzinfo=None),
            "window_end": self.window.end.replace(tzinfo=None),
        }
        cursor = self.session.execute(text(EXASOL_SYSTEM_METRICS_QUERY), params)

        return [
            QueryResult(
                database_name=row.database,
                schema_name=row.schema,
                table_name=row.table,
                query_text=None,
                query_type=operation,
                start_time=row.starttime,
                rows=row.rows,
            )
            for row in cursor
            if (row.rows is not None) and (row.rows > 0)
        ]

    @staticmethod
    def _get_table_match_pattern(schema_name: str, table_name: str) -> str:
        """Match only the qualified write target of the audited DML statement."""
        schema = re.escape(schema_name)
        table = re.escape(table_name)
        separator = r"(?:\s|--[^\r\n]*[\r\n]|/\*(?:(?!\*/).)*\*/)"
        return (
            rf"(?s)^{separator}*(?:INSERT{separator}+INTO|UPDATE|DELETE{separator}+FROM){separator}+"
            rf'(?:"{schema}"|{schema})\s*\.\s*(?:"{table}"|{table})(?=\s|\(|;|$).*'
        )


def get_metric_result(ddls: list[QueryResult], table_name: str) -> list[SystemProfile]:
    """Convert audit log rows into system profiles."""
    return TypeAdapter(list[SystemProfile]).validate_python(
        [
            {
                "timestamp": datetime_to_timestamp(ddl.start_time, milliseconds=True),
                "operation": ddl.query_type,
                "rowsAffected": ddl.rows,
            }
            for ddl in ddls
            if ddl.table_name.upper() == table_name.upper()
        ]
    )
