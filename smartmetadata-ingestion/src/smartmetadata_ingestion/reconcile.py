# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Stale-entity reconcile via Apache DELETE .../deleteStale."""

from __future__ import annotations

import logging
from collections.abc import Collection
from typing import Any

from smartmetadata_ingestion.client.rest import (
    CHARTS_PATH,
    CONTAINERS_PATH,
    DASHBOARDS_PATH,
    DATABASES_PATH,
    PIPELINES_PATH,
    SCHEMAS_PATH,
    STORED_PROCEDURES_PATH,
    TABLES_PATH,
    TOPICS_PATH,
    RestClient,
)
from smartmetadata_ingestion.errors import WorkflowExecutionError
from smartmetadata_ingestion.fqn import parent_fqn
from smartmetadata_ingestion.topology import SeenSet

logger = logging.getLogger(__name__)

# Source type -> service family. The usage/lineage suffixed source types
# strip to their base type: reconcile only ever runs for metadata
# workflows, but a YAML config may pair reconcileStale with any type.
_MESSAGING_SOURCE_TYPES = frozenset({"kafka", "redpanda"})
_DASHBOARD_SOURCE_TYPES = frozenset({"superset", "metabase"})
_STORAGE_SOURCE_TYPES = frozenset({"s3"})
_PIPELINE_SOURCE_TYPES = frozenset({"prefect", "dagster"})

_SUFFIXES = ("-usage", "-lineage")


def _base_source_type(source_type: str) -> str:
    """The connector type without a usage/lineage suffix, normalized."""
    base = str(source_type or "").strip().lower()
    for suffix in _SUFFIXES:
        if base.endswith(suffix):
            base = base[: -len(suffix)]
            break
    return base


def service_family_for_source_type(source_type: str) -> str:
    """The reconcile scope entity type for a source type.

    Database is the default family: every database connector, the
    static fixture, and any future database type reconcile as a
    databaseService scope.
    """
    base = _base_source_type(source_type)
    if base in _MESSAGING_SOURCE_TYPES:
        return "messagingService"
    if base in _DASHBOARD_SOURCE_TYPES:
        return "dashboardService"
    if base in _STORAGE_SOURCE_TYPES:
        return "storageService"
    if base in _PIPELINE_SOURCE_TYPES:
        return "pipelineService"
    return "databaseService"


# Hierarchy level -> (include-list attribute, exclude-list attribute) on
# SourceConfig. Official mark_tables / mark_stored_procedures /
# mark_schemas / mark_databases do not skip when a pattern narrows
# the listing: filtered-out names are simply absent from the seen
# set and are soft-deleted when the kind-level set is non-empty.
# Topic / chart / dashboard / container / pipeline kinds still use
# these patterns as a listing-completeness gate (outside this
# database-family alignment).
_LEVEL_PATTERNS: dict[str, tuple[str, str]] = {
    "table": ("include_tables", "exclude_tables"),
    "schema": ("include_schemas", "exclude_schemas"),
    "database": ("include_databases", "exclude_databases"),
    "storedProcedure": ("include_stored_procedures", "exclude_stored_procedures"),
    "topic": ("include_topics", "exclude_topics"),
    "chart": ("include_charts", "exclude_charts"),
    "dashboard": ("include_dashboards", "exclude_dashboards"),
    "container": ("include_containers", "exclude_containers"),
    "pipeline": ("include_pipelines", "exclude_pipelines"),
}

# Official markDeleted scopes for the database family:
# table / storedProcedure -> one deleteStale per filtered-in databaseSchema
# schema -> one deleteStale per walked database
# database -> one service-scoped deleteStale
_PER_SCHEMA_KINDS = frozenset({"table", "storedProcedure"})
_PER_DATABASE_KINDS = frozenset({"schema"})
_DATABASE_FAMILY_KINDS = _PER_SCHEMA_KINDS | _PER_DATABASE_KINDS | frozenset({"database"})


def _level_narrowing(source: Any, level: str) -> str | None:
    """Why a non-database-family kind's listing is partial, or `None`.

    An include or exclude pattern on that kind narrows it. Database-family
    kinds do not call this: official mark_* has no listing-completeness
    gate. `SourceConfig.exclude_schemas` defaults to an empty list.
    """
    include_attr, exclude_attr = _LEVEL_PATTERNS[level]
    if getattr(source, include_attr, None):
        return "include pattern"
    excludes = list(getattr(source, exclude_attr, None) or [])
    if excludes:
        return "exclude pattern"
    return None


def enabled_reconcile_kinds(source: Any, *, skipped: list[str] | None = None) -> frozenset[str]:
    """The kinds this run may reconcile when the official `markDeleted*` flag is on.

    Table, storedProcedure, schema, and database follow official
    `mark_tables_as_deleted` / `mark_stored_procedures_as_deleted` /
    `mark_schemas_as_deleted` / `mark_databases_as_deleted`: those
    functions run whenever their flag is true. Official listing already
    omits names that fail the corresponding filter pattern (and tables,
    views, or procedures excluded by `includeTables` / `includeViews`
    / `includeStoredProcedures`). Only listed names enter the official
    source state. Official still calls `deleteStale` with that
    (possibly partial) seen set, so a filtered-out table, view,
    procedure, schema, or database is soft-deleted when the kind-level
    seen set is non-empty. This gate must not invent a skip for those
    own-level patterns, inclusion toggles, ancestor patterns, connection
    scope, or single-database connectors.

    `reconcile_stale` issues official-scoped calls:

    - table / storedProcedure: one `deleteStale` per listed
      `databaseSchema` (including a schema with zero children this
      run), full kind-level seen set.
    - schema: one `deleteStale` per listed `database` (including a
      database with zero schemas this run), full kind-level schema seen
      set, matching official `params={"database": database_fqn}`.
    - database: one service-scoped `deleteStale`, matching official
      `mark_databases_as_deleted`.

    An empty kind-level seen set is still a no-op in `reconcile_stale`
    (official server `allowEmptySeenFqns` defaults to false and is
    never set).

    Topic / chart / dashboard / container / pipeline kinds still require
    a complete own-level listing. Flag-on kinds excluded by that gate
    are appended to `skipped` when provided (one entry per kind) so
    the workflow can count them as sink-step warnings (C-11/B-4); kinds
    whose flag is off are never reported — reconcile was never
    requested for them.

    Remainder: connectors also hardcode system exclusions (MySQL-family
    schemas, Doris/MSSQL system schemas, system databases/catalogs on
    Snowflake, MSSQL, the Postgres family, and Databricks). Those
    names are treated as non-catalogable. Because table/procedure
    reconcile is per listed schema, an entity under a never-listed
    system schema is left untouched, matching official per-schema
    `delete_entity_from_source`. Schema reconcile is per listed
    database, so a schema under a never-listed database is likewise
    left untouched.
    ADR:2026-11-14-agent-capability-batch1
    """
    # Kind -> (flag attribute, suppressing-toggle attributes that must
    # all be true). Official database-family mark_* functions have no
    # inclusion-toggle skip, so those toggles stay empty. Own-level
    # patterns for non-database-family kinds live in _LEVEL_PATTERNS.
    completeness: dict[str, tuple[str, tuple[str, ...]]] = {
        "table": ("mark_deleted_tables", ()),
        "schema": ("mark_deleted_schemas", ()),
        "database": ("mark_deleted_databases", ()),
        "storedProcedure": ("mark_deleted_stored_procedures", ()),
        "topic": ("mark_deleted_topics", ()),
        "chart": ("mark_deleted_charts", ()),
        "dashboard": ("mark_deleted_dashboards", ()),
        "container": ("mark_deleted_containers", ()),
        "pipeline": ("mark_deleted_pipelines", ()),
    }
    enabled: set[str] = set()
    for kind, (flag, toggles) in completeness.items():
        if not bool(getattr(source, flag, False)):
            continue
        if any(not bool(getattr(source, toggle, True)) for toggle in toggles):
            logger.info(
                "reconcile skipped for %s: listing suppressed by an inclusion toggle",
                kind,
            )
            if skipped is not None:
                skipped.append(kind)
            continue
        # Official database-family mark_* do not skip when the listing
        # is filtered or connection-narrowed. Other families stay gated
        # when their own-level listing is partial.
        if kind not in _DATABASE_FAMILY_KINDS:
            reason = _level_narrowing(source, kind)
            if reason is not None:
                logger.info(
                    "reconcile skipped for %s: listing narrowed by %s on %s",
                    kind,
                    reason,
                    kind,
                )
                if skipped is not None:
                    skipped.append(kind)
                continue
        enabled.add(kind)
    return frozenset(enabled)


# child entity path -> (kind, scope entity type for service-level reconcile)
_RECONCILE_TARGETS: list[tuple[str, str, str]] = [
    (TABLES_PATH, "table", "databaseService"),
    (SCHEMAS_PATH, "schema", "databaseService"),
    (DATABASES_PATH, "database", "databaseService"),
    (STORED_PROCEDURES_PATH, "storedProcedure", "databaseService"),
    (TOPICS_PATH, "topic", "messagingService"),
    (CHARTS_PATH, "chart", "dashboardService"),
    (DASHBOARDS_PATH, "dashboard", "dashboardService"),
    (CONTAINERS_PATH, "container", "storageService"),
    (PIPELINES_PATH, "pipeline", "pipelineService"),
]

def _failed_stale_entries(payload: Any) -> list[Any]:
    """Per-entity failures in a ``deleteStale`` response body.

    The server answers HTTP 200 with a ``BulkOperationResult`` whose
    ``failedRequest`` list carries each delete that failed (the batch
    continues past failures), following the same shape the bulk sink
    inspects in ``_record_flush_response``. A body without that list
    carries no per-entity failure evidence: the server always returns
    the result object, so only its ``failedRequest`` entries decide.
    """
    if not isinstance(payload, dict):
        return []
    failed = payload.get("failedRequest")
    return list(failed) if isinstance(failed, list) else []


def _summarize_failed_entries(failed: list[Any], *, limit: int = 3) -> str:
    """The first few failed entries as ``request: message`` text."""
    parts: list[str] = []
    for entry in failed[:limit]:
        if isinstance(entry, dict):
            request = entry.get("request")
            message = entry.get("message") or str(entry)
            parts.append(f"{request}: {message}" if request else str(message))
        else:
            parts.append(str(entry))
    if len(failed) > limit:
        parts.append(f"and {len(failed) - limit} more")
    return "; ".join(parts)


def _listed_schema_scopes(seen: SeenSet, kind: str) -> list[str]:
    """Official filtered-in schemas for one per-schema delete kind.

    Official ``mark_tables_as_deleted`` / ``mark_stored_procedures_as_deleted``
    iterate ``_get_filtered_schema_names``, including a schema that listed
    zero children this run. Product metadata yields a ``SchemaRecord`` for
    every selected schema before listing children, so ``seen.fqns("schema")``
    is that set. Parents of seen children are unioned in so a missing schema
    record cannot drop a schema that still has children of ``kind``.
    """
    scopes: set[str] = set(seen.fqns("schema"))
    for fqn in seen.fqns(kind):
        try:
            scopes.add(parent_fqn(fqn))
        except ValueError:
            logger.warning(
                "reconcile skipped %s FQN with no parent schema: %r",
                kind,
                fqn,
            )
    return sorted(scopes)


def _listed_database_scopes(seen: SeenSet) -> list[str]:
    """Official walked databases for per-database schema deleteStale.

    Official ``mark_schemas_as_deleted`` runs once per walked database,
    including a database that listed zero schemas this run. Product
    metadata yields a ``DatabaseRecord`` for every selected database
    before listing schemas, so ``seen.fqns("database")`` is that set.
    Parents of seen schemas are unioned in so a missing database
    record cannot drop a database that still has schemas.
    """
    scopes: set[str] = set(seen.fqns("database"))
    for fqn in seen.fqns("schema"):
        try:
            scopes.add(parent_fqn(fqn))
        except ValueError:
            logger.warning(
                "reconcile skipped schema FQN with no parent database: %r",
                fqn,
            )
    return sorted(scopes)


def _call_delete_stale(
    client: RestClient,
    *,
    path: str,
    kind: str,
    scope_fqn: str,
    scope_entity_type: str,
    seen_fqns: list[str],
    dry_run: bool,
    results: list[dict[str, Any]],
    failures: list[str],
) -> None:
    try:
        payload = client.delete_stale(
            path,
            scope_fqn=scope_fqn,
            scope_entity_type=scope_entity_type,
            seen_fqns=seen_fqns,
            dry_run=dry_run,
            hard_delete=False,
            recursive=True,
        )
    except Exception as exc:
        failures.append(f"{kind}: {exc}")
        logger.warning(
            "reconcile deleteStale failed path=%s scope=%s: %s",
            path,
            scope_fqn,
            exc,
        )
        return
    failed = _failed_stale_entries(payload)
    if failed:
        failures.append(
            f"{kind}: deleteStale reported {len(failed)} failed "
            f"request(s): {_summarize_failed_entries(failed)}"
        )
        logger.warning(
            "reconcile deleteStale partial failure path=%s scope=%s failed=%s",
            path,
            scope_fqn,
            len(failed),
        )
        return
    results.append({"path": path, "kind": kind, "result": payload})
    logger.info(
        "reconcile deleteStale path=%s scope=%s entityType=%s seen=%s dryRun=%s",
        path,
        scope_fqn,
        scope_entity_type,
        len(seen_fqns),
        dry_run,
    )


def reconcile_stale(
    client: RestClient,
    *,
    scope_fqn: str,
    scope_entity_type: str,
    seen: SeenSet,
    enabled_kinds: Collection[str],
    dry_run: bool = False,
    skipped: list[str] | None = None,
) -> list[dict[str, Any]]:
    """Soft-delete entities in scope that were not seen this run.

    Table and storedProcedure kinds, when the workflow scope is a
    databaseService, use official per-schema deleteStale
    (``scopeEntityType=databaseSchema``, one call per listed schema,
    including a schema with zero children this run). Schema kinds use
    official per-database deleteStale (``scopeEntityType=database``,
    one call per listed database, including a database with zero
    schemas this run). Each of those calls sends the full kind-level
    seen set, matching official ``database_source_state`` /
    ``stored_procedure_source_state`` / ``schema_entity_source_state``.
    Database and other families keep one service-scoped call. A kind with no seen
    FQNs is never reconciled — an empty listing cannot be told apart
    from a listing that never ran, and the server's
    ``allowEmptySeenFqns`` default (false) is the backstop, never set
    here (an empty seen set would otherwise no-op at the server, and
    must not be widened with ``allowEmptySeenFqns=true``). Empty-listing
    skips are
    appended to ``skipped`` when provided (one entry per kind) so the
    workflow can count them as sink-step warnings (C-11/B-4). Every
    eligible kind is attempted even when an earlier one fails; any
    failure raises after the loop, failing the run — a partially
    reconciled run must never report success. A 200 response is not
    success by itself: per-entity failures ride in the body's
    ``failedRequest`` list, and any entry there fails the run exactly
    like an HTTP-level failure.
    ADR:2026-11-14-agent-capability-batch1
    """
    enabled = set(enabled_kinds)
    results: list[dict[str, Any]] = []
    failures: list[str] = []
    for path, kind, expected_scope in _RECONCILE_TARGETS:
        if expected_scope != scope_entity_type or kind not in enabled:
            continue
        if kind in _PER_SCHEMA_KINDS and scope_entity_type == "databaseService":
            parent_fqns = _listed_schema_scopes(seen, kind)
            seen_fqns = seen.fqns(kind)
            if not seen_fqns:
                logger.info(
                    "reconcile skipped path=%s scope=%s: empty listing (no %s seen)",
                    path,
                    scope_fqn,
                    kind,
                )
                if skipped is not None:
                    skipped.append(kind)
                continue
            for parent_scope in parent_fqns:
                _call_delete_stale(
                    client,
                    path=path,
                    kind=kind,
                    scope_fqn=parent_scope,
                    scope_entity_type="databaseSchema",
                    seen_fqns=seen_fqns,
                    dry_run=dry_run,
                    results=results,
                    failures=failures,
                )
            continue
        if kind in _PER_DATABASE_KINDS and scope_entity_type == "databaseService":
            parent_fqns = _listed_database_scopes(seen)
            seen_fqns = seen.fqns(kind)
            # Official still *calls* delete with an empty source state, but
            # the server no-ops because allowEmptySeenFqns defaults to false.
            # Skip that empty-kind case client-side (same deletion outcome).
            # When the kind-level seen set is non-empty, also iterate
            # databases that listed zero schemas this run.
            if not seen_fqns:
                logger.info(
                    "reconcile skipped path=%s scope=%s: empty listing (no %s seen)",
                    path,
                    scope_fqn,
                    kind,
                )
                if skipped is not None:
                    skipped.append(kind)
                continue
            for database_fqn in parent_fqns:
                _call_delete_stale(
                    client,
                    path=path,
                    kind=kind,
                    scope_fqn=database_fqn,
                    scope_entity_type="database",
                    seen_fqns=seen_fqns,
                    dry_run=dry_run,
                    results=results,
                    failures=failures,
                )
            continue
        seen_fqns = seen.fqns(kind)
        if not seen_fqns:
            logger.info(
                "reconcile skipped path=%s scope=%s: empty listing (no %s seen)",
                path,
                scope_fqn,
                kind,
            )
            if skipped is not None:
                skipped.append(kind)
            continue
        _call_delete_stale(
            client,
            path=path,
            kind=kind,
            scope_fqn=scope_fqn,
            scope_entity_type=scope_entity_type,
            seen_fqns=seen_fqns,
            dry_run=dry_run,
            results=results,
            failures=failures,
        )
    if failures:
        raise WorkflowExecutionError(
            "stale reconcile failed for " + "; ".join(failures)
        )
    return results
