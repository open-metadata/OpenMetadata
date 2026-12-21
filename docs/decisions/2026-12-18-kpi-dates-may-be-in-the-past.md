# KPI start and end dates may be in the past; the form only keeps them in order

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Data Insights, UI team
- **Guard:** `src/test/browser/data-insight/DataInsightPage.browser.test.tsx` (adds a KPI with a past start; moves an existing KPI's start and end dates to past days)
- **Related:** #40951 (reverses the UI rule from #8752)

## Context

Since #8752 (2022) the Add and Edit KPI forms disabled every day before today in both date pickers.
The core `DatePicker` carried that rule over as `minValue={today}`. A KPI could not start at the
beginning of the current quarter or month, an existing KPI's start could not move to another past day,
and an overdue KPI's saved end date was outside its own picker. The server never had the rule: it
stores, lists and charts a KPI whose start date is in the past.

## Decision

- `KPIFormFields` sets no `minValue` on either picker. Any day can be picked for start and end date,
  on Add and on Edit.
- The form's handlers keep the two dates in order: a start after the end clears the end, and an end
  before the start moves the start back to that day.

## Consequences

- KPIs can be created for a period that has already started or ended, and existing KPIs keep
  every date editable.
- Putting a date floor back on either picker contradicts this record and fails its guard. It would
  need a server-side rule first, so that KPIs created through the API follow it too.
