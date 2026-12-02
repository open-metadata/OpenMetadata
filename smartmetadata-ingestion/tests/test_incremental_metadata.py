# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Incremental metadata extraction per official engine scope.

Pin (a3012259ca): incremental extraction exists only on BigQuery,
Redshift, Snowflake and UnityCatalog; every other engine ignores
``incremental.enabled=true`` and runs a full extraction
(``incremental_metadata_extraction.py``,
``redshift/incremental_table_processor.py``,
``unitycatalog/incremental_table_processor.py``,
``snowflake/utils.py``). BigQuery is out of scope here: the product
has no BigQuery source at all.
"""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any

import pytest

from smartmetadata_ingestion.config import (
    IncrementalConfig,
    SourceConfig,
    WorkflowConfig,
)
from smartmetadata_ingestion.errors import RestError

MS_PER_DAY = 24 * 60 * 60 * 1000


# --- IncrementalConfigCreator equivalent -----------------------------------


def _statuses(*states: tuple[str, int]) -> list[dict[str, Any]]:
    return [
        {"pipelineState": state, "startDate": start} for state, start in states
    ]


def test_resolve_disabled_without_schema() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    resolved = resolve_incremental(
        None, pipeline_fqn="svc.pipe", status_reader=lambda *a: []
    )
    assert resolved.enabled is False
    assert resolved.start_timestamp_ms is None


def test_resolve_disabled_when_flag_off() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    resolved = resolve_incremental(
        IncrementalConfig(enabled=False),
        pipeline_fqn="svc.pipe",
        status_reader=lambda *a: _statuses(("success", 1_700_000_000_000)),
    )
    assert resolved.enabled is False


def test_resolve_disabled_without_pipeline_name() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    calls: list[tuple] = []

    def reader(*args: Any) -> list[dict[str, Any]]:
        calls.append(args)
        return _statuses(("success", 1_700_000_000_000))

    resolved = resolve_incremental(
        IncrementalConfig(enabled=True), pipeline_fqn=None, status_reader=reader
    )
    assert resolved.enabled is False
    assert calls == []


def test_resolve_disabled_when_no_statuses() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    resolved = resolve_incremental(
        IncrementalConfig(enabled=True),
        pipeline_fqn="svc.pipe",
        status_reader=lambda *a: [],
    )
    assert resolved.enabled is False


def test_resolve_disabled_when_no_success() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    resolved = resolve_incremental(
        IncrementalConfig(enabled=True),
        pipeline_fqn="svc.pipe",
        status_reader=lambda *a: _statuses(
            ("failed", 1_700_000_000_000), ("running", 1_700_000_100_000)
        ),
    )
    assert resolved.enabled is False


def test_resolve_uses_last_success_minus_safety_margin() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    last_success = 1_700_000_000_000
    resolved = resolve_incremental(
        IncrementalConfig(enabled=True, lookback_days=7, safety_margin_days=1),
        pipeline_fqn="svc.pipe",
        status_reader=lambda *a: _statuses(
            ("success", last_success - 3 * MS_PER_DAY),
            ("failed", last_success - MS_PER_DAY),
            ("success", last_success),
        ),
    )
    assert resolved.enabled is True
    assert resolved.start_timestamp_ms == last_success - MS_PER_DAY
    assert resolved.start_datetime_utc == datetime.fromtimestamp(
        (last_success - MS_PER_DAY) / 1000, timezone.utc
    )


def test_resolve_window_uses_lookback_days() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    seen: dict[str, Any] = {}

    def reader(fqn: str, start_ms: int, end_ms: int) -> list[dict[str, Any]]:
        seen["fqn"] = fqn
        seen["window_ms"] = end_ms - start_ms
        return []

    resolve_incremental(
        IncrementalConfig(enabled=True, lookback_days=7, safety_margin_days=1),
        pipeline_fqn="svc.pipe",
        status_reader=reader,
    )
    assert seen["fqn"] == "svc.pipe"
    assert seen["window_ms"] == 7 * MS_PER_DAY


def test_resolve_falls_back_to_full_on_reader_error() -> None:
    from smartmetadata_ingestion.incremental import resolve_incremental

    def failing_reader(*args: Any) -> list[dict[str, Any]]:
        raise RuntimeError("server down")

    resolved = resolve_incremental(
        IncrementalConfig(enabled=True),
        pipeline_fqn="svc.pipe",
        status_reader=failing_reader,
    )
    assert resolved.enabled is False


# --- Redshift incremental table processor ----------------------------------


def _redshift_processor(statements: list[str], default_schema: str = "public"):
    from smartmetadata_ingestion.connectors.redshift_incremental import (
        RedshiftIncrementalTableProcessor,
    )

    return RedshiftIncrementalTableProcessor(
        query_changes=lambda database, start: list(statements),
        default_schema=default_schema,
    )


@pytest.mark.parametrize(
    "statement, expected",
    [
        ("CREATE TABLE public.orders (id INT)", ("public", "orders", False)),
        ("CREATE TABLE public.orders AS (SELECT * FROM t)", ("public", "orders", False)),
        ("creaTE TaBlE public.orders (id INT)", ("public", "orders", False)),
        ("CREATE TABLE IF NOT EXISTS public.orders (id INT)", ("public", "orders", False)),
        ("CREATE EXTERNAL TABLE public.orders (id INT)", ("public", "orders", False)),
        ("CREATE LOCAL TABLE public.orders (id INT)", ("public", "orders", False)),
        ("CREATE TEMPORARY TABLE public.orders (id INT)", ("public", "orders", False)),
        ("CREATE TEMP TABLE public.orders (id INT)", ("public", "orders", False)),
        ("ALTER TABLE public.orders ADD COLUMN x INT", ("public", "orders", False)),
        ("alTeR TaBlE public.orders OwNeR tO someone", ("public", "orders", False)),
        ("DROP TABLE public.orders", ("public", "orders", True)),
        ("DROP TABLE IF EXISTS public.orders", ("public", "orders", True)),
        ("DrOP TaBlE If EXIstS public.orders", ("public", "orders", True)),
        ("CREATE VIEW public.orders_v AS SELECT * FROM t", ("public", "orders_v", False)),
        ("CREATE OR REPLACE VIEW public.orders_v AS SELECT 1", ("public", "orders_v", False)),
        ("CREATE MATERIALIZED VIEW public.orders_v AS SELECT 1", ("public", "orders_v", False)),
        ("ALTER VIEW public.orders_v AS SELECT 1", ("public", "orders_v", False)),
        ("ALTER EXTERNAL VIEW public.orders_v AS SELECT 1", ("public", "orders_v", False)),
        ("DROP VIEW public.orders_v", ("public", "orders_v", True)),
        ("DROP MATERIALIZED VIEW public.orders_v", ("public", "orders_v", True)),
        ("COMMENT ON TABLE public.orders IS 'x'", ("public", "orders", False)),
        ("COMMENT ON VIEW public.orders_v IS NULL", ("public", "orders_v", False)),
        ("CREATE TABLE orders (id INT)", ("public", "orders", False)),
        ("CREATE TABLE analytics.public.orders (id INT)", ("public", "orders", False)),
    ],
)
def test_redshift_processor_matches_ddl_statements(
    statement: str, expected: tuple[str, str, bool]
) -> None:
    processor = _redshift_processor([statement])
    processor.set_table_map("analytics", datetime(2026, 12, 1, tzinfo=timezone.utc))
    schema, table, deleted = expected
    if deleted:
        assert processor.get_deleted(schema) == [(schema, table)]
        assert table not in processor.get_not_deleted(schema)
    else:
        assert processor.get_not_deleted(schema) == {table}
        assert processor.get_deleted(schema) == []


def test_redshift_processor_ignores_unmatched_statements() -> None:
    processor = _redshift_processor(
        [
            "SELECT * FROM public.orders",
            "INSERT INTO public.orders VALUES (1)",
            "GRANT SELECT ON public.orders TO someone",
            "CREATE INDEX idx ON public.orders (id)",
        ]
    )
    processor.set_table_map("analytics", datetime(2026, 12, 1, tzinfo=timezone.utc))
    assert processor.get_not_deleted("public") == set()
    assert processor.get_deleted("public") == []


def test_redshift_processor_first_match_wins_in_desc_order() -> None:
    # Statements arrive end_time DESC (latest first): the latest event
    # decides, and a later re-create after a drop un-deletes the table.
    recreated = _redshift_processor(
        [
            "CREATE TABLE public.orders (id INT)",
            "DROP TABLE public.orders",
        ]
    )
    recreated.set_table_map("analytics", datetime(2026, 12, 1, tzinfo=timezone.utc))
    assert recreated.get_not_deleted("public") == {"orders"}
    assert recreated.get_deleted("public") == []

    dropped = _redshift_processor(
        [
            "DROP TABLE public.orders",
            "CREATE TABLE public.orders (id INT)",
        ]
    )
    dropped.set_table_map("analytics", datetime(2026, 12, 1, tzinfo=timezone.utc))
    assert dropped.get_not_deleted("public") == set()
    assert dropped.get_deleted("public") == [("public", "orders")]


def test_redshift_processor_default_schema_fallback() -> None:
    processor = _redshift_processor(
        ["CREATE TABLE orders (id INT)"], default_schema="analytics"
    )
    processor.set_table_map("analytics", datetime(2026, 12, 1, tzinfo=timezone.utc))
    assert processor.get_not_deleted("analytics") == {"orders"}
    assert processor.get_not_deleted("public") == set()


def test_redshift_processor_query_binds_database_and_start() -> None:
    from smartmetadata_ingestion.connectors.redshift_incremental import (
        REDSHIFT_TABLE_CHANGES_QUERY,
        RedshiftIncrementalTableProcessor,
    )

    seen: dict[str, Any] = {}

    def query_changes(database: str, start: datetime) -> list[str]:
        seen["database"] = database
        seen["start"] = start
        return []

    processor = RedshiftIncrementalTableProcessor(
        query_changes=query_changes, default_schema="public"
    )
    start = datetime(2026, 12, 1, tzinfo=timezone.utc)
    processor.set_table_map("analytics", start)
    assert seen["database"] == "analytics"
    assert seen["start"] == start
    assert "SYS_QUERY_HISTORY" in REDSHIFT_TABLE_CHANGES_QUERY
    assert "end_time" in REDSHIFT_TABLE_CHANGES_QUERY


# --- UnityCatalog incremental table processor ------------------------------


def _uc_processor(changed=None, deleted=None, fail_changed=False, fail_deleted=False):
    from smartmetadata_ingestion.connectors.unitycatalog_incremental import (
        UnityCatalogIncrementalTableProcessor,
    )

    def query_changed(catalog: str, start_ms: int):
        if fail_changed:
            raise RuntimeError("system schema not enabled")
        return list(changed or [])

    def query_deleted(catalog: str, start_ms: int):
        if fail_deleted:
            raise RuntimeError("no audit access")
        return list(deleted or [])

    return UnityCatalogIncrementalTableProcessor(
        query_changed=query_changed, query_deleted=query_deleted
    )


def test_uc_processor_buckets_changed_and_deleted() -> None:
    processor = _uc_processor(
        changed=[("schema1", "tbl_a"), ("schema1", "tbl_b"), ("schema2", "tbl_c")],
        deleted=[("cat.schema1.dropped",), ("cat.schema2.gone",)],
    )
    processor.set_table_map("cat", 1000)
    assert processor.get_changed("schema1") == {"tbl_a", "tbl_b"}
    assert processor.get_changed("schema2") == {"tbl_c"}
    assert processor.get_changed("unknown") == set()
    assert processor.get_deleted("schema1") == {"dropped"}
    assert processor.get_deleted("schema2") == {"gone"}
    assert processor.get_deleted("unknown") == set()


def test_uc_processor_degrades_when_queries_fail() -> None:
    both_failed = _uc_processor(fail_changed=True, fail_deleted=True)
    both_failed.set_table_map("cat", 1000)
    assert both_failed.get_changed("schema1") == set()
    assert both_failed.get_deleted("schema1") == set()

    one_failed = _uc_processor(
        changed=[("schema1", "tbl_a")], fail_deleted=True
    )
    one_failed.set_table_map("cat", 1000)
    assert one_failed.get_changed("schema1") == {"tbl_a"}
    assert one_failed.get_deleted("schema1") == set()


def test_uc_processor_rejects_unsafe_catalog_name() -> None:
    calls: list[str] = []

    from smartmetadata_ingestion.connectors.unitycatalog_incremental import (
        UnityCatalogIncrementalTableProcessor,
    )

    def query_changed(catalog: str, start_ms: int):
        calls.append(catalog)
        return [("schema1", "tbl_a")]

    processor = UnityCatalogIncrementalTableProcessor(
        query_changed=query_changed, query_deleted=lambda c, s: []
    )
    processor.set_table_map("cat; DROP TABLE x", 1000)
    assert calls == []
    assert processor.get_changed("schema1") == set()


def test_uc_processor_ignores_malformed_delete_names() -> None:
    processor = _uc_processor(deleted=[("not-a-fqn",), ("cat.schema1.ok",)])
    processor.set_table_map("cat", 1000)
    assert processor.get_deleted("schema1") == {"ok"}


# --- Snowflake incremental listing -----------------------------------------


class _FakeCursor:
    def __init__(self, rows: list[tuple], calls: list) -> None:
        self._rows = rows
        self._calls = calls

    def execute(self, sql: str, params: tuple = ()) -> None:
        self._calls.append((sql, params))

    def fetchall(self) -> list[tuple]:
        return list(self._rows)

    def close(self) -> None:
        return None


class _FakeConnection:
    def __init__(self, rows: list[tuple], calls: list) -> None:
        self._rows = rows
        self._calls = calls

    def cursor(self) -> _FakeCursor:
        return _FakeCursor(self._rows, self._calls)

    def __enter__(self) -> _FakeConnection:
        return self

    def __exit__(self, *exc: object) -> None:
        return None


def test_snowflake_incremental_listing_queries_account_usage() -> None:
    from smartmetadata_ingestion.connectors.snowflake import CursorCatalogReader

    rows = [
        ("ORDERS", None, "BASE TABLE"),
        ("DROPPED", "2026-12-01 00:00:00", "BASE TABLE"),
    ]
    calls: list = []
    reader = CursorCatalogReader(
        lambda: _FakeConnection(rows, calls),
        account_usage="SNOWFLAKE.ACCOUNT_USAGE",
    )
    result = reader.list_incremental_tables(
        "ANALYTICS",
        "PUBLIC",
        start_timestamp_ms=1_700_000_000_000,
        include_transient=True,
        include_views=True,
    )
    # The listing query plus the separate COMMENT fetch (pin
    # get_table_comment): two queries, listing first.
    assert len(calls) == 2
    sql, params = calls[0]
    assert '"SNOWFLAKE"."ACCOUNT_USAGE"' in sql
    assert "NAME_LAST_DDL >= %s" in sql
    assert params == ("ANALYTICS", "PUBLIC", 1_700_000_000_000, 1_700_000_000_000)
    assert [row.name for row in result] == ["ORDERS", "DROPPED"]
    assert [row.deleted for row in result] == [False, True]


def test_snowflake_incremental_listing_excludes_views_when_configured() -> None:
    from smartmetadata_ingestion.connectors.snowflake import CursorCatalogReader

    calls: list = []
    reader = CursorCatalogReader(
        lambda: _FakeConnection([], calls),
        account_usage="SNOWFLAKE.ACCOUNT_USAGE",
    )
    reader.list_incremental_tables(
        "ANALYTICS",
        "PUBLIC",
        start_timestamp_ms=1,
        include_transient=False,
        include_views=False,
    )
    sql, _ = calls[0]
    assert "TABLE_TYPE != 'VIEW'" in sql
    assert "COALESCE(IS_TRANSIENT, 'NO') != 'YES'" in sql


def test_snowflake_incremental_listing_attaches_table_comments() -> None:
    from smartmetadata_ingestion.connectors.snowflake import CursorCatalogReader

    listing = [
        ("ORDERS", None, "BASE TABLE"),
        ("PLAIN", None, "BASE TABLE"),
    ]
    comments = [("ORDERS", "Orders fact table")]

    class _RoutingCursor:
        def __init__(self, calls: list) -> None:
            self._calls = calls
            self._sql = ""

        def execute(self, sql: str, params: tuple = ()) -> None:
            self._calls.append((sql, params))
            self._sql = sql

        def fetchall(self) -> list[tuple]:
            if "INFORMATION_SCHEMA.TABLES" in self._sql:
                return list(comments)
            return list(listing)

        def close(self) -> None:
            return None

    class _RoutingConnection:
        def __init__(self, calls: list) -> None:
            self._calls = calls

        def cursor(self) -> _RoutingCursor:
            return _RoutingCursor(self._calls)

        def __enter__(self) -> _RoutingConnection:
            return self

        def __exit__(self, *exc: object) -> None:
            return None

    calls: list = []
    reader = CursorCatalogReader(
        lambda: _RoutingConnection(calls),
        account_usage="SNOWFLAKE.ACCOUNT_USAGE",
    )
    result = reader.list_incremental_tables(
        "ANALYTICS",
        "PUBLIC",
        start_timestamp_ms=1_700_000_000_000,
        include_transient=True,
        include_views=True,
    )
    assert [(row.name, row.comment) for row in result] == [
        ("ORDERS", "Orders fact table"),
        ("PLAIN", None),
    ]
    assert len(calls) == 2
    comment_sql, comment_params = calls[1]
    assert "COMMENT" in comment_sql
    assert "INFORMATION_SCHEMA.TABLES" in comment_sql
    assert comment_params == ("PUBLIC",)


def test_snowflake_incremental_listing_keeps_tables_when_comment_fetch_fails() -> None:
    from smartmetadata_ingestion.connectors.snowflake import CursorCatalogReader

    listing = [("ORDERS", None, "BASE TABLE")]

    class _FailingCommentCursor:
        def __init__(self, calls: list) -> None:
            self._calls = calls
            self._sql = ""

        def execute(self, sql: str, params: tuple = ()) -> None:
            self._calls.append((sql, params))
            self._sql = sql

        def fetchall(self) -> list[tuple]:
            if "INFORMATION_SCHEMA.TABLES" in self._sql:
                raise RuntimeError("insufficient privileges")
            return list(listing)

        def close(self) -> None:
            return None

    class _FailingCommentConnection:
        def __init__(self, calls: list) -> None:
            self._calls = calls

        def cursor(self) -> _FailingCommentCursor:
            return _FailingCommentCursor(self._calls)

        def __enter__(self) -> _FailingCommentConnection:
            return self

        def __exit__(self, *exc: object) -> None:
            return None

    calls: list = []
    reader = CursorCatalogReader(
        lambda: _FailingCommentConnection(calls),
        account_usage="SNOWFLAKE.ACCOUNT_USAGE",
    )
    result = reader.list_incremental_tables(
        "ANALYTICS",
        "PUBLIC",
        start_timestamp_ms=1_700_000_000_000,
        include_transient=True,
        include_views=True,
    )
    # Pin's get_table_description likewise warns and continues: a
    # failed comment fetch drops descriptions, never the run.
    assert [(row.name, row.comment) for row in result] == [("ORDERS", None)]


# --- Source-level incremental filtering ------------------------------------


def _redshift_source_config(**extra: Any) -> SourceConfig:
    base: dict[str, Any] = {
        "type": "redshift",
        "service_name": "redshift-svc",
        "connection": {
            "hostPort": "localhost:5439",
            "username": "admin",
            "password": "secret",
            "database": "analytics",
        },
        "include_schemas": ["public"],
    }
    base.update(extra)
    return SourceConfig(**base)


def test_redshift_source_incremental_only_yields_changed_tables() -> None:
    from smartmetadata_ingestion.connectors.redshift import RedshiftSource
    from smartmetadata_ingestion.connectors.redshift_common import (
        ColumnRow,
        DatabaseRow,
        SchemaRow,
        SequenceCatalogReader,
        TableRow,
    )
    from smartmetadata_ingestion.incremental import ResolvedIncremental
    from smartmetadata_ingestion.records import TableRecord

    reader = SequenceCatalogReader(
        databases=[DatabaseRow("analytics")],
        schemas=[SchemaRow("analytics", "public")],
        tables=[
            TableRow("analytics", "public", "orders", "BASE TABLE"),
            TableRow("analytics", "public", "stale", "BASE TABLE"),
            TableRow("analytics", "public", "dropped", "BASE TABLE"),
        ],
        columns=[
            ColumnRow("analytics", "public", "orders", "id", "bigint", 1),
            ColumnRow("analytics", "public", "stale", "id", "bigint", 1),
        ],
        table_changes=[
            "CREATE TABLE public.orders (id INT)",
            "DROP TABLE public.dropped",
        ],
    )
    source = RedshiftSource(
        _redshift_source_config(),
        reader=reader,
        incremental=ResolvedIncremental(
            enabled=True, start_timestamp_ms=1_700_000_000_000
        ),
    )
    records = list(source.produce())
    tables = [r.name for r in records if isinstance(r, TableRecord)]
    assert tables == ["orders"]
    assert source.deleted_table_fqns() == [
        "redshift-svc.analytics.public.dropped"
    ]


def test_redshift_source_full_run_ignores_changes() -> None:
    from smartmetadata_ingestion.connectors.redshift import RedshiftSource
    from smartmetadata_ingestion.connectors.redshift_common import (
        ColumnRow,
        DatabaseRow,
        SchemaRow,
        SequenceCatalogReader,
        TableRow,
    )
    from smartmetadata_ingestion.incremental import ResolvedIncremental
    from smartmetadata_ingestion.records import TableRecord

    reader = SequenceCatalogReader(
        databases=[DatabaseRow("analytics")],
        schemas=[SchemaRow("analytics", "public")],
        tables=[
            TableRow("analytics", "public", "orders", "BASE TABLE"),
            TableRow("analytics", "public", "stale", "BASE TABLE"),
        ],
        columns=[ColumnRow("analytics", "public", "orders", "id", "bigint", 1)],
        table_changes=["CREATE TABLE public.orders (id INT)"],
    )
    source = RedshiftSource(
        _redshift_source_config(),
        reader=reader,
        incremental=ResolvedIncremental(enabled=False),
    )
    records = list(source.produce())
    tables = [r.name for r in records if isinstance(r, TableRecord)]
    assert tables == ["orders", "stale"]
    assert source.deleted_table_fqns() == []


def test_snowflake_source_incremental_only_yields_changed_tables() -> None:
    from smartmetadata_ingestion.connectors.snowflake import (
        ColumnRow,
        DatabaseRow,
        IncrementalTableRow,
        SchemaRow,
        SequenceCatalogReader,
        SnowflakeSource,
    )
    from smartmetadata_ingestion.incremental import ResolvedIncremental
    from smartmetadata_ingestion.records import TableRecord

    reader = SequenceCatalogReader(
        databases=[DatabaseRow("ANALYTICS")],
        schemas=[SchemaRow("ANALYTICS", "PUBLIC")],
        tables=[],
        columns=[
            ColumnRow("ANALYTICS", "PUBLIC", "ORDERS", "id", "NUMBER", 1),
        ],
        incremental_tables={
            ("ANALYTICS", "PUBLIC"): [
                IncrementalTableRow(
                    name="ORDERS", table_type="BASE TABLE", deleted=False
                ),
                IncrementalTableRow(
                    name="DROPPED", table_type="BASE TABLE", deleted=True
                ),
            ]
        },
    )
    config = SourceConfig(
        type="snowflake",
        service_name="snowflake-svc",
        connection={
            "account": "acct",
            "username": "admin",
            "password": "secret",
            "database": "ANALYTICS",
        },
        include_schemas=["PUBLIC"],
    )
    source = SnowflakeSource(
        config,
        reader=reader,
        incremental=ResolvedIncremental(
            enabled=True, start_timestamp_ms=1_700_000_000_000
        ),
    )
    records = list(source.produce())
    tables = [r.name for r in records if isinstance(r, TableRecord)]
    assert tables == ["ORDERS"]
    assert source.deleted_table_fqns() == [
        "snowflake-svc.ANALYTICS.PUBLIC.DROPPED"
    ]


def test_snowflake_source_incremental_carries_table_description() -> None:
    from smartmetadata_ingestion.connectors.snowflake import (
        ColumnRow,
        DatabaseRow,
        IncrementalTableRow,
        SchemaRow,
        SequenceCatalogReader,
        SnowflakeSource,
    )
    from smartmetadata_ingestion.incremental import ResolvedIncremental
    from smartmetadata_ingestion.records import TableRecord

    reader = SequenceCatalogReader(
        databases=[DatabaseRow("ANALYTICS")],
        schemas=[SchemaRow("ANALYTICS", "PUBLIC")],
        tables=[],
        columns=[
            ColumnRow("ANALYTICS", "PUBLIC", "ORDERS", "id", "NUMBER", 1),
        ],
        incremental_tables={
            ("ANALYTICS", "PUBLIC"): [
                IncrementalTableRow(
                    name="ORDERS",
                    table_type="BASE TABLE",
                    deleted=False,
                    comment="Orders fact table",
                ),
                IncrementalTableRow(
                    name="PLAIN", table_type="BASE TABLE", deleted=False
                ),
            ]
        },
    )
    config = SourceConfig(
        type="snowflake",
        service_name="snowflake-svc",
        connection={
            "account": "acct",
            "username": "admin",
            "password": "secret",
            "database": "ANALYTICS",
        },
        include_schemas=["PUBLIC"],
    )
    source = SnowflakeSource(
        config,
        reader=reader,
        incremental=ResolvedIncremental(
            enabled=True, start_timestamp_ms=1_700_000_000_000
        ),
    )
    records = list(source.produce())
    tables = {r.name: r for r in records if isinstance(r, TableRecord)}
    assert tables["ORDERS"].description == "Orders fact table"
    assert tables["PLAIN"].description is None


def test_snowflake_source_full_run_uses_regular_listing() -> None:
    from smartmetadata_ingestion.connectors.snowflake import (
        ColumnRow,
        DatabaseRow,
        SchemaRow,
        SequenceCatalogReader,
        SnowflakeSource,
        TableRow,
    )
    from smartmetadata_ingestion.incremental import ResolvedIncremental
    from smartmetadata_ingestion.records import TableRecord

    reader = SequenceCatalogReader(
        databases=[DatabaseRow("ANALYTICS")],
        schemas=[SchemaRow("ANALYTICS", "PUBLIC")],
        tables=[
            TableRow("ANALYTICS", "PUBLIC", "ORDERS", "BASE TABLE"),
            TableRow("ANALYTICS", "PUBLIC", "STALE", "BASE TABLE"),
        ],
        columns=[
            ColumnRow("ANALYTICS", "PUBLIC", "ORDERS", "id", "NUMBER", 1),
        ],
    )
    config = SourceConfig(
        type="snowflake",
        service_name="snowflake-svc",
        connection={
            "account": "acct",
            "username": "admin",
            "password": "secret",
            "database": "ANALYTICS",
        },
        include_schemas=["PUBLIC"],
    )
    source = SnowflakeSource(
        config,
        reader=reader,
        incremental=ResolvedIncremental(enabled=False),
    )
    records = list(source.produce())
    tables = [r.name for r in records if isinstance(r, TableRecord)]
    assert tables == ["ORDERS", "STALE"]
    assert source.deleted_table_fqns() == []


def test_unitycatalog_source_incremental_only_yields_changed_tables() -> None:
    from smartmetadata_ingestion.connectors.databricks_common import (
        ColumnRow,
        DatabaseRow,
        SchemaRow,
        SequenceCatalogReader,
        TableRow,
    )
    from smartmetadata_ingestion.connectors.unitycatalog import UnityCatalogSource
    from smartmetadata_ingestion.incremental import ResolvedIncremental
    from smartmetadata_ingestion.records import TableRecord

    reader = SequenceCatalogReader(
        databases=[DatabaseRow("cat")],
        schemas=[SchemaRow("cat", "schema1")],
        tables=[
            TableRow("cat", "schema1", "tbl_a", "MANAGED"),
            TableRow("cat", "schema1", "tbl_b", "MANAGED"),
            TableRow("cat", "schema1", "dropped", "MANAGED"),
        ],
        columns=[
            ColumnRow("cat", "schema1", "tbl_a", "id", "BIGINT", 1),
            ColumnRow("cat", "schema1", "tbl_b", "id", "BIGINT", 1),
        ],
        changed_tables={"cat": [("schema1", "tbl_a")]},
        deleted_tables={"cat": [("cat.schema1.dropped",)]},
    )
    config = SourceConfig(
        type="unitycatalog",
        service_name="uc-svc",
        connection={
            "hostPort": "https://workspace.cloud.databricks.com",
            "httpPath": "/sql/1.0/warehouses/abc",
            "token": "secret",
            "catalog": "cat",
        },
        include_schemas=["schema1"],
    )
    source = UnityCatalogSource(
        config,
        reader=reader,
        incremental=ResolvedIncremental(
            enabled=True, start_timestamp_ms=1_700_000_000_000
        ),
    )
    records = list(source.produce())
    tables = [r.name for r in records if isinstance(r, TableRecord)]
    assert tables == ["tbl_a"]
    assert source.deleted_table_fqns() == ["uc-svc.cat.schema1.dropped"]


# --- Workflow gating --------------------------------------------------------


def _workflow_config(
    source_type: str, *, incremental: dict[str, Any] | None = None
) -> WorkflowConfig:
    source: dict[str, Any] = {
        "type": source_type,
        "service_name": "svc",
        "connection": {"hostPort": "localhost:1", "database": "db"},
    }
    if incremental is not None:
        source["incremental"] = incremental
    return WorkflowConfig(
        workflow={
            "name": "svc-pipe",
            "type": "metadata",
            "ingestionPipelineFqn": "svc.pipe",
        },
        server={
            "hostPort": "http://catalog.test/api",
            "auth": {"type": "jwt", "jwtToken": "token"},
        },
        source=source,
        sink={"type": "metadata-rest"},
    )


class _StubClient:
    def __init__(self, statuses: list[dict[str, Any]] | None = None) -> None:
        self.statuses = statuses if statuses is not None else []
        self.status_calls: list[tuple] = []
        self.requests: list[tuple] = []
        self.deleted: list[str] = []

    def close(self) -> None:
        return None

    def get_pipeline_statuses_between(
        self, fqn: str, start_ms: int, end_ms: int
    ) -> list[dict[str, Any]]:
        self.status_calls.append((fqn, start_ms, end_ms))
        return list(self.statuses)

    def get_table_by_name(self, fqn: str, fields: str | None = None) -> dict[str, Any]:
        return {"id": "11111111-1111-4111-8111-111111111111", "fullyQualifiedName": fqn}

    def request(self, method: str, path: str, **kwargs: Any) -> Any:
        self.requests.append((method, path, kwargs.get("params")))
        return None

    def delete_stale(self, *args: Any, **kwargs: Any) -> dict[str, Any]:
        return {}


class _StubSource:
    def __init__(
        self, *, deleted: list[str] | None = None, records: list | None = None
    ) -> None:
        self._deleted = list(deleted or [])
        self._records = list(records or [])

    def prepare(self) -> None:
        return None

    def produce(self):
        yield from self._records

    def close(self) -> None:
        return None

    def deleted_table_fqns(self) -> list[str]:
        return list(self._deleted)


class _StubSink:
    def __init__(self) -> None:
        self.written: list = []

    def write(self, record) -> None:
        self.written.append(record)

    def flush(self) -> None:
        return None


def _service_record():
    from smartmetadata_ingestion.records import DatabaseServiceRecord

    return DatabaseServiceRecord(name="svc", service_type="Postgres")


def test_workflow_prepare_resolves_incremental_for_supported_engine() -> None:
    from smartmetadata_ingestion.workflow import MetadataWorkflow

    last_success = 1_700_000_000_000
    client = _StubClient(
        statuses=_statuses(("success", last_success), ("failed", last_success + 1))
    )
    config = _workflow_config(
        "redshift", incremental={"enabled": True, "lookbackDays": 7, "safetyMarginDays": 1}
    )
    workflow = MetadataWorkflow(
        config, client=client, source=_StubSource(), sink=_StubSink()
    )
    assert workflow._incremental.enabled is True
    assert workflow._incremental.start_timestamp_ms == last_success - MS_PER_DAY
    assert client.status_calls[0][0] == "svc.pipe"


def test_workflow_prepare_silent_full_run_for_unsupported_engine() -> None:
    from smartmetadata_ingestion.workflow import MetadataWorkflow

    client = _StubClient(statuses=_statuses(("success", 1_700_000_000_000)))
    config = _workflow_config(
        "mysql", incremental={"enabled": True, "lookbackDays": 7, "safetyMarginDays": 1}
    )
    # Must not raise: pin ignores the flag on unsupported engines.
    workflow = MetadataWorkflow(
        config, client=client, source=_StubSource(), sink=_StubSink()
    )
    assert workflow._incremental.enabled is False
    assert client.status_calls == []


def test_workflow_prepare_full_run_when_client_has_no_status_reader() -> None:
    from smartmetadata_ingestion.workflow import MetadataWorkflow

    class _BareClient:
        def close(self) -> None:
            return None

    config = _workflow_config("redshift", incremental={"enabled": True})
    workflow = MetadataWorkflow(
        config, client=_BareClient(), source=_StubSource(), sink=_StubSink()
    )
    assert workflow._incremental.enabled is False


def test_workflow_execute_deletes_detected_tables() -> None:
    from smartmetadata_ingestion.workflow import MetadataWorkflow

    client = _StubClient(statuses=_statuses(("success", 1_700_000_000_000)))
    config = _workflow_config(
        "redshift", incremental={"enabled": True, "safetyMarginDays": 1}
    )
    deleted = ["svc.db.public.dropped"]
    workflow = MetadataWorkflow(
        config,
        client=client,
        source=_StubSource(deleted=deleted, records=[_service_record()]),
        sink=_StubSink(),
    )
    workflow.execute()
    deletes = [r for r in client.requests if r[0] == "DELETE"]
    assert len(deletes) == 1
    assert deletes[0][1] == "/v1/tables/11111111-1111-4111-8111-111111111111"
    assert deletes[0][2] == {"recursive": "true", "hardDelete": "false"}


def test_workflow_reconcile_skips_table_kind_when_incremental() -> None:
    from smartmetadata_ingestion.records import SchemaRecord, TableRecord
    from smartmetadata_ingestion.workflow import MetadataWorkflow

    client = _StubClient(statuses=_statuses(("success", 1_700_000_000_000)))
    config = _workflow_config(
        "redshift", incremental={"enabled": True, "safetyMarginDays": 1}
    )
    config.workflow.reconcile_stale = True
    source = _StubSource(
        records=[
            _service_record(),
            SchemaRecord(name="public", database="svc.db"),
            TableRecord(
                name="orders",
                database_schema="svc.db.public",
                table_type="Regular",
                columns=[],
            ),
        ]
    )
    workflow = MetadataWorkflow(
        config, client=client, source=source, sink=_StubSink()
    )
    # delete_stale is recorded on the stub client; the table kind must
    # never reconcile from the partial incremental seen set.
    stale_calls: list = []

    def _delete_stale(entity_path: str, **kwargs: Any) -> dict[str, Any]:
        stale_calls.append((entity_path, kwargs.get("scope_entity_type")))
        return {}

    client.delete_stale = _delete_stale  # type: ignore[method-assign]
    workflow.execute()
    assert all(path != "/v1/tables" for path, _ in stale_calls)


# --- RestClient + sink delete helper ----------------------------------------


def test_get_pipeline_statuses_between() -> None:
    import httpx

    from smartmetadata_ingestion.client.rest import RestClient
    from smartmetadata_ingestion.config import AuthConfig, ServerConfig

    seen: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["method"] = request.method
        seen["raw_path"] = request.url.raw_path.decode("ascii")
        return httpx.Response(
            200,
            json={
                "data": [
                    {"pipelineState": "success", "startDate": 1_700_000_000_000}
                ]
            },
        )

    with RestClient(
        ServerConfig(
            host_port="http://catalog.test/api",
            auth=AuthConfig(type="jwt", jwt_token="token"),
        ),
        transport=httpx.MockTransport(handler),
    ) as client:
        result = client.get_pipeline_statuses_between(
            "svc.pipe", 1_699_000_000_000, 1_700_000_000_000
        )
    assert result == [{"pipelineState": "success", "startDate": 1_700_000_000_000}]
    assert seen["method"] == "GET"
    assert (
        seen["raw_path"]
        == "/api/v1/services/ingestionPipelines/svc.pipe/pipelineStatus"
        "?startTs=1699000000000&endTs=1700000000000"
    )


def test_delete_tables_by_name_deletes_and_skips_gone() -> None:
    from smartmetadata_ingestion.sinks.metadata_rest import delete_tables_by_name

    class _Client:
        def __init__(self) -> None:
            self.deleted: list[str] = []
            self.params: list[dict[str, Any] | None] = []

        def get_table_by_name(self, fqn: str, fields: str | None = None):
            if fqn.endswith(".gone"):
                raise RestError("not found", status_code=404)
            return {"id": f"id-{fqn}", "fullyQualifiedName": fqn}

        def request(self, method: str, path: str, **kwargs: Any):
            assert method == "DELETE"
            self.deleted.append(path)
            self.params.append(kwargs.get("params"))
            return None

    client = _Client()
    outcome = delete_tables_by_name(
        client, ["svc.db.public.orders", "svc.db.public.gone"]
    )
    assert outcome.deleted == 1
    assert outcome.already_gone == 1
    assert outcome.failures == []
    assert client.deleted == ["/v1/tables/id-svc.db.public.orders"]
    assert client.params == [{"recursive": "true", "hardDelete": "false"}]


def test_delete_tables_by_name_records_failures_without_raising() -> None:
    from smartmetadata_ingestion.sinks.metadata_rest import delete_tables_by_name

    class _FailingClient:
        def get_table_by_name(self, fqn: str, fields: str | None = None):
            return {"id": "id-1", "fullyQualifiedName": fqn}

        def request(self, method: str, path: str, **kwargs: Any):
            raise RestError("server error", status_code=500)

    outcome = delete_tables_by_name(_FailingClient(), ["svc.db.public.orders"])
    assert outcome.deleted == 0
    assert len(outcome.failures) == 1
