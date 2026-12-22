# The server owns Dashboard to Chart lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata backend maintainers
- **Guard:** `DashboardChartLineageIT`, `DashboardChartLineageBackfillMigrationIT`
- **Related:** [#38698](https://github.com/open-metadata/OpenMetadata/issues/38698), [#34985](https://github.com/open-metadata/OpenMetadata/pull/34985), [#38914](https://github.com/open-metadata/OpenMetadata/pull/38914), ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order

## Context

2.1 added a stage to dashboard ingestion that drew one Dashboard to Chart lineage edge for every chart
the server holds under a dashboard. For each dashboard it read the charts back and wrote each edge
with its own lineage request, which made dashboard ingestion much slower. The server already stores
the same set as the `Dashboard HAS Chart` relationship, so ingestion was copying server data back to
the server. Dashboards created through the API never got the edges at all, and an edge stayed after
its chart left the dashboard.

## Decision

The server keeps one Dashboard to Chart lineage edge for every chart a dashboard holds, and
ingestion no longer draws them.

- **Source.** The edges carry the `DashboardChartLineage` source. An `overrideLineage` run deletes
  the `DashboardLineage` edges into a chart before writing its own, and the server only redraws an
  edge when the dashboard's charts change, so a shared source would lose the edge for good.
- **When.** A dashboard's edges are reconciled when it is created (single or bulk) and when its
  charts change through an update or a CSV import. The reconcile reads the charts from the
  database and adds the missing edges, then reads them again and removes its own edges to charts
  the dashboard no longer holds, so the last of two racing saves decides the edges.
- **Other writers.** An existing edge between the dashboard and the chart with any other source is
  neither replaced nor removed.
- **Authorization.** The edges follow the dashboard's chart membership, which the dashboard write
  already authorized, so the server writes them without a separate lineage permission check.
- **Ordering.** The edges are written after the dashboard's transaction commits, each as its own
  lineage write, because a lineage write takes its guard locks first in its own transaction. The
  dashboard save and its edges are therefore not atomic.
- **Existing data.** The 2.1.2 migration adds the missing edges and moves the edges the 2.1 stage
  wrote, which carry only the `DashboardLineage` source, to the new source.

## Consequences

Dashboard ingestion makes no lineage calls for these edges, and every client gets them. A re-save
with unchanged charts writes nothing. Creating a dashboard with many charts costs one lineage write
per chart on the server, after the request's transaction. If that write fails, the edge stays
missing until the dashboard's charts change again. The migration writes database rows only, so the
lineage views show the new edges after a reindex. The reference to the ingestion stage in
ADR:2026-11-25-direct-chart-lineage-is-a-dashboard-pipeline-option now means the server's edges,
which the option still does not affect.
