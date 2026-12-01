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
from smartmetadata_ingestion.errors import WorkflowExecutionError
from smartmetadata_ingestion.reconcile import (
    enabled_reconcile_kinds,
    reconcile_stale,
    service_family_for_source_type,
)
from smartmetadata_ingestion.topology import SeenSet


class FakeClient:
    def __init__(
        self,
        *,
        fail_paths: set[str] | None = None,
        results: dict[str, dict] | None = None,
    ) -> None:
        self.calls: list[dict] = []
        self._fail_paths = fail_paths or set()
        self._results = results or {}

    def delete_stale(self, entity_path, **kwargs):
        self.calls.append({"path": entity_path, **kwargs})
        if entity_path in self._fail_paths:
            raise RuntimeError(f"deleteStale refused for {entity_path}")
        return self._results.get(entity_path, {"ok": True})


def _seen(**kinds: set[str]) -> SeenSet:
    seen = SeenSet()
    for kind, fqns in kinds.items():
        seen.by_kind[kind] = set(fqns)
    return seen


def _source(**overrides) -> SourceConfig:
    config = SourceConfig(type="postgres", service_name="svc")
    for key, value in overrides.items():
        setattr(config, key, value)
    return config


def test_reconcile_stale_calls_only_enabled_kinds() -> None:
    client = FakeClient()
    seen = _seen(
        table={"svc.db.public.t"},
        schema={"svc.db.public"},
        database={"svc.db"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table"},
        dry_run=True,
    )
    assert [item["path"] for item in results] == ["/v1/tables"]
    assert client.calls[0]["dry_run"] is True
    assert client.calls[0]["seen_fqns"] == ["svc.db.public.t"]
    assert client.calls[0]["scope_fqn"] == "svc.db.public"
    assert client.calls[0]["scope_entity_type"] == "databaseSchema"


def test_reconcile_stale_includes_stored_procedures_when_seen() -> None:
    client = FakeClient()
    seen = _seen(
        table={"svc.db.public.t"},
        storedProcedure={"svc.db.public.sp"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table", "storedProcedure"},
    )
    assert [item["path"] for item in results] == [
        "/v1/tables",
        "/v1/storedProcedures",
    ]


def test_reconcile_stale_skips_empty_listings() -> None:
    # An enabled kind with nothing seen is never reconciled: the empty
    # listing cannot be told apart from a listing that never ran.
    client = FakeClient()
    seen = _seen(table={"svc.db.public.t"})
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table", "schema", "database", "storedProcedure"},
    )
    assert [item["path"] for item in results] == ["/v1/tables"]
    assert len(client.calls) == 1


def test_reconcile_stale_attempts_all_kinds_then_fails() -> None:
    # One kind's failure does not skip the others, and the run fails:
    # a partially reconciled run must never report success.
    client = FakeClient(fail_paths={"/v1/tables"})
    seen = _seen(table={"svc.db.public.t"}, schema={"svc.db.public"})
    with pytest.raises(WorkflowExecutionError, match="table"):
        reconcile_stale(
            client,
            scope_fqn="svc",
            scope_entity_type="databaseService",
            seen=seen,
            enabled_kinds={"table", "schema"},
        )
    assert [call["path"] for call in client.calls] == [
        "/v1/tables",
        "/v1/databaseSchemas",
    ]


def test_reconcile_stale_fails_on_failed_request_entries() -> None:
    # A 200 deleteStale response can still carry per-entity failures
    # in failedRequest: the run fails, the failing entries are named,
    # and the remaining kinds are still attempted.
    client = FakeClient(
        results={
            "/v1/tables": {
                "successRequest": [{"request": "svc.db.public.kept", "status": 200}],
                "failedRequest": [
                    {
                        "request": "svc.db.public.gone",
                        "status": 500,
                        "message": "delete refused",
                    }
                ],
            },
            "/v1/databaseSchemas": {"successRequest": [], "failedRequest": []},
        }
    )
    seen = _seen(table={"svc.db.public.t"}, schema={"svc.db.public"})
    with pytest.raises(WorkflowExecutionError) as exc_info:
        reconcile_stale(
            client,
            scope_fqn="svc",
            scope_entity_type="databaseService",
            seen=seen,
            enabled_kinds={"table", "schema"},
        )
    assert "1 failed request" in str(exc_info.value)
    assert "svc.db.public.gone: delete refused" in str(exc_info.value)
    assert [call["path"] for call in client.calls] == [
        "/v1/tables",
        "/v1/databaseSchemas",
    ]


def test_reconcile_stale_accepts_empty_failed_request_list() -> None:
    # An explicit empty failedRequest list is a clean result: the kind
    # reconciles and its payload is reported.
    client = FakeClient(
        results={"/v1/tables": {"successRequest": [], "failedRequest": []}}
    )
    seen = _seen(table={"svc.db.public.t"})
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table"},
    )
    assert [item["path"] for item in results] == ["/v1/tables"]


def test_enabled_kinds_follow_schema_defaults() -> None:
    # Schema defaults: tables, stored procedures, and the other
    # families' kinds reconcile; schemas and databases do not. Family
    # scoping happens in reconcile_stale (scope entity type), not here.
    assert enabled_reconcile_kinds(_source()) == {
        "table",
        "storedProcedure",
        "topic",
        "chart",
        "dashboard",
        "container",
        "pipeline",
    }


def test_enabled_kinds_table_filters_do_not_skip_table_reconcile() -> None:
    # Official mark_* still runs when the corresponding filter pattern
    # is set. Filtered-out names are absent from the seen set, not
    # skipped at the kind gate.
    assert "table" in enabled_reconcile_kinds(_source(include_tables=["^orders$"]))
    assert "table" in enabled_reconcile_kinds(_source(exclude_tables=["^tmp_"]))
    assert "storedProcedure" in enabled_reconcile_kinds(
        _source(include_stored_procedures=["^sp_keep$"])
    )
    assert "storedProcedure" in enabled_reconcile_kinds(
        _source(exclude_stored_procedures=["^sp_tmp_"])
    )
    assert "schema" in enabled_reconcile_kinds(
        _source(mark_deleted_schemas=True, include_schemas=["public"])
    )
    assert "database" in enabled_reconcile_kinds(
        _source(mark_deleted_databases=True, exclude_databases=["scratch"])
    )


def test_enabled_kinds_empty_default_excludes_do_not_narrow() -> None:
    # P-1: SourceConfig.exclude_schemas defaults to an empty list.
    # Official mark_schemas_as_deleted still runs when an explicit
    # schema exclude is set: schema deleteStale is per listed
    # database, and excluded names are simply absent from seenFqns.
    source = _source(mark_deleted_schemas=True)
    assert source.exclude_schemas == []
    assert "schema" in enabled_reconcile_kinds(source)
    assert "schema" in enabled_reconcile_kinds(
        _source(
            mark_deleted_schemas=True,
            exclude_schemas=["information_schema", "pg_catalog", "pg_toast"],
        )
    )
    assert "schema" in enabled_reconcile_kinds(
        _source(
            mark_deleted_schemas=True,
            exclude_schemas=["information_schema", "pg_catalog", "pg_toast", "archive"],
        )
    )


def test_enabled_kinds_include_toggles_do_not_skip_table_reconcile() -> None:
    # Official mark_tables_as_deleted / mark_stored_procedures_as_deleted
    # do not inspect includeTables / includeViews / includeStoredProcedures.
    # Omitted names are simply absent from the seen set; an empty listing
    # is a no-op later in reconcile_stale, not a kind-level skip here.
    assert "table" in enabled_reconcile_kinds(_source(include_tables_enabled=False))
    assert "table" in enabled_reconcile_kinds(_source(include_views=False))
    assert "table" in enabled_reconcile_kinds(
        _source(include_tables_enabled=False, include_views=False)
    )
    assert "storedProcedure" in enabled_reconcile_kinds(
        _source(include_stored_procedures_enabled=False)
    )


def test_enabled_kinds_database_family_filters_do_not_skip_markdeleted() -> None:
    # Official mark_* still runs when a database or schema include or
    # exclude is set. Table/procedure stay per-schema; schema is
    # per-database; database is service-scoped. A schema/database
    # filter (including official MySQL system-schema excludes) must
    # not disable any of those kinds.
    narrowed = _source(
        mark_deleted_schemas=True,
        mark_deleted_databases=True,
        include_databases=["^db1$"],
    )
    assert enabled_reconcile_kinds(narrowed) == {
        "table",
        "schema",
        "database",
        "storedProcedure",
        "topic",
        "chart",
        "dashboard",
        "container",
        "pipeline",
    }
    assert "table" in enabled_reconcile_kinds(_source(exclude_databases=["scratch"]))
    assert "storedProcedure" in enabled_reconcile_kinds(
        _source(exclude_databases=["scratch"])
    )
    assert "schema" in enabled_reconcile_kinds(
        _source(mark_deleted_schemas=True, include_databases=["^db1$"])
    )
    assert "table" in enabled_reconcile_kinds(_source(include_schemas=["^public$"]))
    assert "storedProcedure" in enabled_reconcile_kinds(
        _source(include_schemas=["^public$"])
    )
    assert "table" in enabled_reconcile_kinds(
        _source(exclude_schemas=["information_schema", "pg_catalog", "pg_toast", "archive"])
    )


def test_enabled_kinds_narrowing_does_not_flow_downward() -> None:
    # A schema pattern must not disable database or table reconcile,
    # and a table pattern must not disable schema or procedure
    # reconcile. Official mark_databases_as_deleted still runs on
    # single-database sources when the flag is on.
    source = _source(
        type="snowflake",
        connection={},
        mark_deleted_databases=True,
        include_schemas=["^public$"],
    )
    assert "database" in enabled_reconcile_kinds(source)
    assert "table" in enabled_reconcile_kinds(source)
    source = _source(
        mark_deleted_schemas=True, include_tables=["^orders$"]
    )
    kinds = enabled_reconcile_kinds(source)
    assert "table" in kinds
    assert "schema" in kinds
    assert "storedProcedure" in kinds


def test_enabled_kinds_empty_default_excludes_do_not_narrow_descendants() -> None:
    # P-1: with the empty default, tables and procedures reconcile; an
    # explicit exclude of the old default names narrows the schema
    # level and therefore its descendant kinds.
    source = _source()
    assert source.exclude_schemas == []
    kinds = enabled_reconcile_kinds(source)
    assert "table" in kinds
    assert "storedProcedure" in kinds
    narrowed_kinds = enabled_reconcile_kinds(
        _source(exclude_schemas=["information_schema", "pg_catalog", "pg_toast"])
    )
    assert "table" in narrowed_kinds
    assert "storedProcedure" in narrowed_kinds


@pytest.mark.parametrize(
    "source_type,connection",
    [
        ("snowflake", {"database": "ANALYTICS"}),
        ("databricks", {"catalog": "main"}),
        ("unitycatalog", {"catalog": "main"}),
        ("mssql", {"database": "db1"}),
        ("greenplum", {"database": "db1"}),
        ("timescale", {"database": "db1"}),
        ("redshift", {"database": "db1"}),
        ("mssql", {"database": "db1", "ingestAllDatabases": False}),
    ],
)
def test_enabled_kinds_connection_database_narrowing_does_not_skip_markdeleted(
    source_type: str, connection: dict
) -> None:
    # Official still runs mark_databases_as_deleted / mark_schemas_as_deleted
    # when the connection lists one database. Filtered-out or unlisted
    # sibling databases are absent from seenFqns and are soft-deleted
    # if the flag is on; schema deleteStale is scoped to the listed
    # database, so other databases' schemas stay out of scope.
    source = _source(
        type=source_type,
        connection=connection,
        mark_deleted_schemas=True,
        mark_deleted_databases=True,
    )
    assert enabled_reconcile_kinds(source) == {
        "table",
        "schema",
        "database",
        "storedProcedure",
        "topic",
        "chart",
        "dashboard",
        "container",
        "pipeline",
    }


@pytest.mark.parametrize("source_type", ["mssql", "greenplum", "timescale", "redshift"])
def test_enabled_kinds_entry_database_escape_lists_all_databases(source_type: str) -> None:
    # ingestAllDatabases cancels the entry-database narrowing: the
    # reader lists every database, so the listing is complete again.
    source = _source(
        type=source_type,
        connection={"database": "db1", "ingestAllDatabases": True},
        mark_deleted_schemas=True,
        mark_deleted_databases=True,
    )
    kinds = enabled_reconcile_kinds(source)
    assert "database" in kinds
    assert "schema" in kinds
    assert "table" in kinds
    assert "storedProcedure" in kinds


@pytest.mark.parametrize(
    "source_type,connection",
    [
        ("mysql", {"databaseSchema": "public"}),
        ("mysql", {"database_schema": "public"}),
        ("mariadb", {"databaseSchema": "public"}),
        ("doris", {"databaseSchema": "public"}),
        ("mssql", {"databaseSchema": "dbo"}),
        ("greenplum", {"databaseSchema": "public"}),
        ("timescale", {"databaseSchema": "public"}),
        ("redshift", {"databaseSchema": "public"}),
        ("databricks", {"databaseSchema": "default"}),
        ("unitycatalog", {"databaseSchema": "default"}),
    ],
)
def test_enabled_kinds_connection_schema_narrowing_does_not_skip_markdeleted(
    source_type: str, connection: dict
) -> None:
    # Official get_raw_database_schema_names yields only
    # connection.databaseSchema when it is set, then
    # mark_schemas_as_deleted still runs for the current database.
    # Other schemas in that database are absent from seenFqns and
    # are soft-deleted if the flag is on.
    source = _source(
        type=source_type,
        connection=connection,
        mark_deleted_schemas=True,
        mark_deleted_databases=True,
    )
    kinds = enabled_reconcile_kinds(source)
    assert "schema" in kinds
    assert "table" in kinds
    assert "storedProcedure" in kinds
    assert "database" in kinds


def test_enabled_kinds_single_database_sources_still_reconcile_databases() -> None:
    # Official CommonDbSource / Postgres default lists one database,
    # then mark_databases_as_deleted still runs at service scope when
    # the flag is on. Sibling databases not listed this run are
    # soft-deleted. Schema reconcile stays enabled as well.
    for source_type in ("postgres", "mysql", "mariadb", "doris"):
        source = _source(
            type=source_type,
            connection={},
            mark_deleted_schemas=True,
            mark_deleted_databases=True,
        )
        kinds = enabled_reconcile_kinds(source)
        assert "database" in kinds
        assert "schema" in kinds
        assert "table" in kinds
        assert "storedProcedure" in kinds


def test_enabled_kinds_postgres_connection_database_does_not_skip_database_kind() -> None:
    # Official Postgres yields only connection.database when
    # ingestAllDatabases is false (the default), then still runs
    # mark_databases_as_deleted if the flag is on.
    source = _source(
        type="postgres",
        connection={"database": "analytics"},
        mark_deleted_databases=True,
    )
    kinds = enabled_reconcile_kinds(source)
    assert "database" in kinds
    assert "table" in kinds
    assert "storedProcedure" in kinds


def test_enabled_kinds_snowflake_has_no_schema_fallback() -> None:
    # Snowflake selects schemas from include_schemas only: a
    # databaseSchema connection value does not narrow anything.
    source = _source(
        type="snowflake",
        connection={"databaseSchema": "PUBLIC"},
        mark_deleted_schemas=True,
    )
    kinds = enabled_reconcile_kinds(source)
    assert "table" in kinds
    assert "schema" in kinds


def test_enabled_kinds_connection_scope_uses_base_source_type() -> None:
    # Usage/lineage-suffixed source types resolve to their base
    # connector's connection scope.
    source = _source(type="snowflake-usage", connection={"database": "ANALYTICS"})
    assert "table" in enabled_reconcile_kinds(source)
    source = _source(type="mssql-lineage", connection={"databaseSchema": "dbo"})
    assert "table" in enabled_reconcile_kinds(source)


def test_enabled_kinds_ignore_connection_keys_for_unlisted_types() -> None:
    # Types with no connection-scope entry narrow through patterns
    # only; their connection keys carry no listing meaning for the gate.
    source = _source(
        type="static",
        connection={"database": "db1", "databaseSchema": "public"},
    )
    kinds = enabled_reconcile_kinds(source)
    assert "table" in kinds
    assert "storedProcedure" in kinds


def test_service_family_for_source_type() -> None:
    assert service_family_for_source_type("postgres") == "databaseService"
    assert service_family_for_source_type("kafka") == "messagingService"
    assert service_family_for_source_type("redpanda") == "messagingService"
    assert service_family_for_source_type("superset") == "dashboardService"
    assert service_family_for_source_type("s3") == "storageService"
    assert service_family_for_source_type("prefect") == "pipelineService"
    assert service_family_for_source_type("postgres-usage") == "databaseService"
    assert service_family_for_source_type("mysql-lineage") == "databaseService"
    assert service_family_for_source_type("static") == "databaseService"


def test_enabled_kinds_reports_gate_skipped_kinds() -> None:
    skipped: list[str] = []
    enabled = enabled_reconcile_kinds(
        _source(
            include_tables=["^orders$"],
            mark_deleted_schemas=True,
            include_schemas=["public"],
        ),
        skipped=skipped,
    )
    assert "table" in enabled
    assert "schema" in enabled
    assert "storedProcedure" in enabled
    # Official still reconciles tables, procedures, and schemas when
    # table or schema includes are set. Schema deleteStale is
    # per-database, so a schema include is not a kind-level skip.
    assert skipped == []


def test_enabled_kinds_does_not_report_flag_off_kinds() -> None:
    # Schemas and databases default off: reconcile was never requested
    # for them, so they are not skips.
    skipped: list[str] = []
    enabled_reconcile_kinds(_source(), skipped=skipped)
    assert skipped == []


def test_reconcile_stale_reports_empty_listing_skips() -> None:
    client = FakeClient()
    skipped: list[str] = []
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=_seen(table={"svc.db.public.t"}),
        enabled_kinds={"table", "storedProcedure"},
        skipped=skipped,
    )
    assert [item["path"] for item in results] == ["/v1/tables"]
    assert skipped == ["storedProcedure"]


def test_reconcile_stale_tables_use_official_per_schema_scope() -> None:
    # Official mark_tables_as_deleted calls deleteStale once per
    # databaseSchema, not once for the whole databaseService.
    client = FakeClient()
    seen = _seen(
        table={
            "svc.db.aetherforge.kept",
            "svc.db.nova_commerce.orders",
        },
        schema={"svc.db.aetherforge", "svc.db.nova_commerce"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table"},
    )
    assert [item["path"] for item in results] == ["/v1/tables", "/v1/tables"]
    calls = sorted(client.calls, key=lambda c: c["scope_fqn"])
    assert [c["scope_entity_type"] for c in calls] == ["databaseSchema", "databaseSchema"]
    assert [c["scope_fqn"] for c in calls] == [
        "svc.db.aetherforge",
        "svc.db.nova_commerce",
    ]
    # Official passes the full database_source_state into every
    # per-schema deleteStale, not a per-parent subset.
    full_seen = ["svc.db.aetherforge.kept", "svc.db.nova_commerce.orders"]
    assert calls[0]["seen_fqns"] == full_seen
    assert calls[1]["seen_fqns"] == full_seen


def test_mysql_system_schema_excludes_enable_table_reconcile() -> None:
    # The official MySQL metadata default excludes information_schema,
    # performance_schema, mysql, and sys. That must not skip table
    # markDeleted (Alma t503u drop-run regression).
    source = _source(
        type="mysql",
        exclude_schemas=[
            "^information_schema$",
            "^performance_schema$",
            "^mysql$",
            "^sys$",
        ],
    )
    assert "table" in enabled_reconcile_kinds(source)
    assert "storedProcedure" in enabled_reconcile_kinds(source)



def test_reconcile_stale_soft_deletes_emptied_schema_when_siblings_have_tables() -> None:
    # Official mark_tables_as_deleted iterates filtered-in schemas,
    # including a schema that listed zero tables this run, and passes
    # the full database_source_state. Sibling tables keep seenFqns
    # non-empty, so leftover tables in the emptied schema are
    # soft-deleted. allowEmptySeenFqns is not set.
    client = FakeClient()
    seen = _seen(
        table={"svc.db.nova_commerce.orders"},
        schema={"svc.db.aetherforge", "svc.db.nova_commerce"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table"},
    )
    assert [item["path"] for item in results] == ["/v1/tables", "/v1/tables"]
    calls = sorted(client.calls, key=lambda c: c["scope_fqn"])
    assert [c["scope_entity_type"] for c in calls] == [
        "databaseSchema",
        "databaseSchema",
    ]
    assert [c["scope_fqn"] for c in calls] == [
        "svc.db.aetherforge",
        "svc.db.nova_commerce",
    ]
    full_seen = ["svc.db.nova_commerce.orders"]
    assert calls[0]["seen_fqns"] == full_seen
    assert calls[1]["seen_fqns"] == full_seen
    for call in calls:
        assert "allow_empty_seen_fqns" not in call
        assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_soft_deletes_emptied_schema_procedures_with_siblings() -> None:
    # Official mark_stored_procedures_as_deleted uses the same
    # filtered-schema iteration and full stored_procedure_source_state.
    client = FakeClient()
    seen = _seen(
        storedProcedure={"svc.db.nova_commerce.sp_keep"},
        schema={"svc.db.aetherforge", "svc.db.nova_commerce"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"storedProcedure"},
    )
    assert [item["path"] for item in results] == [
        "/v1/storedProcedures",
        "/v1/storedProcedures",
    ]
    calls = sorted(client.calls, key=lambda c: c["scope_fqn"])
    assert [c["scope_fqn"] for c in calls] == [
        "svc.db.aetherforge",
        "svc.db.nova_commerce",
    ]
    full_seen = ["svc.db.nova_commerce.sp_keep"]
    assert calls[0]["seen_fqns"] == full_seen
    assert calls[1]["seen_fqns"] == full_seen


def test_reconcile_stale_skips_last_table_in_the_only_schema() -> None:
    # Official keep: allowEmptySeenFqns stays false. When the only
    # listed schema has no remaining tables, seenFqns is empty and
    # the server would no-op. Product skips client-side and must not
    # set the flag. DROP of one of several tables in the same schema
    # is still covered by test_reconcile_stale_calls_only_enabled_kinds
    # and the multi-table per-schema test above.
    client = FakeClient()
    skipped: list[str] = []
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=_seen(schema={"svc.db.public"}),
        enabled_kinds={"table"},
        skipped=skipped,
    )
    assert results == []
    assert client.calls == []
    assert skipped == ["table"]


def test_reconcile_stale_soft_deletes_tables_filtered_out_by_include_exclude() -> None:
    # Official mark_tables_as_deleted runs when tableFilterPattern is
    # set. Only listed tables enter database_source_state; filtered-out
    # names are absent from seenFqns, so a non-empty kind-level set
    # soft-deletes them. allowEmptySeenFqns stays unset.
    source = _source(include_tables=["^orders$"], exclude_tables=["^tmp_"])
    assert "table" in enabled_reconcile_kinds(source)
    client = FakeClient()
    seen = _seen(
        table={"svc.db.public.orders"},
        schema={"svc.db.public"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table"},
    )
    assert [item["path"] for item in results] == ["/v1/tables"]
    assert len(client.calls) == 1
    call = client.calls[0]
    assert call["scope_entity_type"] == "databaseSchema"
    assert call["scope_fqn"] == "svc.db.public"
    assert call["seen_fqns"] == ["svc.db.public.orders"]
    assert "svc.db.public.tmp_orders" not in call["seen_fqns"]
    assert "allow_empty_seen_fqns" not in call
    assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_soft_deletes_omitted_views_when_tables_were_listed() -> None:
    # Official includeViews=false omits views from get_tables_name_and_type,
    # so they never enter database_source_state. mark_tables_as_deleted
    # still runs; if some tables were listed, omitted views are stale.
    source = _source(include_views=False)
    assert "table" in enabled_reconcile_kinds(source)
    client = FakeClient()
    seen = _seen(
        table={"svc.db.public.orders"},
        schema={"svc.db.public"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"table"},
    )
    assert [item["path"] for item in results] == ["/v1/tables"]
    call = client.calls[0]
    assert call["scope_entity_type"] == "databaseSchema"
    assert call["scope_fqn"] == "svc.db.public"
    assert call["seen_fqns"] == ["svc.db.public.orders"]
    assert "svc.db.public.orders_v" not in call["seen_fqns"]
    assert "allow_empty_seen_fqns" not in call
    assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_empty_listing_when_include_tables_and_views_off_is_noop() -> None:
    # Official includeTables=false and includeViews=false leaves
    # database_source_state empty. Official still calls deleteStale;
    # the server no-ops because allowEmptySeenFqns defaults to false.
    # Product skips the call client-side and must not set the flag.
    source = _source(include_tables_enabled=False, include_views=False)
    assert "table" in enabled_reconcile_kinds(source)
    client = FakeClient()
    skipped: list[str] = []
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=_seen(schema={"svc.db.public"}),
        enabled_kinds={"table"},
        skipped=skipped,
    )
    assert results == []
    assert client.calls == []
    assert skipped == ["table"]


def test_reconcile_stale_schemas_use_official_per_database_scope() -> None:
    # Official mark_schemas_as_deleted calls deleteStale once per
    # walked database, not once for the whole databaseService, and
    # passes the full schema_entity_source_state.
    client = FakeClient()
    seen = _seen(
        schema={"svc.db1.public", "svc.db2.sales"},
        database={"svc.db1", "svc.db2"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"schema"},
    )
    assert [item["path"] for item in results] == [
        "/v1/databaseSchemas",
        "/v1/databaseSchemas",
    ]
    calls = sorted(client.calls, key=lambda c: c["scope_fqn"])
    assert [c["scope_entity_type"] for c in calls] == ["database", "database"]
    assert [c["scope_fqn"] for c in calls] == ["svc.db1", "svc.db2"]
    full_seen = ["svc.db1.public", "svc.db2.sales"]
    assert calls[0]["seen_fqns"] == full_seen
    assert calls[1]["seen_fqns"] == full_seen
    for call in calls:
        assert "allow_empty_seen_fqns" not in call
        assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_soft_deletes_schemas_filtered_out_by_include_exclude() -> None:
    # Official mark_schemas_as_deleted runs when schemaFilterPattern
    # is set. Only listed schemas enter the seen set; filtered-out
    # names are stale inside each listed database when the kind-level
    # set is non-empty.
    source = _source(mark_deleted_schemas=True, include_schemas=["^public$"])
    assert "schema" in enabled_reconcile_kinds(source)
    client = FakeClient()
    seen = _seen(
        schema={"svc.db.public"},
        database={"svc.db"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"schema"},
    )
    assert [item["path"] for item in results] == ["/v1/databaseSchemas"]
    call = client.calls[0]
    assert call["scope_entity_type"] == "database"
    assert call["scope_fqn"] == "svc.db"
    assert call["seen_fqns"] == ["svc.db.public"]
    assert "svc.db.archive" not in call["seen_fqns"]
    assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_soft_deletes_emptied_database_schemas_when_siblings_have_schemas() -> None:
    # Official mark_schemas_as_deleted still runs for a walked
    # database that listed zero schemas this run. Sibling databases
    # keep the kind-level seen set non-empty, so leftover schemas in
    # the emptied database are soft-deleted.
    client = FakeClient()
    seen = _seen(
        schema={"svc.db_keep.public"},
        database={"svc.db_empty", "svc.db_keep"},
    )
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"schema"},
    )
    assert [item["path"] for item in results] == [
        "/v1/databaseSchemas",
        "/v1/databaseSchemas",
    ]
    calls = sorted(client.calls, key=lambda c: c["scope_fqn"])
    assert [c["scope_fqn"] for c in calls] == ["svc.db_empty", "svc.db_keep"]
    assert [c["scope_entity_type"] for c in calls] == ["database", "database"]
    full_seen = ["svc.db_keep.public"]
    assert calls[0]["seen_fqns"] == full_seen
    assert calls[1]["seen_fqns"] == full_seen
    for call in calls:
        assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_empty_schema_listing_is_noop() -> None:
    # Official still calls deleteStale with an empty schema source
    # state; the server no-ops because allowEmptySeenFqns defaults to
    # false. Product skips the call client-side and must not set the
    # flag. A listed database with no schemas, and no sibling schemas
    # either, is this empty kind-level case.
    client = FakeClient()
    skipped: list[str] = []
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=_seen(database={"svc.db"}),
        enabled_kinds={"schema"},
        skipped=skipped,
    )
    assert results == []
    assert client.calls == []
    assert skipped == ["schema"]


def test_reconcile_stale_databases_stay_service_scoped_when_filters_set() -> None:
    # Official mark_databases_as_deleted is service-scoped and still
    # runs when databaseFilterPattern is set. Only listed databases
    # enter seenFqns.
    source = _source(mark_deleted_databases=True, include_databases=["^db_keep$"])
    assert "database" in enabled_reconcile_kinds(source)
    client = FakeClient()
    seen = _seen(database={"svc.db_keep"})
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=seen,
        enabled_kinds={"database"},
    )
    assert [item["path"] for item in results] == ["/v1/databases"]
    assert len(client.calls) == 1
    call = client.calls[0]
    assert call["scope_entity_type"] == "databaseService"
    assert call["scope_fqn"] == "svc"
    assert call["seen_fqns"] == ["svc.db_keep"]
    assert "svc.db_other" not in call["seen_fqns"]
    assert "allowEmptySeenFqns" not in call


def test_reconcile_stale_empty_database_listing_is_noop() -> None:
    client = FakeClient()
    skipped: list[str] = []
    results = reconcile_stale(
        client,
        scope_fqn="svc",
        scope_entity_type="databaseService",
        seen=_seen(schema={"svc.db.public"}),
        enabled_kinds={"database"},
        skipped=skipped,
    )
    # A schema record does not fill the database kind seen set.
    assert results == []
    assert client.calls == []
    assert skipped == ["database"]
