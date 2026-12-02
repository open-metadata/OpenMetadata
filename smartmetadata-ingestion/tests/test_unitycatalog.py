# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.databricks_common import (
    ColumnRow,
    DatabaseRow,
    SchemaRow,
    SequenceCatalogReader,
    TableRow,
    ViewRow,
    run_connection_test,
)
from smartmetadata_ingestion.connectors.unitycatalog import UnityCatalogSource
from smartmetadata_ingestion.connectors.unitycatalog_data_diff import UnityCatalogTableParameter
from smartmetadata_ingestion.connectors.unitycatalog_usage import UnityCatalogUsageSource
from smartmetadata_ingestion.records import (
    DatabaseServiceRecord,
    SchemaRecord,
    TableQueryRecord,
    TableRecord,
)


def _conn(**extra):
    base = {
        "hostPort": "dbc-example.cloud.databricks.com",
        "authType": {"token": "dapi"},
        "catalog": "main",
        "includeMetricViews": True,
    }
    base.update(extra)
    return base


def _reader() -> SequenceCatalogReader:
    return SequenceCatalogReader(
        databases=[DatabaseRow("main"), DatabaseRow("system")],
        schemas=[SchemaRow("main", "default"), SchemaRow("main", "information_schema")],
        tables=[
            TableRow("main", "default", "ORDERS", "BASE TABLE"),
            TableRow("main", "default", "GMV", "METRIC_VIEW"),
            TableRow("main", "default", "ORDERS_V", "VIEW"),
        ],
        columns=[
            ColumnRow("main", "default", "ORDERS", "ID", "BIGINT", 1),
            ColumnRow("main", "default", "GMV", "VALUE", "DOUBLE", 1),
            ColumnRow("main", "default", "ORDERS_V", "ID", "BIGINT", 1),
        ],
        views=[ViewRow("main", "default", "ORDERS_V", "SELECT ID FROM default.ORDERS")],
    )


def test_unitycatalog_includes_metric_views_by_default() -> None:
    source = UnityCatalogSource(
        SourceConfig(
            type="unitycatalog",
            service_name="uc",
            connection=_conn(),
            include_databases=["main"],
            include_schemas=["default"],
        ),
        reader=_reader(),
    )
    source.prepare()
    records = list(source.produce())
    service = records[0]
    assert isinstance(service, DatabaseServiceRecord)
    assert service.service_type == "UnityCatalog"
    tables = [r.name for r in records if isinstance(r, TableRecord)]
    assert tables == ["ORDERS", "GMV", "ORDERS_V"]


def test_unitycatalog_can_skip_metric_views() -> None:
    source = UnityCatalogSource(
        SourceConfig(
            type="unitycatalog",
            service_name="uc",
            connection=_conn(includeMetricViews=False),
            include_databases=["main"],
            include_schemas=["default"],
        ),
        reader=_reader(),
    )
    tables = [r.name for r in source.produce() if isinstance(r, TableRecord)]
    assert tables == ["ORDERS", "ORDERS_V"]


def test_unitycatalog_http_path_optional_for_connection_test() -> None:
    steps = run_connection_test(_conn(), require_http_path=False)
    assert "CheckHostPort" in steps
    assert "CheckAuthType" in steps


def test_unitycatalog_usage_data_diff(tmp_path) -> None:
    log_file = tmp_path / "query_log.csv"
    log_file.write_text(
        "query_text,user_name,start_time,end_time,duration,cost\n"
        "SELECT * FROM main.default.ORDERS,alice,2026-10-29 09:00:00.000,,5,\n",
        encoding="utf-8",
    )
    events = list(
        UnityCatalogUsageSource(
            SourceConfig(
                type="unitycatalog-usage",
                service_name="uc",
                connection=_conn(),
                query_log_file_path=str(log_file),
            ),
        ).produce()
    )
    assert len(events) == 1
    assert isinstance(events[0], TableQueryRecord)
    assert events[0].query == "SELECT * FROM main.default.ORDERS"
    payload = UnityCatalogTableParameter.build(
        _conn(httpPath="/sql/1.0/warehouses/x"),
        catalog="main",
        schema="default",
        table="ORDERS",
    )
    assert payload["type"] == "UnityCatalog"


def test_unitycatalog_database_schema_restricts_before_pipeline_pattern() -> None:
    # Pin layering (D-L2a): databaseSchema restricts the candidates to
    # exactly that schema — an exact name, not a regex — and the
    # pipeline pattern filters on top. A restriction naming no listed
    # schema selects nothing even when the pattern matches, and a
    # restriction that merely prefixes a schema name matches nothing.
    source = UnityCatalogSource(
        SourceConfig(
            type="unitycatalog",
            service_name="uc",
            connection=_conn(databaseSchema="other"),
            include_databases=["main"],
            include_schemas=["default"],
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []
    source = UnityCatalogSource(
        SourceConfig(
            type="unitycatalog",
            service_name="uc",
            connection=_conn(databaseSchema="def"),
            include_databases=["main"],
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []
