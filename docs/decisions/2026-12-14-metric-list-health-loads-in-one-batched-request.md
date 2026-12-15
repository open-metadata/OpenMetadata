# Metric list health loads in one batched request

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Anuj Kumar Yadav, Sonika
- **Guard:** `MetricResourceIT#get_metricObservabilitySummaries_scoresEachMetricFromItsUpstreamTables`, `MetricResourceTest#parseSummaryIdsTrimsDeduplicatesAndRejectsBadInput`, `MetricObservabilityBuilderTest#buildSummariesLoadsTheUnionOfUpstreamTablesInBoundedChunks`, `MetricObservabilityBuilderTest#withinTableBudgetAdmitsMetricsInOrderWhileTheirTablesFit`, `MetricObservabilityBuilderTest#buildSummariesPropagatesAnUnexpectedFailureSoTheCallerCanRetry`, `useMetricObservabilitySummaries.test.tsx`
- **Related:** #40583, Sentry COLLATE-FRONTEND-2T

## Context
The metrics list rendered a health cell per row, and each cell called
`GET /api/v1/metrics/{id}/observability`. A page view sent one request per visible row, each
computing the full rollup (linked assets, permission checks, tests, results, incidents) when the
list reads only `health` and `score`. Sentry flagged it as an N+1 API call. No existing endpoint
returned health for several metrics and the metric search document carries no health, so the UI
could not avoid the per-row calls on its own.

## Decision
- List views read health from `GET /api/v1/metrics/observability/summary?ids=<id>,<id>,...`.
  It returns `[{ metric, health, score, reasonCode, rollupReason, evaluatedAt }]`, computed live
  with the same rules as the single-metric rollup. One query finds, for every requested metric,
  the linked tables it reads from (APPLIED_TO and UPSTREAM, deleted tables skipped). Downstream
  assets are never loaded, so a metric used by many dashboards still gets a health.
- A metric with no upstream table needs one more answer, whether it has linked assets at all, to
  tell `NoLinkedAssets` from `NoUpstreamTables`. A metric has linked assets when at least one
  non-deleted asset is linked to it (soft-deleting an asset leaves its relationship row). Links
  are read 100 per metric per round, for all such metrics in one query, and a metric stops being
  read at its first live asset. After 10 rounds (the detail rollup's 1,000-link limit) a metric
  still unresolved counts as linked; its health is `Unknown` either way.
  Test data for the union of those tables is loaded in chunks of at most 1,000 tables, so one
  request never binds more parameters than one metric's rollup does. A summary
  carries no detail rows, so its reason code is never `PartialDetails`.
- One request accepts at most **100** ids, the same cap as `GET /glossaryTerms/byIds`; a larger
  list, or an invalid UUID, is a 400. The UI caches health per metric id and sends every id that
  is not cached yet, in batches of 100, so loading more rows or expanding a tree node fetches only
  the new rows.
- Ids that are missing, deleted or not visible to the caller (`VIEW_BASIC`) are omitted, so the
  response can be shorter than the input. One request loads test data for at most **5,000**
  upstream tables; metrics are admitted in request order while their tables fit, and a metric
  that does not fit comes back `Unavailable`. Any other failure is a 5xx, so the list shows Retry
  instead of a page of `Unknown`.
- The list has no per-metric linked-asset limit. The detail rollup keeps its 1,000-linked-asset
  limit, because it loads every linked asset with its details. So a metric with more than 1,000
  linked assets (typically many downstream dashboards) has a health in the list and is
  `Unavailable` on the detail page. The score itself never differs: both count the same upstream
  tests. Showing `Unknown` in the list for those metrics would hide a health the server can
  compute cheaply.
- The detail page keeps `GET /metrics/{id}/observability` for the full rollup.

## Consequences
Health is always current because nothing is stored, and both the flat list and the tree view use
the same call with their row ids. Health cannot be sorted or filtered on. Storing health on the
metric search document would allow that, but every test result, test case change and asset or
lineage change would then have to re-index the affected metrics, and a missed path would leave the
list disagreeing with the detail page. Revisit if sorting or filtering by health is needed.
