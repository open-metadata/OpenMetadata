# An unmet KPI is overdue once its end date has passed, and the message names the KPI by its chart

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Data Insights, UI team
- **Guard:** `src/components/DataInsight/KPILatestResultsV1.test.tsx` (overdue an hour after the end date, not an hour before it); `src/utils/date-time/DateTimeUtils.test.ts` (`getDaysRemaining` floors); `src/test/browser/data-insight/DataInsightPage.browser.test.tsx` (overdue tooltip names the Owner KPI, and a non-KPI chart as "KPI")
- **Related:** #40945, #41198, ADR:2026-12-18-kpi-dates-may-be-in-the-past

## Context

The KPI card counted days left by truncating toward zero and treated `daysLeft <= 0` as overdue. A
KPI's last day and the first day after it both read 0, and an overdue KPI's tooltip said "there's
still time – … has -3 days left", naming "Description KPI" whatever its chart was. Since KPI dates
may now be in the past, overdue KPIs are common. Collate renders the same card through
`UIKpiResult` and `getKpiResultFeedback`.

## Decision

- `getDaysRemaining` floors: an end date that passed less than a day ago is already -1.
- An unmet KPI is overdue only when `getDaysRemaining(endDate) < 0`. On its last day (0) it shows
  "0 days left" and no info tooltip.
- The overdue message says the KPI ended on its end date without meeting its target, and names it
  by its chart. `UIKpiResult.chartType` is set from `dataInsightChart` for the four KPI charts
  (description/owner, percentage/number) and left unset for any other chart. Unset reads as the
  generic "KPI", never as Description.
- `getKpiResultFeedback(day, isTargetMet, { chartType, endDate })` is the one place that words the
  result. Every caller, Collate's included, passes `chartType` and `endDate`.

## Consequences

- An overdue KPI can no longer show a negative day count or another chart's name.
- Truncating instead of flooring, treating the last day as overdue, or defaulting an unknown chart
  to Description fails the guards.
- A new KPI chart needs a case in `getKPIChartType` and a label; until then its KPIs read "KPI".
