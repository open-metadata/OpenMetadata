# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

import pytest

from smartmetadata_ingestion.errors import WorkflowError

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.postgres import (
    ColumnRow,
    PostgresSource,
    SchemaRow,
    SequenceCatalogReader,
    TableRow,
    ViewRow,
)
from smartmetadata_ingestion.records import (
    DatabaseRecord,
    DatabaseServiceRecord,
    SchemaRecord,
    TableRecord,
)


def _reader() -> SequenceCatalogReader:
    return SequenceCatalogReader(
        schemas=[
            SchemaRow("public"),
            SchemaRow("pg_catalog"),
            SchemaRow("hidden"),
        ],
        tables=[
            TableRow("public", "orders", "BASE TABLE"),
            TableRow("public", "orders_v", "VIEW"),
            TableRow("hidden", "secret", "BASE TABLE"),
        ],
        columns=[
            ColumnRow("public", "orders", "id", "integer", 1),
            ColumnRow("public", "orders", "email", "character varying", 2, 128),
            ColumnRow("public", "orders_v", "id", "integer", 1),
        ],
        views=[
            ViewRow("public", "orders_v", "SELECT id FROM public.orders"),
        ],
    )


def test_postgres_source_emits_hierarchy() -> None:
    source = PostgresSource(
        SourceConfig(
            type="postgres",
            service_name="warehouse",
            connection={"hostPort": "localhost:5432", "username": "u", "database": "analytics"},
            include_schemas=["public"],
        ),
        reader=_reader(),
    )
    records = list(source.produce())
    kinds = [record.kind for record in records]
    assert kinds == ["databaseService", "database", "schema", "table", "table"]
    service = records[0]
    assert isinstance(service, DatabaseServiceRecord)
    assert service.service_type == "Postgres"
    assert service.connection is not None
    assert "authType" not in service.connection["config"]
    database = records[1]
    assert isinstance(database, DatabaseRecord)
    assert database.name == "analytics"
    schema = records[2]
    assert isinstance(schema, SchemaRecord)
    assert schema.database == "warehouse.analytics"
    tables = [record for record in records if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["orders", "orders_v"]
    assert tables[0].columns[0].data_type == "INT"
    assert tables[0].columns[1].data_type == "VARCHAR"
    assert tables[0].columns[1].data_length == 128
    assert tables[1].table_type == "View"


def test_postgres_data_length_gated_by_mapped_type() -> None:
    # Same gate as MySQL, through the shared helper: TEXT/BYTEA carry
    # no dataLength even when the catalog reports a length; VARCHAR
    # keeps its length, unbounded VARCHAR defaults to 1.
    reader = SequenceCatalogReader(
        schemas=[SchemaRow("public")],
        tables=[TableRow("public", "docs", "BASE TABLE")],
        columns=[
            ColumnRow("public", "docs", "body", "text", 1, 4294967295),
            ColumnRow("public", "docs", "raw", "bytea", 2, 4294967295),
            ColumnRow("public", "docs", "title", "character varying", 3, 128),
            ColumnRow("public", "docs", "note", "character varying", 4),
        ],
        views=[],
    )
    source = PostgresSource(
        SourceConfig(
            type="postgres",
            service_name="warehouse",
            connection={"hostPort": "localhost:5432", "username": "u", "database": "analytics"},
            include_schemas=["public"],
        ),
        reader=reader,
    )
    tables = [record for record in source.produce() if isinstance(record, TableRecord)]
    assert len(tables) == 1
    columns = tables[0].columns
    assert columns[0].data_type == "TEXT"
    assert columns[0].data_length is None
    assert columns[1].data_type == "BYTEA"
    assert columns[1].data_length is None
    assert columns[2].data_type == "VARCHAR"
    assert columns[2].data_length == 128
    assert columns[3].data_type == "VARCHAR"
    assert columns[3].data_length == 1


def test_store_connection_secrets_is_opt_in() -> None:
    source = PostgresSource(
        SourceConfig(
            type="postgres",
            service_name="warehouse",
            connection={
                "hostPort": "localhost:5432",
                "username": "u",
                "password": "secret",
                "database": "analytics",
            },
            store_connection_secrets=True,
            include_schemas=["public"],
        ),
        reader=_reader(),
    )
    service = next(iter(source.produce()))
    assert isinstance(service, DatabaseServiceRecord)
    assert service.connection["config"]["authType"]["password"] == "secret"


# --- OM DefaultDatabaseSpec full-chain BehaviorMatched (unit) ---
from smartmetadata_ingestion.connectors.postgres_common import (
    ColumnRow as PgColumnRow,
    DatabaseRow as PgDatabaseRow,
    ProfileStatRow as PgProfileStatRow,
    SampleRow as PgSampleRow,
    SchemaRow as PgSchemaRow,
    SequenceCatalogReader as PgSequenceCatalogReader,
    SequenceProfileReader as PgSequenceProfileReader,
    TableRow as PgTableRow,
    ViewRow as PgViewRow,
    run_connection_test as pg_run_connection_test,
)
from smartmetadata_ingestion.connectors.postgres_profiler import (
    PostgresProfilerInterface,
    PostgresSampler,
)
from smartmetadata_ingestion.connectors.postgres_quality import PostgresTestSuiteInterface
from smartmetadata_ingestion.connectors.postgres_usage import PostgresUsageSource
from smartmetadata_ingestion.connectors.postgres_data_diff import (
    PostgresDataDiff,
    PostgresTableParameter,
)
from smartmetadata_ingestion.records import ProfileRecord, TableQueryRecord


def _pg_conn(**extra):
    base = {
        "hostPort": "localhost:5432",
        "username": "admin",
        "password": "secret",
        "database": "warehouse",
    }
    base.update(extra)
    return base


def test_postgres_common_connection_test_requires_fields() -> None:
    with pytest.raises(WorkflowError, match="hostPort"):
        pg_run_connection_test({"username": "admin", "database": "warehouse"})
    assert pg_run_connection_test(_pg_conn()) == ["CheckHostPort", "CheckUsername", "CheckDatabase"]


def test_postgres_live_connection_uses_auth_type_password(monkeypatch) -> None:
    # Same defect class as the MySQL source (step 6): the server returns
    # authType-only connection configs; a top-level-only read sends an
    # empty password and the catalog reads fail with Access denied.
    import sys
    from types import SimpleNamespace

    from smartmetadata_ingestion.connectors.postgres import _psycopg_connect

    calls = []
    fake_psycopg = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "psycopg", fake_psycopg)

    connect = _psycopg_connect(
        {
            "hostPort": "localhost:5432",
            "username": "ingest",
            "authType": {"password": "from-auth-type"},
            "database": "warehouse",
        }
    )
    connect()

    assert calls[0]["password"] == "from-auth-type"


def test_postgres_profiler_sampler_quality_usage_data_diff(tmp_path) -> None:
    reader = PgSequenceProfileReader(
        stats=[
            PgProfileStatRow(None, row_count=10),
            PgProfileStatRow("id", null_count=0, distinct_count=10, min_value="1", max_value="10"),
        ],
        samples=[PgSampleRow({"id": 1}), PgSampleRow({"id": 2})],
    )
    profile = PostgresProfilerInterface(reader).profile(
        service="pg", database="warehouse", schema="public", table="orders", timestamp=1
    )
    assert isinstance(profile, ProfileRecord)
    assert profile.table_profile["rowCount"] == 10
    assert PostgresSampler(reader).sample("warehouse", "public", "orders", limit=1) == [{"id": 1}]

    dq = PostgresTestSuiteInterface(execute=lambda expr: True)
    assert dq.run_test_case(test_case_fqn="tc", timestamp=1, expression="select 1").test_case_status == "Success"

    log_file = tmp_path / "query_log.csv"
    log_file.write_text(
        "query_text,user_name,start_time,end_time,duration,cost\n"
        "SELECT * FROM warehouse.public.orders,alice,2026-10-30 09:00:00.000,,5,\n",
        encoding="utf-8",
    )
    usage = PostgresUsageSource(
        SourceConfig(
            type="postgres-usage",
            service_name="pg",
            connection=_pg_conn(),
            query_log_file_path=str(log_file),
        ),
    )
    usage.prepare()
    events = list(usage.produce())
    assert len(events) == 1
    assert isinstance(events[0], TableQueryRecord)
    assert events[0].query == "SELECT * FROM warehouse.public.orders"

    param = PostgresTableParameter.build(
        _pg_conn(), database="warehouse", schema="public", table="orders", key_columns=["id"]
    )
    assert param["dialect"] == "postgres" and param["type"] == "Postgres"
    diff = PostgresDataDiff(fetch_keys=lambda side: [1, 2] if side["table"] == "orders" else [2, 3])
    result = diff.compare(param, {**param, "table": "orders_copy"})
    assert result["rowDiffCount"] == 2
