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
from smartmetadata_ingestion.connectors.timescale import TimescaleSource
from smartmetadata_ingestion.connectors.timescale_common import (
    ColumnRow,
    DatabaseRow,
    SchemaRow,
    SequenceCatalogReader,
    SequenceProfileReader,
    TableRow,
    ViewRow,
    ProfileStatRow,
    SampleRow,
    run_connection_test,
)
from smartmetadata_ingestion.connectors.timescale_profiler import (
    TimescaleProfilerInterface,
    TimescaleSampler,
)
from smartmetadata_ingestion.connectors.timescale_quality import TimescaleTestSuiteInterface
from smartmetadata_ingestion.connectors.timescale_usage import TimescaleUsageSource
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.records import (
    DatabaseRecord,
    DatabaseServiceRecord,
    ProfileRecord,
    SchemaRecord,
    TableQueryRecord,
    TableRecord,
    UsageRecord,
)


def _conn(**extra):
    base = {
        "hostPort": "localhost:5432",
        "username": "admin",
        "password": "secret",
        "database": "analytics",
    }
    base.update(extra)
    return base


def _reader() -> SequenceCatalogReader:
    return SequenceCatalogReader(
        databases=[
            DatabaseRow("analytics"),
            DatabaseRow("template0"),
        ],
        schemas=[
            SchemaRow("analytics", "public"),
            SchemaRow("analytics", "pg_catalog"),
        ],
        tables=[
            TableRow("analytics", "public", "orders", "BASE TABLE", "fact"),
            TableRow("analytics", "public", "orders_v", "VIEW"),
        ],
        columns=[
            ColumnRow("analytics", "public", "orders", "id", "bigint", 1),
            ColumnRow("analytics", "public", "orders", "email", "varchar", 2, 256),
            ColumnRow("analytics", "public", "orders_v", "id", "bigint", 1),
        ],
        views=[
            ViewRow("analytics", "public", "orders_v", "SELECT id FROM public.orders"),
        ],
    )


def test_timescale_connection_test_requires_fields() -> None:
    with pytest.raises(WorkflowError, match="hostPort"):
        run_connection_test({"username": "admin", "database": "analytics"})
    with pytest.raises(WorkflowError, match="username"):
        run_connection_test({"hostPort": "localhost:5432", "database": "analytics"})
    with pytest.raises(WorkflowError, match="database"):
        run_connection_test({"hostPort": "localhost:5432", "username": "admin"})
    assert run_connection_test(_conn()) == ["CheckHostPort", "CheckUsername", "CheckDatabase"]


def test_timescale_metadata_tree() -> None:
    source = TimescaleSource(
        SourceConfig(
            type="timescale",
            service_name="timescale-svc",
            connection=_conn(),
            include_schemas=["public"],
            store_connection_secrets=True,
        ),
        reader=_reader(),
    )
    source.prepare()
    records = list(source.produce())
    service = records[0]
    assert isinstance(service, DatabaseServiceRecord)
    assert service.service_type == "Timescale"
    assert service.connection["config"]["type"] == "Timescale"
    assert service.connection["config"]["scheme"] == "postgresql+psycopg2"
    assert service.connection["config"]["authType"]["password"] == "secret"
    assert isinstance(records[1], DatabaseRecord)
    assert records[1].name == "analytics"
    assert isinstance(records[2], SchemaRecord)
    assert records[2].name == "public"
    tables = [r for r in records if isinstance(r, TableRecord)]
    assert {t.name for t in tables} == {"orders", "orders_v"}
    orders = next(t for t in tables if t.name == "orders")
    assert orders.columns[0].data_type == "BIGINT"
    # Metadata never emits lineage: view lineage belongs to the Lineage Agent.
    assert not any(r.kind == "lineage" for r in records)


def test_timescale_profiler_and_sample() -> None:
    reader = SequenceProfileReader(
        stats=[
            ProfileStatRow(None, row_count=10),
            ProfileStatRow("id", null_count=0, distinct_count=10, min_value="1", max_value="10"),
        ],
        samples=[SampleRow({"id": 1}), SampleRow({"id": 2})],
    )
    profile = TimescaleProfilerInterface(reader).profile(
        service="s", database="analytics", schema="public", table="orders", timestamp=1
    )
    assert isinstance(profile, ProfileRecord)
    assert profile.table_profile["rowCount"] == 10
    assert profile.column_profile[0]["name"] == "id"
    samples = TimescaleSampler(reader).sample("analytics", "public", "orders", limit=1)
    assert samples == [{"id": 1}]


def test_timescale_quality() -> None:
    iface = TimescaleTestSuiteInterface(execute=lambda expr: True)
    result = iface.run_test_case(
        test_case_fqn="tc", timestamp=1, expression="select 1", expected=True
    )
    assert result.test_case_status == "Success"


def test_timescale_usage(tmp_path) -> None:
    log_file = tmp_path / "query_log.csv"
    log_file.write_text(
        "query_text,user_name,start_time,end_time,duration,cost\n"
        "SELECT * FROM analytics.public.orders,alice,2026-10-30 09:00:00.000,,5,\n",
        encoding="utf-8",
    )
    source = TimescaleUsageSource(
        SourceConfig(
            type="timescale-usage",
            service_name="s",
            connection=_conn(),
            query_log_file_path=str(log_file),
        ),
    )
    source.prepare()
    events = list(source.produce())
    assert len(events) == 1
    assert isinstance(events[0], TableQueryRecord)
    assert events[0].query == "SELECT * FROM analytics.public.orders"



def test_timescale_database_schema_restricts_before_pipeline_pattern() -> None:
    # Fork convention (D-L2a), not pin behavior: this type's connection
    # schema declares no `databaseSchema`, so pin never restricts it —
    # pin's restriction covers only the five declaring types (mysql,
    # mariaDB, doris, databricks, unityCatalog). The fork honors the key
    # anyway, consistently with the reconcile gate, which already lists
    # it for this type. The restriction narrows the candidates to
    # exactly that schema — an exact name, not a regex — and the
    # pipeline pattern filters on top. A restriction naming no listed
    # schema selects nothing even when the pattern matches, and a
    # restriction that merely prefixes a schema name matches nothing.
    source = TimescaleSource(
        SourceConfig(
            type="timescale",
            service_name="timescale-svc",
            connection=_conn(databaseSchema="other"),
            include_schemas=["public"],
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []
    source = TimescaleSource(
        SourceConfig(
            type="timescale",
            service_name="timescale-svc",
            connection=_conn(databaseSchema="pub"),
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []
