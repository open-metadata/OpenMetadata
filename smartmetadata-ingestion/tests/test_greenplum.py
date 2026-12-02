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
from smartmetadata_ingestion.connectors.greenplum import GreenplumSource
from smartmetadata_ingestion.connectors.greenplum_common import (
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
from smartmetadata_ingestion.connectors.greenplum_profiler import (
    GreenplumProfilerInterface,
    GreenplumSampleHelper,
)
from smartmetadata_ingestion.connectors.greenplum_quality import GreenplumTestSuiteInterface
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.records import (
    DatabaseRecord,
    DatabaseServiceRecord,
    ProfileRecord,
    SchemaRecord,
    TableRecord,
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


def test_greenplum_connection_test_requires_fields() -> None:
    with pytest.raises(WorkflowError, match="hostPort"):
        run_connection_test({"username": "admin", "database": "analytics"})
    with pytest.raises(WorkflowError, match="username"):
        run_connection_test({"hostPort": "localhost:5432", "database": "analytics"})
    with pytest.raises(WorkflowError, match="database"):
        run_connection_test({"hostPort": "localhost:5432", "username": "admin"})
    assert run_connection_test(_conn()) == ["CheckHostPort", "CheckUsername", "CheckDatabase"]


def test_greenplum_metadata_tree() -> None:
    source = GreenplumSource(
        SourceConfig(
            type="greenplum",
            service_name="greenplum-svc",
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
    assert service.service_type == "Greenplum"
    assert service.connection["config"]["type"] == "Greenplum"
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


def test_greenplum_profiler_and_sample() -> None:
    reader = SequenceProfileReader(
        stats=[
            ProfileStatRow(None, row_count=10),
            ProfileStatRow("id", null_count=0, distinct_count=10, min_value="1", max_value="10"),
        ],
        samples=[SampleRow({"id": 1}), SampleRow({"id": 2})],
    )
    profile = GreenplumProfilerInterface(reader).profile(
        service="s", database="analytics", schema="public", table="orders", timestamp=1
    )
    assert isinstance(profile, ProfileRecord)
    assert profile.table_profile["rowCount"] == 10
    assert profile.column_profile[0]["name"] == "id"
    samples = GreenplumSampleHelper(reader).sample("analytics", "public", "orders", limit=1)
    assert samples == [{"id": 1}]


def test_greenplum_quality() -> None:
    iface = GreenplumTestSuiteInterface(execute=lambda expr: True)
    result = iface.run_test_case(
        test_case_fqn="tc", timestamp=1, expression="select 1", expected=True
    )
    assert result.test_case_status == "Success"

def test_greenplum_has_no_usage_scaffolding() -> None:
    """OM Greenplum service_spec has no Usage; keep dead Usage path out of common."""
    import smartmetadata_ingestion.connectors.greenplum_common as common

    for name in ("UsageEventRow", "UsageReader", "SequenceUsageReader"):
        assert not hasattr(common, name), f"unexpected invent: {name}"
    for name in (
        "SequenceCatalogReader",
        "SequenceProfileReader",
        "run_connection_test",
        "CursorCatalogReader",
    ):
        assert hasattr(common, name), name


def test_greenplum_database_schema_restricts_before_pipeline_pattern() -> None:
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
    source = GreenplumSource(
        SourceConfig(
            type="greenplum",
            service_name="greenplum-svc",
            connection=_conn(databaseSchema="other"),
            include_schemas=["public"],
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []
    source = GreenplumSource(
        SourceConfig(
            type="greenplum",
            service_name="greenplum-svc",
            connection=_conn(databaseSchema="pub"),
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []
