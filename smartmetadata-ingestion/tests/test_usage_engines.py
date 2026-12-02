# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Behavioral tests for the remaining engines' query-log specs.

Each engine's spec is exercised through the shared base with a fake
DB-API factory: the formatted statement must name the engine's public
history view and carry the window bounds, and rows must convert to
``TableQueryRecord`` under the §3.3 row contract. Expectations come
from each engine's documented system views, not from pin text.
"""

from __future__ import annotations

from typing import Any

import pytest

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.databricks_query_log import DATABRICKS_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.databricks_usage import DatabricksUsageSource
from smartmetadata_ingestion.connectors.mssql_query_log import MSSQL_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.mssql_usage import MssqlUsageSource
from smartmetadata_ingestion.connectors.mysql_query_log import MYSQL_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.mysql_usage import MysqlUsageSource
from smartmetadata_ingestion.connectors.postgres_query_log import POSTGRES_SQL_TEMPLATE
from smartmetadata_ingestion.connectors.redshift_query_log import REDSHIFT_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.redshift_usage import RedshiftUsageSource
from smartmetadata_ingestion.connectors.snowflake_query_log import SNOWFLAKE_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.snowflake_usage import SnowflakeUsageSource
from smartmetadata_ingestion.connectors.timescale_query_log import TIMESCALE_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.timescale_usage import TimescaleUsageSource
from smartmetadata_ingestion.connectors.unitycatalog_query_log import UNITYCATALOG_QUERY_LOG_SPEC
from smartmetadata_ingestion.connectors.unitycatalog_usage import UnityCatalogUsageSource
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.lineage.dialect import Dialect
from smartmetadata_ingestion.records import TableQueryRecord
from smartmetadata_ingestion.usage.query_log import (
    QueryLogSource,
    get_query_log_spec,
    load_query_log_specs,
    registered_query_log_engines,
)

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

ROW = (
    "SELECT * FROM shop.orders",
    "alice",
    "2026-11-13 09:00:00",
    "2026-11-13 09:00:01",
    1500.0,
    None,
    "SELECT",
    0,
    "shop",
    "public",
)


class FakeCursor:
    def __init__(self, rows: list[tuple], columns: list[str] | None = None) -> None:
        self._rows = rows
        self.statements: list[str] = []
        self.description = [(column, None) for column in (columns or COLUMNS)]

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


def _config(source_type: str, **overrides: Any) -> SourceConfig:
    payload: dict[str, Any] = {
        "type": source_type,
        "service_name": "svc",
        "connection": {"hostPort": "localhost:1234", "username": "u", "database": "db"},
        "queryLogDuration": 0,
    }
    payload.update(overrides)
    return SourceConfig.model_validate(payload)


def test_registry_loads_all_eight_engine_specs() -> None:
    load_query_log_specs()
    assert registered_query_log_engines() == (
        "databricks",
        "mssql",
        "mysql",
        "postgres",
        "redshift",
        "snowflake",
        "timescale",
        "unitycatalog",
    )
    assert get_query_log_spec("MySQL").dialect is Dialect.MYSQL
    assert get_query_log_spec("timescale").dialect is Dialect.POSTGRES
    assert get_query_log_spec("mssql").dialect is Dialect.TSQL
    assert get_query_log_spec("databricks").dialect is Dialect.DATABRICKS
    assert get_query_log_spec("unitycatalog").dialect is Dialect.DATABRICKS


def test_timescale_reuses_postgres_statement_shape() -> None:
    assert TIMESCALE_QUERY_LOG_SPEC.sql_template == POSTGRES_SQL_TEMPLATE
    assert TIMESCALE_QUERY_LOG_SPEC.uses_time_window is False
    assert TIMESCALE_QUERY_LOG_SPEC.max_duration_days == 6


def test_unitycatalog_reuses_databricks_statement_shape() -> None:
    assert UNITYCATALOG_QUERY_LOG_SPEC.sql_template == DATABRICKS_QUERY_LOG_SPEC.sql_template
    assert (
        UNITYCATALOG_QUERY_LOG_SPEC.statement_source_default
        == DATABRICKS_QUERY_LOG_SPEC.statement_source_default
        == "system.query.history"
    )


@pytest.mark.parametrize(
    ("source_cls", "source_type", "view_fragment"),
    [
        (MysqlUsageSource, "mysql-usage", "mysql.general_log"),
        (SnowflakeUsageSource, "snowflake-usage", "SNOWFLAKE.ACCOUNT_USAGE.QUERY_HISTORY"),
        (RedshiftUsageSource, "redshift-usage", "STL_QUERY"),
        (MssqlUsageSource, "mssql-usage", "sys.dm_exec_query_stats"),
        (DatabricksUsageSource, "databricks-usage", "system.query.history"),
        (UnityCatalogUsageSource, "unitycatalog-usage", "system.query.history"),
    ],
)
def test_windowed_engine_queries_its_history_view(
    source_cls, source_type: str, view_fragment: str
) -> None:
    cursor = FakeCursor([ROW])
    source = source_cls(_config(source_type), connect=_factory(cursor))
    records = list(source.produce())
    assert len(records) == 1
    record = records[0]
    assert isinstance(record, TableQueryRecord)
    assert record.query == "SELECT * FROM shop.orders"
    assert record.user_name == "alice"
    assert record.duration == 1500.0
    assert record.database_name == "shop"
    assert record.database_schema == "public"
    assert len(cursor.statements) == 1
    statement = cursor.statements[0]
    assert view_fragment in statement
    # The day batch bounds are formatted into the statement.
    assert "00:00:00" in statement


def test_mysql_statement_uses_official_general_log() -> None:
    assert "argument `query_text`" in MYSQL_QUERY_LOG_SPEC.sql_template
    assert "event_time `start_time`" in MYSQL_QUERY_LOG_SPEC.sql_template
    assert "command_type = 'Query'" in MYSQL_QUERY_LOG_SPEC.sql_template
    assert MYSQL_QUERY_LOG_SPEC.statement_source_default == "mysql.general_log"
    assert "TIMER_START" not in MYSQL_QUERY_LOG_SPEC.sql_template


def test_snowflake_lifecycle_types_match_exactly() -> None:
    cursor = FakeCursor(
        [
            (
                "INSERT INTO t VALUES (1)",
                "alice",
                None,
                None,
                None,
                None,
                "INSERT",
                0,
                None,
                None,
            ),
            (
                "ALTER TABLE t ADD COLUMN x INT",
                "alice",
                None,
                None,
                None,
                None,
                "ALTER_TABLE",
                0,
                None,
                None,
            ),
            (
                "CREATE TABLE t (a INT)",
                "alice",
                None,
                None,
                None,
                None,
                "CREATE_TABLE",
                0,
                None,
                None,
            ),
            (
                "TRUNCATE TABLE t",
                "alice",
                None,
                None,
                None,
                None,
                "TRUNCATE_TABLE",
                0,
                None,
                None,
            ),
            (
                "TRUNCATE TABLE t",
                "alice",
                None,
                None,
                None,
                None,
                "TRUNCATE",
                0,
                None,
                None,
            ),
            ("SELECT * FROM t", "alice", None, None, None, None, "SELECT", 0, None, None),
        ]
    )
    source = SnowflakeUsageSource(_config("snowflake-usage"), connect=_factory(cursor))
    records = list(source.produce())
    assert [record.exclude_usage for record in records] == [
        True,
        False,
        False,
        True,
        False,
        False,
    ]
    assert SNOWFLAKE_QUERY_LOG_SPEC.lifecycle_query_types == frozenset(
        {"DROP", "DELETE", "TRUNCATE_TABLE", "UPDATE", "ALTER", "INSERT", "MERGE"}
    )


def test_snowflake_statement_excludes_non_usage_query_types() -> None:
    cursor = FakeCursor([ROW])
    source = SnowflakeUsageSource(_config("snowflake-usage"), connect=_factory(cursor))
    list(source.produce())
    statement = cursor.statements[0]
    assert "QUERY_TYPE NOT IN (" in statement
    for excluded in ("CREATE_TABLE", "CREATE_TABLE_AS_SELECT", "COPY", "SHOW", "USE"):
        assert f"'{excluded}'" in statement
    assert "FROM SNOWFLAKE.ACCOUNT_USAGE.QUERY_HISTORY" in statement


def test_snowflake_cost_uses_squared_credit_cost() -> None:
    cursor = FakeCursor([ROW])
    source = SnowflakeUsageSource(_config("snowflake-usage"), connect=_factory(cursor))
    list(source.produce())
    # Default creditCost 3.3, squared: 3.3 * 3.3 = 10.89.
    assert "CREDITS_USED_CLOUD_SERVICES * 10.89" in cursor.statements[0]

    cursor = FakeCursor([ROW])
    source = SnowflakeUsageSource(
        _config(
            "snowflake-usage",
            connection={"hostPort": "localhost:1234", "creditCost": 2.0},
        ),
        connect=_factory(cursor),
    )
    list(source.produce())
    assert "CREDITS_USED_CLOUD_SERVICES * 4" in cursor.statements[0]


def test_snowflake_account_usage_schema_is_configurable_and_validated() -> None:
    cursor = FakeCursor([ROW])
    source = SnowflakeUsageSource(
        _config(
            "snowflake-usage",
            connection={"hostPort": "localhost:1234", "accountUsageSchema": "MYDB.ACCOUNT_USAGE"},
        ),
        connect=_factory(cursor),
    )
    list(source.produce())
    assert "FROM MYDB.ACCOUNT_USAGE.QUERY_HISTORY" in cursor.statements[0]

    bad = SnowflakeUsageSource(
        _config(
            "snowflake-usage",
            connection={"hostPort": "localhost:1234", "accountUsageSchema": "x; DROP TABLE t"},
        ),
        connect=_factory(cursor),
    )
    with pytest.raises(WorkflowError, match="unsafe account usage schema"):
        list(bad.produce())


def test_snowflake_cost_comes_from_credits_used() -> None:
    cursor = FakeCursor(
        [("SELECT 1", "alice", None, None, 10.0, 0.25, "SELECT", 0, None, None)]
    )
    source = SnowflakeUsageSource(_config("snowflake-usage"), connect=_factory(cursor))
    assert list(source.produce())[0].cost == 0.25


def test_redshift_statement_reassembles_chunked_text() -> None:
    assert "LISTAGG" in REDSHIFT_QUERY_LOG_SPEC.sql_template
    assert "STL_QUERYTEXT" in REDSHIFT_QUERY_LOG_SPEC.sql_template
    assert REDSHIFT_QUERY_LOG_SPEC.max_duration_days == 5


def test_mssql_statement_uses_top_and_averages_elapsed_time() -> None:
    assert "TOP ({result_limit})" in MSSQL_QUERY_LOG_SPEC.sql_template
    assert "total_elapsed_time" in MSSQL_QUERY_LOG_SPEC.sql_template
    assert "sys.dm_exec_sql_text" in MSSQL_QUERY_LOG_SPEC.sql_template


def test_databricks_statement_source_is_configurable_and_validated() -> None:
    cursor = FakeCursor([ROW])
    source = DatabricksUsageSource(
        _config(
            "databricks-usage",
            connection={
                "hostPort": "localhost:1234",
                "queryHistoryTable": "custom.history",
            },
        ),
        connect=_factory(cursor),
    )
    list(source.produce())
    assert "FROM custom.history" in cursor.statements[0]

    bad = DatabricksUsageSource(
        _config(
            "databricks-usage",
            connection={
                "hostPort": "localhost:1234",
                "queryHistoryTable": "history; DROP TABLE t",
            },
        ),
        connect=_factory(cursor),
    )
    with pytest.raises(WorkflowError, match="unsafe query statement source"):
        list(bad.produce())


def test_databricks_ddl_does_not_mark_exclude_usage() -> None:
    # No lifecycle override: the base check applies, so DDL rows
    # read as ordinary usage.
    cursor = FakeCursor(
        [("CREATE TABLE t (a INT)", "alice", None, None, None, None, "DDL", 0, None, None)]
    )
    source = DatabricksUsageSource(_config("databricks-usage"), connect=_factory(cursor))
    assert list(source.produce())[0].exclude_usage is False
    assert DATABRICKS_QUERY_LOG_SPEC.lifecycle_query_types == frozenset()


def test_unitycatalog_ddl_does_not_mark_exclude_usage() -> None:
    cursor = FakeCursor(
        [("CREATE TABLE t (a INT)", "alice", None, None, None, None, "DDL", 0, None, None)]
    )
    source = UnityCatalogUsageSource(
        _config("unitycatalog-usage"), connect=_factory(cursor)
    )
    assert list(source.produce())[0].exclude_usage is False
    assert UNITYCATALOG_QUERY_LOG_SPEC.lifecycle_query_types == frozenset()


def test_redshift_lifecycle_patterns_read_query_text() -> None:
    # No statement type is reported, so CREATE/INSERT anywhere in
    # the text marks lifecycle — including inside a string literal,
    # which is the preserved reference behavior.
    cursor = FakeCursor(
        [
            ("CREATE TABLE t (a INT)", "alice", None, None, None, None, None, 0, "db", None),
            ("INSERT INTO t VALUES (1)", "alice", None, None, None, None, None, 0, "db", None),
            ("SELECT * FROM t", "alice", None, None, None, None, None, 0, "db", None),
            ("SELECT 'CREATE TABLE'", "alice", None, None, None, None, None, 0, "db", None),
        ]
    )
    source = RedshiftUsageSource(_config("redshift-usage"), connect=_factory(cursor))
    records = list(source.produce())
    assert [record.exclude_usage for record in records] == [True, True, False, True]


def test_timescale_source_reads_without_a_time_window() -> None:
    cursor = FakeCursor(
        [("SELECT 1", "alice", None, None, 5.0, None, None, 0, "db", None)],
    )
    source = TimescaleUsageSource(_config("timescale-usage"), connect=_factory(cursor))
    records = list(source.produce())
    assert len(records) == 1
    assert len(cursor.statements) == 1
    assert "pg_stat_statements" in cursor.statements[0]

def test_mysql_usage_decodes_general_log_blob_and_unescapes_newlines() -> None:
    # Official MysqlUsageSource.format_query decodes bytes then replaces
    # \\n (mysql.general_log.argument is MEDIUMBLOB).
    blob = b"SELECT *\\nFROM shop.orders"
    cursor = FakeCursor([(blob, *ROW[1:])])
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(cursor))
    records = list(source.produce())
    assert len(records) == 1
    assert records[0].query == "SELECT *\nFROM shop.orders"
    assert records[0].query.startswith("SELECT")


def test_mysql_usage_format_query_matches_official_bytes_and_str() -> None:
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(FakeCursor([])))
    assert source.format_query(b"SELECT *\\nFROM t") == "SELECT *\nFROM t"
    assert source.format_query(bytearray(b"SELECT *\\nFROM t")) == "SELECT *\nFROM t"
    # Official decode(errors="ignore") drops undecodable bytes.
    assert source.format_query(b"SELECT \xff\\nFROM t") == "SELECT \nFROM t"
    # Official base UsageSource.format_query: str path replaces \\n.
    assert source.format_query("SELECT *\\nFROM t") == "SELECT *\nFROM t"


def test_shared_query_log_source_does_not_invent_usage_bytes_decode() -> None:
    # Official MysqlUsageSource.format_query is not a shared helper
    # official Lineage calls. The QueryLogSource default must not
    # port errors="ignore" or Usage's bytes+unescape path.
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(FakeCursor([])))
    raw = b"SELECT *\\nFROM t"
    # Official TableQuery / Pydantic: UTF-8 decode only, keep \\n.
    assert QueryLogSource.format_query(source, raw) == "SELECT *\\nFROM t"
    # Official Usage still unescapes after decode.
    assert source.format_query(raw) == "SELECT *\nFROM t"
    assert QueryLogSource.format_query(source, raw) != source.format_query(raw)
    # Invalid UTF-8: official TableQuery raises; official Usage ignores.
    invalid = b"SELECT \xff FROM t"
    with pytest.raises(UnicodeDecodeError):
        QueryLogSource.format_query(source, invalid)
    assert source.format_query(invalid) == "SELECT  FROM t"


def test_shared_query_log_source_decodes_utf8_query_blob_like_official_tablequery() -> None:
    # Official Lineage passes mysql.general_log.argument (MEDIUMBLOB)
    # into TableQuery.query: str. Pydantic v2 UTF-8-decodes the bytes.
    # Product Lineage uses QueryLogSource.format_query, so the default
    # must yield the SQL text, not str(bytes) like b"INSERT ...".
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(FakeCursor([])))
    sql = (
        "INSERT /* t547-lineage-seed */ INTO nova_commerce.rpt_station_daily_yield "
        "SELECT wo.station_id, f.forge_name FROM nova_commerce.fact_work_order wo"
    )
    blob = sql.encode("utf-8")
    assert QueryLogSource.format_query(source, blob) == sql
    assert QueryLogSource.format_query(source, bytearray(blob)) == sql
    formatted = QueryLogSource.format_query(source, blob)
    assert not formatted.startswith("b'")
    assert not formatted.startswith('b"')
    # str path still unescapes like official UsageSource / previous default.
    assert QueryLogSource.format_query(source, "SELECT *\\nFROM t") == "SELECT *\nFROM t"


def test_shared_query_log_source_rejects_memoryview_like_official_tablequery() -> None:
    # Official Lineage has no format_query: the raw driver value goes
    # into TableQuery.query: str, and Pydantic v2 rejects memoryview
    # (string_type). The shared default must raise instead of letting
    # str() turn it into "<memory at 0x...>".
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(FakeCursor([])))
    with pytest.raises(TypeError, match="memoryview"):
        QueryLogSource.format_query(source, memoryview(b"SELECT 1"))


def test_mysql_usage_format_query_rejects_memoryview() -> None:
    # PDR pending-2: the MySQL Usage override had the same str() fallback
    # as the shared default before PDR-4 — a memoryview row would become
    # "<memory at 0x...>" instead of being skipped. The override must
    # reject it the same way; the per-row handler skips the row.
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(FakeCursor([])))
    with pytest.raises(TypeError, match="memoryview"):
        source.format_query(memoryview(b"SELECT 1"))


def test_query_log_source_produce_decodes_utf8_blob_and_skips_invalid() -> None:
    # Lineage constructs a bare QueryLogSource (no Usage override).
    sql = (
        "INSERT /* t547-lineage-seed */ INTO nova_commerce.rpt_station_daily_yield "
        "SELECT * FROM nova_commerce.fact_work_order"
    )
    good = (sql.encode("utf-8"), *ROW[1:])
    bad = (b"SELECT \xff FROM t", *ROW[1:])
    cursor = FakeCursor([good, bad])
    source = QueryLogSource(
        _config("mysql-lineage"),
        MYSQL_QUERY_LOG_SPEC,
        lambda *args, **kwargs: None,
        lambda *args, **kwargs: [],
        connect=_factory(cursor),
    )
    records = list(source.produce())
    assert len(records) == 1
    assert records[0].query == sql
    assert records[0].query.startswith("INSERT")


def test_query_log_source_produce_skips_memoryview_row() -> None:
    # A memoryview query_text row is rejected by format_query and
    # skipped by the per-row handler, like an invalid-UTF-8 row:
    # the good row still produces a record.
    sql = "SELECT * FROM nova_commerce.fact_work_order"
    good = (sql.encode("utf-8"), *ROW[1:])
    bad = (memoryview(b"SELECT 1"), *ROW[1:])
    cursor = FakeCursor([good, bad])
    source = QueryLogSource(
        _config("mysql-lineage"),
        MYSQL_QUERY_LOG_SPEC,
        lambda *args, **kwargs: None,
        lambda *args, **kwargs: [],
        connect=_factory(cursor),
    )
    records = list(source.produce())
    assert len(records) == 1
    assert records[0].query == sql


def test_mysql_usage_produce_skips_memoryview_row() -> None:
    # PDR pending-2: same skip behavior through the MySQL Usage
    # override — the memoryview row is rejected by its format_query
    # and skipped by the per-row handler; the good row still produces
    # a record.
    sql = "SELECT * FROM nova_commerce.fact_work_order"
    good = (sql.encode("utf-8"), *ROW[1:])
    bad = (memoryview(b"SELECT 1"), *ROW[1:])
    cursor = FakeCursor([good, bad])
    source = MysqlUsageSource(_config("mysql-usage"), connect=_factory(cursor))
    records = list(source.produce())
    assert len(records) == 1
    assert records[0].query == sql
