# Metric list health loads in one batched request

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Anuj Kumar Yadav, Sonika
- **Guard:** `MetricResourceIT#get_metricObservabilitySummaries_scoresEachMetricFromItsUpstreamTables`, `MetricResourceTest#parseSummaryIdsTrimsDeduplicatesAndRejectsBadInput`, `useMetricObservabilitySummaries.test.tsx`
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
  with the same rules as the single-metric rollup, and loads test data for the union of the
  requested metrics' upstream tables once. Linked assets are still resolved per metric. A summary
  carries no detail rows, so its reason code is never `PartialDetails`.
- One request accepts at most **100** ids, the same cap as `GET /glossaryTerms/byIds`; a larger
  list, or an invalid UUID, is a 400. The UI splits longer lists into batches of 100.
- Ids that are missing, deleted or not visible to the caller (`VIEW_BASIC`) are omitted, so the
  response can be shorter than the input. A metric whose linked assets exceed the rollup's asset
  limit comes back `Unavailable` instead of failing the batch.
- The detail page keeps `GET /metrics/{id}/observability` for the full rollup.

## Consequences
Health is always current because nothing is stored, and both the flat list and the tree view use
the same call with their row ids. Health cannot be sorted or filtered on. Storing health on the
metric search document would allow that, but every test result, test case change and asset or
lineage change would then have to re-index the affected metrics, and a missed path would leave the
list disagreeing with the detail page. Revisit if sorting or filtering by health is needed.
