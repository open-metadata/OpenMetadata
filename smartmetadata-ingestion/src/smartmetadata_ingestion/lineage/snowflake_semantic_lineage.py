# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Semantic view lineage for the Snowflake lineage workflow.

A Snowflake semantic view is backed by one or more base tables (exposed
via ``INFORMATION_SCHEMA.SEMANTIC_TABLES``) and its dimensions/facts/
metrics are defined by expressions over those base tables' columns (via
``INFORMATION_SCHEMA.SEMANTIC_{DIMENSIONS,FACTS,METRICS}``). This module
turns that catalog metadata into table- and column-level lineage from
each base table into the semantic view, plus one view -> Metric edge per
resolvable metric.

Behavior follows the pin (``a3012259ca``,
``snowflake/semantic_view_lineage.py`` + ``database/semantic_metric_lineage.py``):
per-database batch queries, intra-view reference resolution, one
AddLineageRequest-equivalent per (base table -> view) edge carrying only
the column pairs that resolve on both entities, per-database/per-view
failures logged and skipped. No pin code is copied.

Opt-in behind the same ``includeSemanticViews`` connection flag that
gates metadata discovery, and behind view-lineage processing: on a
non-Enterprise account the SEMANTIC_* catalog views do not exist, so
the extractor must never issue its queries there.
"""

from __future__ import annotations

import logging
from collections import OrderedDict
from collections.abc import Callable, Iterable

from smartmetadata_ingestion.connectors.select import is_selected
from smartmetadata_ingestion.connectors.snowflake import quote_snowflake_ident
from smartmetadata_ingestion.connectors.snowflake_semantic import (
    BaseTable,
    SemanticKey,
    ViewKey,
    build_metric_name,
    extract_column_refs,
    lookup_base_table,
    match_semantic_name,
    resolve_base_columns,
)
from smartmetadata_ingestion.fqn import build_fqn, quote_name
from smartmetadata_ingestion.records import (
    ColumnLineage,
    LineageEndpoint,
    LineageRecord,
)

logger = logging.getLogger(__name__)

# Bounded per-run lookup cache: a run resolves each table/metric FQN at
# most once, but the cache must not grow with the catalog.
_RESOLVE_CACHE_MAX = 1000

# A (source column name, view column name) pair proposed by the resolver.
ColumnPair = tuple[str, str]


def _quote_db(database: str) -> str:
    """Escape a database identifier for interpolation into a double-quoted
    ``"<db>".information_schema...`` prefix."""
    return quote_snowflake_ident(database)


class SnowflakeSemanticViewLineage:
    """Builds lineage from Snowflake semantic views to their base tables.

    Queries the database-qualified INFORMATION_SCHEMA semantic catalog
    views, resolves the catalog entities via the injected resolvers
    (which are expected to be cached), and yields one LineageRecord per
    (base table -> semantic view) edge carrying the resolvable column
    lineage, plus one view -> Metric edge per resolvable metric.
    """

    def __init__(
        self,
        service_name: str,
        connect: Callable[[], object],
        *,
        include_databases: Iterable[str] = (),
        exclude_databases: Iterable[str] = (),
        configured_database: str | None = None,
        resolve_table_by_fqn: Callable[[str], dict | None],
        resolve_metric_by_name: Callable[[str], dict | None],
    ) -> None:
        self.service_name = service_name
        self._connect = connect
        self._include_databases = list(include_databases)
        self._exclude_databases = list(exclude_databases)
        self.configured_database = configured_database
        self.resolve_table_by_fqn = resolve_table_by_fqn
        self.resolve_metric_by_name = resolve_metric_by_name
        self._connection = None

    def iter_lineage(self) -> Iterable[LineageRecord]:
        """Yield semantic view lineage across every allowed database."""
        try:
            for database in self._get_databases():
                try:
                    yield from self._iter_database_lineage(database)
                except Exception as exc:
                    logger.warning(
                        "failed to extract semantic view lineage for database [%s]: %s",
                        database,
                        exc,
                    )
        finally:
            self._close()

    def _get_databases(self) -> list[str]:
        """Databases to scan for semantic views.

        When the service connection pins a database, that is the only one
        in scope, so the account-wide SHOW DATABASES sweep is skipped
        entirely. Without that short-circuit the semantic catalog queries
        would run against every database in the account, including ones
        this service never ingested.
        """
        if self.configured_database:
            return [self.configured_database]
        databases = []
        try:
            for row in self._run(
                "SELECT DATABASE_NAME FROM INFORMATION_SCHEMA.DATABASES "
                "ORDER BY DATABASE_NAME"
            ):
                database = row[0]
                if is_selected(
                    database,
                    include=self._include_databases,
                    exclude=self._exclude_databases,
                ):
                    databases.append(database)
            logger.info(
                "semantic view lineage will scan %d database(s)", len(databases)
            )
        except Exception as exc:
            logger.warning(
                "failed to list databases for semantic view lineage: %s", exc
            )
        return databases

    def _iter_database_lineage(self, database: str) -> Iterable[LineageRecord]:
        table_maps = self._fetch_table_maps(database)
        columns_by_view = self._fetch_columns(database)
        metrics_by_view = self._fetch_view_metrics(database)
        for view_key in set(table_maps) | set(columns_by_view) | set(metrics_by_view):
            schema, view = view_key
            try:
                yield from self._build_view_lineage(
                    database,
                    schema,
                    view,
                    table_maps.get(view_key, {}),
                    columns_by_view.get(view_key, {}),
                )
                view_entity = self.resolve_table_by_fqn(
                    build_fqn(self.service_name, database, schema, view)
                )
                if view_entity is not None:
                    yield from self._build_view_metric_edges(
                        database,
                        schema,
                        view,
                        view_entity,
                        metrics_by_view.get(view_key, []),
                    )
            except Exception as exc:
                logger.warning(
                    "failed semantic view lineage for [%s.%s.%s]: %s",
                    database,
                    schema,
                    view,
                    exc,
                )

    def _fetch_table_maps(self, database: str) -> dict[ViewKey, dict[str, BaseTable]]:
        """{(schema, view): {logical_table_name: (base_catalog, base_schema, base_table)}}"""
        table_maps: dict[ViewKey, dict[str, BaseTable]] = {}
        query = (
            "SELECT SEMANTIC_VIEW_SCHEMA, SEMANTIC_VIEW_NAME, NAME, "
            "BASE_TABLE_CATALOG, BASE_TABLE_SCHEMA, BASE_TABLE_NAME "
            f"FROM {_quote_db(database)}.information_schema.semantic_tables"
        )
        for row in self._run(query):
            schema, view, logical_name, base_catalog, base_schema, base_table = (
                row[0],
                row[1],
                row[2],
                row[3],
                row[4],
                row[5],
            )
            table_maps.setdefault((schema, view), {})[logical_name] = (
                base_catalog,
                base_schema,
                base_table,
            )
        return table_maps

    def _fetch_columns(
        self, database: str
    ) -> dict[ViewKey, dict[SemanticKey, dict]]:
        """{(schema, view): {(logical_table, name): {"expression": ...}}}

        Keyed by ``(TABLE_NAME, NAME)`` rather than ``NAME``: Snowflake
        scopes a semantic object's name to its logical table, so one view
        may define both ``orders.status`` and ``returns.status``.
        Collapsing them onto one entry resolved the second through the
        first's expression, silently attributing its column lineage to
        the wrong base table.
        """
        columns_by_view: dict[ViewKey, dict[SemanticKey, dict]] = {}
        for catalog_view in ("semantic_dimensions", "semantic_facts"):
            query = (
                "SELECT SEMANTIC_VIEW_SCHEMA, SEMANTIC_VIEW_NAME, TABLE_NAME, "
                "NAME, EXPRESSION "
                f"FROM {_quote_db(database)}.information_schema.{catalog_view}"
            )
            for row in self._run(query):
                schema, view, logical_table, name, expression = (
                    row[0],
                    row[1],
                    row[2],
                    row[3],
                    row[4],
                )
                columns = columns_by_view.setdefault((schema, view), {})
                columns.setdefault(
                    (logical_table, name),
                    {"logical_table": logical_table, "expression": expression},
                )
        return columns_by_view

    def _fetch_view_metrics(self, database: str) -> dict[ViewKey, list[SemanticKey]]:
        """{(schema, view): [(logical_table, metric_name), ...]} for the database.

        The logical table is part of the metric's identity and feeds
        ``build_metric_name``; dropping it here would make this pass look
        up a name the metadata pass never wrote.
        """
        metrics_by_view: dict[ViewKey, list[SemanticKey]] = {}
        query = (
            "SELECT SEMANTIC_VIEW_SCHEMA, SEMANTIC_VIEW_NAME, TABLE_NAME, "
            "NAME, EXPRESSION "
            f"FROM {_quote_db(database)}.information_schema.semantic_metrics"
        )
        for row in self._run(query):
            schema, view, logical_table, name = row[0], row[1], row[2], row[3]
            metrics_by_view.setdefault((schema, view), []).append(
                (logical_table, name)
            )
        return metrics_by_view

    def _build_view_metric_edges(
        self,
        database: str,
        schema: str,
        view: str,
        view_entity: dict,
        metrics: list[SemanticKey],
    ) -> Iterable[LineageRecord]:
        """Yield one ``semantic view -> Metric`` edge per resolvable metric."""
        view_fqn = str(view_entity.get("fullyQualifiedName") or "")
        if not view_fqn:
            return
        for logical_table, metric_name in metrics:
            name = build_metric_name(
                self.service_name, database, schema, view, logical_table, metric_name
            )
            metric = self.resolve_metric_by_name(name)
            if metric is not None:
                metric_fqn = str(metric.get("fullyQualifiedName") or metric.get("name") or name)
                yield LineageRecord(
                    from_entity=LineageEndpoint(type="table", fqn=view_fqn),
                    to_entity=LineageEndpoint(type="metric", fqn=metric_fqn),
                    source="ViewLineage",
                )

    def _build_view_lineage(
        self,
        database: str,
        schema: str,
        view: str,
        table_map: dict[str, BaseTable],
        columns: dict[SemanticKey, dict],
    ) -> Iterable[LineageRecord]:
        view_entity = self.resolve_table_by_fqn(
            build_fqn(self.service_name, database, schema, view)
        )
        if view_entity is None:
            return
        pairs_by_base = self._group_pairs_by_base_table(columns, table_map)
        for base_table in set(table_map.values()):
            pairs_by_base.setdefault(base_table, [])
        for base_table, pairs in pairs_by_base.items():
            request = self._build_edge(base_table, view_entity, pairs)
            if request is not None:
                yield request

    @staticmethod
    def _group_pairs_by_base_table(
        columns: dict[SemanticKey, dict],
        table_map: dict[str, BaseTable],
    ) -> dict[BaseTable, list[ColumnPair]]:
        """Map each base table to the (base_column, view_column) pairs feeding it.

        Resolution keys on ``(logical_table, name)``, but the pair's
        destination is the bare name: that is what the semantic view's
        Table entity calls the column, and ``_build_edge`` resolves it
        against that entity. Two same-named objects therefore land as two
        upstreams of the one column the server holds, instead of one of
        them being attributed to the other's base table.
        """
        pairs_by_base: dict[BaseTable, list[ColumnPair]] = {}
        for column_key in columns:
            view_column = column_key[1]
            for base_table, base_column in resolve_base_columns(
                column_key, columns, table_map
            ):
                pairs_by_base.setdefault(base_table, []).append(
                    (base_column, view_column)
                )
        return pairs_by_base

    def _build_edge(
        self,
        base_table: BaseTable,
        view_entity: dict,
        pairs: list[ColumnPair],
    ) -> LineageRecord | None:
        base_catalog, base_schema, base_name = base_table
        base_entity = self.resolve_table_by_fqn(
            build_fqn(self.service_name, base_catalog, base_schema, base_name)
        )
        if base_entity is None:
            return None
        view_fqn = str(view_entity.get("fullyQualifiedName") or "")
        base_fqn = str(base_entity.get("fullyQualifiedName") or "")
        if not view_fqn or not base_fqn:
            return None
        return LineageRecord(
            from_entity=LineageEndpoint(type="table", fqn=base_fqn),
            to_entity=LineageEndpoint(type="table", fqn=view_fqn),
            source="ViewLineage",
            columns_lineage=self._column_lineage(base_entity, view_entity, pairs),
        )

    @staticmethod
    def _column_lineage(
        from_entity: dict, to_entity: dict, pairs: list[ColumnPair]
    ) -> list[ColumnLineage]:
        """Turn ``(source column, view column)`` pairs into ColumnLineage entries.

        Grouped by destination column, because a semantic layer routinely
        derives one view column from several source columns. A pair whose
        either end does not resolve to a real column is dropped:
        connectors propose candidates parsed out of expressions, and
        resolution against the ingested entity is what separates a column
        reference from a function name or a literal.
        """
        from_columns = {
            str(column.get("name")).lower(): str(column.get("name"))
            for column in from_entity.get("columns") or []
            if column.get("name")
        }
        to_columns = {
            str(column.get("name")).lower(): str(column.get("name"))
            for column in to_entity.get("columns") or []
            if column.get("name")
        }
        from_fqn = str(from_entity.get("fullyQualifiedName") or "")
        to_fqn = str(to_entity.get("fullyQualifiedName") or "")
        grouped: dict[str, list[str]] = {}
        for source_column, view_column in pairs:
            source_name = from_columns.get(source_column.lower())
            target_name = to_columns.get(view_column.lower())
            if source_name is None or target_name is None:
                continue
            source = f"{from_fqn}.{quote_name(source_name)}"
            target = f"{to_fqn}.{quote_name(target_name)}"
            sources = grouped.setdefault(target, [])
            if source not in sources:
                sources.append(source)
        return [
            ColumnLineage(from_columns=sources, to_column=to_fqn)
            for to_fqn, sources in grouped.items()
        ]

    def _run(self, query: str) -> list[tuple]:
        """Execute a query on the shared connection and return all rows.

        Reuses one connection for the whole extraction. Opening a fresh
        connection per query costs a full auth handshake each time, and
        four catalog queries run per database.
        """
        rows = []
        if self._connect is not None:
            if self._connection is None:
                self._connection = self._connect()
            cursor = self._connection.cursor()
            try:
                cursor.execute(query)
                rows = list(cursor.fetchall())
            finally:
                cursor.close()
        return rows

    def _close(self) -> None:
        """Release the shared connection once the extraction is done."""
        if self._connection is not None:
            try:
                self._connection.close()
            except Exception as exc:
                logger.debug("failed to close semantic view lineage connection: %s", exc)
            self._connection = None


def bounded_resolver(
    lookup: Callable[[str], dict | None],
) -> Callable[[str], dict | None]:
    """Wrap a by-name lookup with a bounded per-run cache (hits and misses).

    A run resolves each table/metric name at most once; the cache is
    capped so it cannot grow with the catalog.
    """
    cache: OrderedDict[str, dict | None] = OrderedDict()

    def resolve(name: str) -> dict | None:
        if name in cache:
            cache.move_to_end(name)
            return cache[name]
        result = lookup(name)
        cache[name] = result
        while len(cache) > _RESOLVE_CACHE_MAX:
            cache.popitem(last=False)
        return result

    return resolve


# Re-exported for callers that resolve expressions without the extractor.
__all__ = [
    "SnowflakeSemanticViewLineage",
    "bounded_resolver",
    "extract_column_refs",
    "match_semantic_name",
    "lookup_base_table",
    "resolve_base_columns",
]
