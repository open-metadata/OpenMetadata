# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

import pytest

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.snowflake import (
    ColumnRow,
    CursorCatalogReader,
    DatabaseRow,
    SchemaRow,
    SequenceCatalogReader,
    SnowflakeSource,
    TableRow,
)
from smartmetadata_ingestion.connectors.snowflake_semantic import (
    SemanticObjectRow,
    aggregation_name,
    build_metric_name,
    build_metric_record,
    describe,
    dimension_type,
    extract_column_refs,
    infer_metric_type,
    lookup_base_table,
    match_semantic_name,
    merge_semantic_view_column,
    resolve_base_columns,
    service_prefix,
    unquote_name_part,
)
from smartmetadata_ingestion.records import MetricRecord, TableRecord

# ---------------------------------------------------------------------------
# Metric naming
# ---------------------------------------------------------------------------


def test_metric_name_is_stable_and_identity_scoped() -> None:
    first = build_metric_name("warehouse", "ANALYTICS", "PUBLIC", "SALES", "orders", "revenue")
    second = build_metric_name("warehouse", "ANALYTICS", "PUBLIC", "SALES", "orders", "revenue")
    assert first == second
    assert first.startswith("warehouse-")
    assert (
        build_metric_name("warehouse", "ANALYTICS", "PUBLIC", "SALES", "returns", "revenue")
        != first
    )
    assert build_metric_name("warehouse", "ANALYTICS", "PUBLIC", "SALES", "orders", "cost") != first


def test_metric_name_unquotes_each_part() -> None:
    quoted = build_metric_name(
        "warehouse", "ANALYTICS", "PUBLIC", "SALES", '"orders"', "revenue"
    )
    plain = build_metric_name(
        "warehouse", "ANALYTICS", "PUBLIC", "SALES", "orders", "revenue"
    )
    assert quoted == plain


def test_service_prefix_is_fqn_safe_and_capped() -> None:
    assert service_prefix("My Service!") == "My-Service"
    assert service_prefix("") == "snowflake"
    assert len(service_prefix("x" * 200)) == 64
    assert service_prefix("a" * 70 + ".b") == "a" * 64


def test_unquote_name_part_decodes_doubled_quotes() -> None:
    assert unquote_name_part('"a""b"') == 'a"b'
    assert unquote_name_part("plain") == "plain"
    assert unquote_name_part("") == ""


# ---------------------------------------------------------------------------
# Metric type inference and descriptions
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("expression", "metric_type", "aggregation"),
    [
        ("SUM(orders.amount)", "SUM", "SUM"),
        ("COUNT(*)", "COUNT", "COUNT"),
        ("COUNT_IF(x > 0)", "COUNT", "COUNT_IF"),
        ("AVG(orders.amount)", "AVERAGE", "AVG"),
        ("MEAN(orders.amount)", "AVERAGE", "MEAN"),
        ("MIN(orders.amount)", "MIN", "MIN"),
        ("MAX(orders.amount)", "MAX", "MAX"),
        ("MEDIAN(orders.amount)", "MEDIAN", "MEDIAN"),
        ("STDDEV_POP(orders.amount)", "STANDARD_DEVIATION", "STDDEV_POP"),
        ("VAR_SAMP(orders.amount)", "VARIANCE", "VAR_SAMP"),
        ("MEASURE(a) / MEASURE(b)", "OTHER", None),
        (None, "OTHER", None),
        ("", "OTHER", None),
    ],
)
def test_infer_metric_type_and_aggregation(expression, metric_type, aggregation) -> None:
    assert infer_metric_type(expression) == metric_type
    assert aggregation_name(expression) == aggregation


@pytest.mark.parametrize(
    ("data_type", "expected"),
    [
        ("DATE", "TIME"),
        ("TIMESTAMP_NTZ", "TIME"),
        ("timestamp_ltz", "TIME"),
        ("VARCHAR", "CATEGORICAL"),
        (None, None),
        ("", None),
    ],
)
def test_dimension_type(data_type, expected) -> None:
    assert dimension_type(data_type) == expected


def test_describe_joins_comment_and_synonyms() -> None:
    assert describe("A region", "area, zone") == "A region Synonyms: area, zone."
    assert describe("A region", None) == "A region"
    assert describe(None, None) is None


# ---------------------------------------------------------------------------
# Expression resolution primitives
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("expression", "expected"),
    [
        ("customers.c_region", [("customers", "c_region")]),
        ('"orders"."o amount"', [("orders", "o amount")]),
        ("db.schema.orders.amount", [("orders", "amount")]),
        ("SUM(orders.o_totalprice)", [("orders", "o_totalprice")]),
        ("MEASURE(a) / MEASURE(b)", []),
        (None, []),
        ("", []),
    ],
)
def test_extract_column_refs(expression, expected) -> None:
    assert extract_column_refs(expression) == expected


def test_match_semantic_name_is_table_scoped_and_case_insensitive() -> None:
    columns = {
        ("orders", "status"): {"expression": "orders.o_status"},
        ("returns", "status"): {"expression": "returns.r_status"},
    }
    assert match_semantic_name("ORDERS", "STATUS", columns) == ("orders", "status")
    assert match_semantic_name("returns", "status", columns) == ("returns", "status")
    assert match_semantic_name("orders", "missing", columns) is None


def test_lookup_base_table_is_case_insensitive() -> None:
    table_map = {"orders": ("ANALYTICS", "PUBLIC", "ORDERS")}
    assert lookup_base_table("ORDERS", table_map) == ("ANALYTICS", "PUBLIC", "ORDERS")
    assert lookup_base_table("missing", table_map) is None


def test_resolve_base_columns_follows_intra_view_references() -> None:
    columns = {
        ("orders", "revenue"): {"expression": "SUM(orders.total)"},
        ("orders", "total"): {"expression": "SUM(orders.o_totalprice)"},
        ("orders", "status"): {"expression": "orders.o_status"},
    }
    table_map = {"orders": ("ANALYTICS", "PUBLIC", "ORDERS")}
    resolved = resolve_base_columns(("orders", "revenue"), columns, table_map)
    assert resolved == [(("ANALYTICS", "PUBLIC", "ORDERS"), "o_totalprice")]
    assert resolve_base_columns(("orders", "status"), columns, table_map) == [
        (("ANALYTICS", "PUBLIC", "ORDERS"), "o_status")
    ]
    assert resolve_base_columns(("orders", "missing"), columns, table_map) == []


def test_resolve_base_columns_caps_cyclic_definitions() -> None:
    columns = {
        ("orders", "a"): {"expression": "orders.b"},
        ("orders", "b"): {"expression": "orders.a"},
    }
    table_map = {"orders": ("ANALYTICS", "PUBLIC", "ORDERS")}
    assert resolve_base_columns(("orders", "a"), columns, table_map) == []


def test_merge_semantic_view_column_first_wins() -> None:
    merged: dict[str, SemanticObjectRow] = {}
    merge_semantic_view_column(
        merged, SemanticObjectRow("orders", "status", "VARCHAR", "orders.o_status", "dim")
    )
    merge_semantic_view_column(
        merged, SemanticObjectRow("orders", "status", "NUMBER", "orders.o_count", "fact")
    )
    assert list(merged) == ["status"]
    assert merged["status"].data_type == "VARCHAR"


# ---------------------------------------------------------------------------
# Metric records
# ---------------------------------------------------------------------------


def test_build_metric_record() -> None:
    metric_row = SemanticObjectRow(
        "orders", "revenue", None, "SUM(orders.total)", "Total revenue", None
    )
    dimensions = [
        SemanticObjectRow("customers", "region", "VARCHAR", "customers.c_region", "Region", "area")
    ]
    facts = [SemanticObjectRow("orders", "total", "NUMBER", "SUM(orders.o_totalprice)", None, None)]
    record = build_metric_record(
        service="warehouse",
        database="ANALYTICS",
        schema="PUBLIC",
        view="SALES",
        view_fqn="warehouse.ANALYTICS.PUBLIC.SALES",
        metric_row=metric_row,
        dimension_rows=dimensions,
        fact_rows=facts,
    )
    assert isinstance(record, MetricRecord)
    assert record.name == build_metric_name(
        "warehouse", "ANALYTICS", "PUBLIC", "SALES", "orders", "revenue"
    )
    assert record.display_name == "revenue"
    assert record.description == "Total revenue"
    assert record.metric_type == "SUM"
    assert record.metric_expression is not None
    assert record.metric_expression.code == "SUM(orders.total)"
    assert [dimension.name for dimension in record.dimensions] == ["customers.region"]
    assert record.dimensions[0].type == "CATEGORICAL"
    assert record.dimensions[0].description == "Region Synonyms: area."
    assert [measure.name for measure in record.measures] == ["orders.total"]
    assert record.measures[0].aggregation == "SUM"
    assert [asset.fully_qualified_name for asset in record.assets] == [
        "warehouse.ANALYTICS.PUBLIC.SALES"
    ]


# ---------------------------------------------------------------------------
# Metadata discovery
# ---------------------------------------------------------------------------


def _semantic_reader() -> SequenceCatalogReader:
    return SequenceCatalogReader(
        databases=[DatabaseRow("ANALYTICS")],
        schemas=[SchemaRow("ANALYTICS", "PUBLIC")],
        tables=[TableRow("ANALYTICS", "PUBLIC", "ORDERS", "BASE TABLE")],
        columns=[ColumnRow("ANALYTICS", "PUBLIC", "ORDERS", "O_TOTALPRICE", "NUMBER", 1)],
        semantic_views=[("ANALYTICS", "PUBLIC", "SALES")],
        semantic_objects={
            ("ANALYTICS", "PUBLIC", "SALES"): {
                "semantic_dimensions": [
                    SemanticObjectRow(
                        "customers", "region", "VARCHAR", "customers.c_region", "Region", None
                    ),
                    SemanticObjectRow(
                        "orders", "status", "VARCHAR", "orders.o_status", None, None
                    ),
                ],
                "semantic_facts": [
                    SemanticObjectRow("orders", "status", "NUMBER", "COUNT(*)", None, None),
                    SemanticObjectRow(
                        "orders", "total", "NUMBER", "SUM(orders.o_totalprice)", None, None
                    ),
                ],
                "semantic_metrics": [
                    SemanticObjectRow(
                        "orders", "revenue", None, "SUM(orders.total)", "Total revenue", None
                    ),
                ],
            }
        },
    )


def _source(*, include_semantic_views: bool, reader: SequenceCatalogReader) -> SnowflakeSource:
    return SnowflakeSource(
        SourceConfig(
            type="snowflake",
            service_name="warehouse",
            connection={
                "account": "xy12345",
                "username": "u",
                "warehouse": "COMPUTE_WH",
                "includeSemanticViews": include_semantic_views,
            },
            include_databases=["ANALYTICS"],
            include_schemas=["PUBLIC"],
        ),
        reader=reader,
    )


def test_semantic_view_discovered_as_table_with_columns_and_metrics() -> None:
    records = list(_source(include_semantic_views=True, reader=_semantic_reader()).produce())
    tables = [record for record in records if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["ORDERS", "SALES"]
    view = tables[1]
    assert view.table_type == "SemanticView"
    # Dimensions + facts, deduplicated by name, first wins.
    assert [column.name for column in view.columns] == ["region", "status", "total"]
    assert view.columns[1].data_type == "VARCHAR"
    metrics = [record for record in records if isinstance(record, MetricRecord)]
    assert len(metrics) == 1
    assert metrics[0].display_name == "revenue"
    assert metrics[0].metric_type == "SUM"
    assert metrics[0].name == build_metric_name(
        "warehouse", "ANALYTICS", "PUBLIC", "SALES", "orders", "revenue"
    )


def test_semantic_views_skipped_when_flag_off() -> None:
    records = list(_source(include_semantic_views=False, reader=_semantic_reader()).produce())
    tables = [record for record in records if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["ORDERS"]
    assert not [record for record in records if isinstance(record, MetricRecord)]


class _FailingSemanticReader(SequenceCatalogReader):
    def list_semantic_view_names(self, database: str, schema: str):  # type: ignore[override]
        raise RuntimeError("SEMANTIC_VIEWS does not exist")


def test_semantic_view_failure_skips_gracefully() -> None:
    reader = _FailingSemanticReader(
        databases=[DatabaseRow("ANALYTICS")],
        schemas=[SchemaRow("ANALYTICS", "PUBLIC")],
        tables=[TableRow("ANALYTICS", "PUBLIC", "ORDERS", "BASE TABLE")],
    )
    records = list(_source(include_semantic_views=True, reader=reader).produce())
    tables = [record for record in records if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["ORDERS"]


class _FakeCursor:
    def __init__(self, rows):
        self.rows = rows
        self.sql = None
        self.params = None

    def execute(self, sql, params=()):
        self.sql = sql
        self.params = params

    def fetchall(self):
        return self.rows

    def close(self):
        pass


class _FakeConnection:
    def __init__(self, cursor: _FakeCursor):
        self._cursor = cursor

    def cursor(self):
        return self._cursor

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return None


def test_cursor_reader_semantic_queries_are_database_qualified() -> None:
    cursor = _FakeCursor([("SALES",)])
    reader = CursorCatalogReader(lambda: _FakeConnection(cursor))
    assert reader.list_semantic_view_names("ANALYTICS", "PUBLIC") == ["SALES"]
    assert '"ANALYTICS".INFORMATION_SCHEMA.SEMANTIC_VIEWS' in cursor.sql
    assert cursor.params == ("PUBLIC",)
    cursor.rows = [("orders", "revenue", None, "SUM(orders.total)", None, None)]
    objects = reader.list_semantic_view_objects("ANALYTICS", "PUBLIC", "SALES")
    assert set(objects) == {"semantic_dimensions", "semantic_facts", "semantic_metrics"}
    assert objects["semantic_metrics"][0].name == "revenue"
    assert '"ANALYTICS".INFORMATION_SCHEMA.semantic_metrics' in cursor.sql
    assert cursor.params == ("PUBLIC", "SALES")
