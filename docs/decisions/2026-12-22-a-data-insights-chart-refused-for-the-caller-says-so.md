# A Data Insights chart refused for the caller says so

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** fmcardoso
- **Guard:** `DailyActiveUsersChart.test.tsx`, `PageViewsByEntitiesChart.test.tsx`,
  `TopViewEntities.test.tsx`, `TopActiveUsers.test.tsx`, `DataInsightChartCard.test.tsx`,
  `DataInsightChartCard.utils.test.ts`, `ChartEmptyState.test.tsx`,
  `ChartNotAvailablePlaceholder.test.tsx`, `hooks/common/useLatestRequest.test.ts`
- **Related:** #40585, ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy,
  ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads

## Context
Data Insights chart requests are answered under the caller's search access policy, and a chart the
server cannot answer for the caller is refused with HTTP 403
(ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy). The UI showed the
same "no data" panel for a refused chart as for a readable chart without data, so a user whose role
cannot read a chart saw an empty panel with no reason.

## Decision
- A chart panel whose request is answered with 403 shows "This chart is not available for your
  role." (`message.chart-not-available-for-your-role`).
- A readable chart without data keeps the "no data" panel. Any other error keeps its current
  handling.
- A system chart card that is built from the shared total-assets series shows the same panel when
  that series is refused, as well as when its own chart is.
- Only the latest request of a panel updates it: an older request that ends after a newer one
  changes neither the data, the refused panel nor the loading state.

## Consequences
- Which charts are refused, and why, stays the server's rule; the UI only names the outcome.
- A refused chart and an empty one look different, so a tester can tell a permission gap from
  missing data.
