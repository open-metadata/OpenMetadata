# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.snowflake_lineage import SnowflakeLineageSource
from smartmetadata_ingestion.connectors.snowflake_semantic import build_metric_name
from smartmetadata_ingestion.lineage.snowflake_semantic_lineage import (
    SnowflakeSemanticViewLineage,
    bounded_resolver,
)
from smartmetadata_ingestion.records import LineageRecord

SERVICE = "warehouse"
VIEW_FQN = "warehouse.ANALYTICS.PUBLIC.SALES"
ORDERS_FQN = "warehouse.ANALYTICS.PUBLIC.ORDERS"
CUSTOMERS_FQN = "warehouse.ANALYTICS.PUBLIC.CUSTOMERS"
METRIC_NAME = build_metric_name(
    SERVICE, "ANALYTICS", "PUBLIC", "SALES", "orders", "revenue"
)


def _table(fqn: str, columns: list[str]) -> dict:
    return {
        "fullyQualifiedName": fqn,
        "columns": [{"name": name} for name in columns],
    }


TABLES = {
    VIEW_FQN: _table(VIEW_FQN, ["status", "region", "total"]),
    ORDERS_FQN: _table(ORDERS_FQN, ["O_STATUS", "O_TOTALPRICE"]),
    CUSTOMERS_FQN: _table(CUSTOMERS_FQN, ["C_REGION"]),
}
METRICS = {METRIC_NAME: {"fullyQualifiedName": METRIC_NAME, "name": METRIC_NAME}}


class _FakeCursor:
    def __init__(self, rows_by_marker: dict[str, list[tuple]]):
        self._rows_by_marker = rows_by_marker
        self.sql = ""
        self.closed = False

    def execute(self, sql, params=()):
        self.sql = sql

    def fetchall(self):
        for marker, rows in self._rows_by_marker.items():
            if marker in self.sql:
                return rows
        return []

    def close(self):
        self.closed = True


class _FakeConnection:
    def __init__(self, cursor: _FakeCursor):
        self._cursor = cursor
        self.closed = False

    def cursor(self):
        return self._cursor

    def close(self):
        self.closed = True


def _rows() -> dict[str, list[tuple]]:
    return {
        "INFORMATION_SCHEMA.DATABASES": [("ANALYTICS",)],
        "semantic_tables": [
            ("PUBLIC", "SALES", "orders", "ANALYTICS", "PUBLIC", "ORDERS"),
            ("PUBLIC", "SALES", "customers", "ANALYTICS", "PUBLIC", "CUSTOMERS"),
        ],
        "semantic_dimensions": [
            ("PUBLIC", "SALES", "orders", "status", "orders.o_status"),
            ("PUBLIC", "SALES", "customers", "region", "customers.c_region"),
        ],
        "semantic_facts": [
            ("PUBLIC", "SALES", "orders", "total", "SUM(orders.o_totalprice)"),
        ],
        "semantic_metrics": [
            ("PUBLIC", "SALES", "orders", "revenue", "SUM(orders.total)"),
        ],
    }


def _extractor(
    *,
    rows: dict[str, list[tuple]] | None = None,
    tables: dict | None = None,
    metrics: dict | None = None,
    configured_database: str | None = "ANALYTICS",
) -> SnowflakeSemanticViewLineage:
    cursor = _FakeCursor(rows if rows is not None else _rows())
    connection = _FakeConnection(cursor)
    return SnowflakeSemanticViewLineage(
        service_name=SERVICE,
        connect=lambda: connection,
        configured_database=configured_database,
        resolve_table_by_fqn=lambda fqn: (tables if tables is not None else TABLES).get(fqn),
        resolve_metric_by_name=lambda name: (metrics if metrics is not None else METRICS).get(name),
    )


def _edges(records: list[LineageRecord]) -> dict[tuple[str, str], LineageRecord]:
    return {(record.from_entity.fqn, record.to_entity.fqn): record for record in records}


def test_semantic_view_lineage_edges_with_column_lineage() -> None:
    records = list(_extractor().iter_lineage())
    edges = _edges(records)
    assert (ORDERS_FQN, VIEW_FQN) in edges
    assert (CUSTOMERS_FQN, VIEW_FQN) in edges
    assert (VIEW_FQN, METRIC_NAME) in edges
    orders_edge = edges[(ORDERS_FQN, VIEW_FQN)]
    assert orders_edge.source == "ViewLineage"
    pairs = {
        (column.from_columns[0], column.to_column)
        for column in orders_edge.columns_lineage
    }
    # Case-insensitive: expressions name o_status/o_totalprice, the
    # catalog holds O_STATUS/O_TOTALPRICE.
    assert pairs == {
        (f"{ORDERS_FQN}.O_STATUS", f"{VIEW_FQN}.status"),
        (f"{ORDERS_FQN}.O_TOTALPRICE", f"{VIEW_FQN}.total"),
    }
    customers_edge = edges[(CUSTOMERS_FQN, VIEW_FQN)]
    assert {
        (column.from_columns[0], column.to_column)
        for column in customers_edge.columns_lineage
    } == {(f"{CUSTOMERS_FQN}.C_REGION", f"{VIEW_FQN}.region")}
    metric_edge = edges[(VIEW_FQN, METRIC_NAME)]
    assert metric_edge.to_entity.type == "metric"
    assert metric_edge.columns_lineage == []


def test_unresolvable_metric_has_no_edge() -> None:
    records = list(_extractor(metrics={}).iter_lineage())
    edges = _edges(records)
    assert (VIEW_FQN, METRIC_NAME) not in edges
    assert (ORDERS_FQN, VIEW_FQN) in edges


def test_unresolvable_base_table_has_no_edge() -> None:
    tables = {key: value for key, value in TABLES.items() if key != ORDERS_FQN}
    records = list(_extractor(tables=tables).iter_lineage())
    edges = _edges(records)
    assert (ORDERS_FQN, VIEW_FQN) not in edges
    assert (CUSTOMERS_FQN, VIEW_FQN) in edges


def test_unresolvable_column_pairs_are_dropped() -> None:
    tables = dict(TABLES)
    tables[ORDERS_FQN] = _table(ORDERS_FQN, ["O_STATUS"])
    records = list(_extractor(tables=tables).iter_lineage())
    edges = _edges(records)
    pairs = {
        (column.from_columns[0], column.to_column)
        for column in edges[(ORDERS_FQN, VIEW_FQN)].columns_lineage
    }
    assert pairs == {(f"{ORDERS_FQN}.O_STATUS", f"{VIEW_FQN}.status")}


def test_per_database_failure_does_not_abort_other_databases() -> None:
    class _FailingCursor(_FakeCursor):
        def fetchall(self):
            if "semantic_tables" in self.sql and '"OTHER"' in self.sql:
                raise RuntimeError("boom")
            return super().fetchall()

    rows = _rows()
    rows["INFORMATION_SCHEMA.DATABASES"] = [("ANALYTICS",), ("OTHER",)]
    cursor = _FailingCursor(rows)
    connection = _FakeConnection(cursor)
    extractor = SnowflakeSemanticViewLineage(
        service_name=SERVICE,
        connect=lambda: connection,
        configured_database=None,
        resolve_table_by_fqn=lambda fqn: TABLES.get(fqn),
        resolve_metric_by_name=lambda name: METRICS.get(name),
    )
    records = list(extractor.iter_lineage())
    assert (ORDERS_FQN, VIEW_FQN) in _edges(records)


def test_bounded_resolver_caches_lookups() -> None:
    calls = []

    def lookup(name: str):
        calls.append(name)
        return TABLES.get(name)

    resolve = bounded_resolver(lookup)
    assert resolve(VIEW_FQN) is TABLES[VIEW_FQN]
    assert resolve(VIEW_FQN) is TABLES[VIEW_FQN]
    assert resolve("missing") is None
    assert resolve("missing") is None
    assert calls == [VIEW_FQN, "missing"]


def _lineage_source(
    *, process_view_lineage: bool, include_semantic_views: bool
) -> SnowflakeLineageSource:
    connection: dict = {
        "account": "xy12345",
        "username": "u",
        "warehouse": "COMPUTE_WH",
        "database": "ANALYTICS",
    }
    if include_semantic_views:
        connection["includeSemanticViews"] = True
    return SnowflakeLineageSource(
        SourceConfig(
            type="snowflake-lineage",
            service_name=SERVICE,
            connection=connection,
            process_view_lineage=process_view_lineage,
        ),
    )


def test_extra_channel_disabled_without_view_lineage() -> None:
    source = _lineage_source(process_view_lineage=False, include_semantic_views=True)
    assert list(source._produce_extra_channels(None, None, None)) == []


def test_extra_channel_disabled_without_semantic_flag() -> None:
    source = _lineage_source(process_view_lineage=True, include_semantic_views=False)
    assert list(source._produce_extra_channels(None, None, None)) == []
