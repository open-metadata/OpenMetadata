# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Tests for the official MySQL general_log / slow_log query history path.

Official MysqlQueryParserSource reads mysql.general_log (or
mysql.slow_log when useSlowLogs is set). CSV file input is unchanged
and must not be rewritten by any catalog-segment swap.
"""

from __future__ import annotations

from pathlib import Path
from typing import Any

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.mysql_query_log import (
    MYSQL_QUERY_LOG_SPEC,
    MYSQL_SLOW_LOG_SPEC,
    MYSQL_SLOW_LOG_SQL_TEMPLATE,
    MYSQL_SQL_TEMPLATE,
    mysql_query_log_spec_for_connection,
)
from smartmetadata_ingestion.connectors.mysql_usage import MysqlUsageSource
from smartmetadata_ingestion.lineage.dialect import Dialect
from smartmetadata_ingestion.lineage.query_filters import lineage_spec_for
from smartmetadata_ingestion.records import FieldSource, TableQueryRecord

COLUMNS = [
    "query_text",
    "user_name",
    "start_time",
    "end_time",
    "duration",
    "cost",
    "query_type",
    "aborted",
    "database_name",
    "schema_name",
]


class FakeCursor:
    def __init__(self, rows: list[tuple]) -> None:
        self._rows = rows
        self.statements: list[str] = []
        self.description = [(column, None) for column in COLUMNS]

    def execute(self, statement: str, *args: Any) -> None:
        self.statements.append(statement)

    def fetchall(self) -> list[tuple]:
        return list(self._rows)

    def close(self) -> None:
        return None


class FakeConnection:
    def __init__(self, cursor: FakeCursor) -> None:
        self._cursor = cursor

    def __enter__(self) -> FakeConnection:
        return self

    def __exit__(self, *exc: object) -> bool:
        return False

    def cursor(self) -> FakeCursor:
        return self._cursor


def _factory(cursor: FakeCursor):
    def connect():
        return FakeConnection(cursor)

    return connect


def _config(**overrides: Any) -> SourceConfig:
    payload: dict[str, Any] = {
        "type": "mysql-usage",
        "service_name": "svc",
        "connection": {"hostPort": "localhost:3306", "username": "u"},
        "queryLogDuration": 0,
    }
    payload.update(overrides)
    return SourceConfig.model_validate(payload)


def test_mysql_template_is_official_general_log() -> None:
    assert "FROM {query_statement_source}" in MYSQL_SQL_TEMPLATE
    assert "argument `query_text`" in MYSQL_SQL_TEMPLATE
    assert "event_time `start_time`" in MYSQL_SQL_TEMPLATE
    assert "command_type = 'Query'" in MYSQL_SQL_TEMPLATE
    assert "events_statements_history_long" not in MYSQL_SQL_TEMPLATE
    assert MYSQL_QUERY_LOG_SPEC.statement_source_default == "mysql.general_log"
    assert MYSQL_QUERY_LOG_SPEC.swapped_native_context is False
    assert MYSQL_QUERY_LOG_SPEC.dialect is Dialect.MYSQL


def test_mysql_slow_log_template_is_official() -> None:
    assert "sql_text `query_text`" in MYSQL_SLOW_LOG_SQL_TEMPLATE
    assert "start_time `start_time`" in MYSQL_SLOW_LOG_SQL_TEMPLATE
    assert "command_type" not in MYSQL_SLOW_LOG_SQL_TEMPLATE
    assert MYSQL_SLOW_LOG_SPEC.statement_source_default == "mysql.slow_log"
    assert mysql_query_log_spec_for_connection({"useSlowLogs": True}) is MYSQL_SLOW_LOG_SPEC
    assert mysql_query_log_spec_for_connection({}) is MYSQL_QUERY_LOG_SPEC


def test_mysql_usage_reads_general_log_by_default() -> None:
    cursor = FakeCursor(
        [
            (
                "SELECT * FROM orders",
                None,
                "2026-11-16T00:00:00+00:00",
                None,
                None,
                None,
                None,
                None,
                None,
                None,
            ),
        ]
    )
    source = MysqlUsageSource(_config(), connect=_factory(cursor))
    records = list(source.produce())
    assert len(cursor.statements) == 1
    statement = cursor.statements[0]
    assert "mysql.general_log" in statement
    assert "argument" in statement
    assert "events_statements_history_long" not in statement
    assert len(records) == 1
    assert isinstance(records[0], TableQueryRecord)
    assert records[0].query == "SELECT * FROM orders"
    # Official general_log SQL leaves context columns NULL.
    assert records[0].database_name is None
    assert records[0].database_schema is None
    assert records[0].database_source is FieldSource.MISSING
    assert records[0].schema_source is FieldSource.MISSING


def test_mysql_usage_honors_use_slow_logs_and_custom_table() -> None:
    cursor = FakeCursor([])
    source = MysqlUsageSource(
        _config(connection={"hostPort": "localhost:3306", "username": "u", "useSlowLogs": True, "queryHistoryTable": "ops.query_log"}),
        connect=_factory(cursor),
    )
    list(source.produce())
    assert cursor.statements, "expected a history statement"
    statement = cursor.statements[0]
    assert "ops.query_log" in statement
    assert "sql_text" in statement
    assert "mysql.general_log" not in statement


def test_mysql_lineage_filters_follow_official_log_column() -> None:
    general = lineage_spec_for(MYSQL_QUERY_LOG_SPEC)
    assert "CONVERT(argument USING utf8mb4)" in general.filters
    slow = lineage_spec_for(MYSQL_SLOW_LOG_SPEC)
    assert "CONVERT(sql_text USING utf8mb4)" in slow.filters
    assert "CONVERT(argument USING utf8mb4)" not in slow.filters


def test_mysql_csv_rows_are_never_swapped(tmp_path: Path) -> None:
    csv_file = tmp_path / "log.csv"
    csv_file.write_text(
        "query_text,database_name,schema_name\n"
        "SELECT * FROM orders,warehouse,sales\n"
        "SELECT * FROM t,,\n",
        encoding="utf-8",
    )
    source = MysqlUsageSource(_config(queryLogFilePath=str(csv_file)))
    records = list(source.produce())
    assert len(records) == 2
    # CSV's two columns keep their own meaning: the file's database
    # value is never moved into the schema segment.
    assert records[0].database_name == "warehouse"
    assert records[0].database_schema == "sales"
    assert records[1].database_name is None
    assert records[1].database_schema is None
