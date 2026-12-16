# A table's usage is a strip under its header, not a header property

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Teddy Crepineau, Karthick Sharan
- **Guard:** `DataAssetsHeader.utils.test.tsx` (a table's header info has no Usage property) and
  `DataAssetsHeader.test.tsx` (the strip shows on a table only with ViewUsage)
- **Related:** #40324, #40750

## Context
A table's header showed only its weekly usage percentile, as the Usage header property. The
table's `usageSummary` also holds query counts for the last day, week and month, which customers
could reach only through the API. Three counts plus a percentile do not fit in one header cell,
and hiding them behind a click or hover was rejected as worse for users.

## Decision
A table's usage is shown by `TableUsageStrip`, under the header properties: the counts for the
last 24 hours, 7 days and 30 days, the date those windows end on, and the weekly percentile.
The date is shown because the server keeps returning the last recorded summary after ingestion
stops. The strip shows only to a viewer with
ViewUsage, and not at all when the table has no usage: no `usageSummary`, or zero counts in all
three windows, which is what the server sends for a table with no recorded usage. Tables do not offer Usage as a
header property, so personas cannot pin, move or hide it. Dashboards, pipelines and ML models keep
Usage as a header property.

## Consequences
A persona layout saved with `usage` pinned for tables no longer shows that cell. Pinned ids an
entity does not offer are skipped, so the layout still loads. Bringing usage back under persona
control would mean making the strip itself configurable. The Usage header property cannot simply
return for tables, because the percentile would then appear twice.
