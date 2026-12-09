# Column impact CSV uses the same directional search as the view

- **Status:** Proposed pending maintainer review
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Pending maintainer review
- **Guard:** `LineageImpactAnalysisIT.testColumnView_csvExportsOnlyMatchingColumn` and the request regression in `LineageTable.browser.test.tsx`
- **Related:** open-metadata/OpenMetadata#39903, open-metadata/OpenMetadata#40015

## Context

Column Impact Analysis displays mappings from a directional search. Using the table-impact
endpoint for its CSV can omit matching mappings or return rows the column view does not show.

## Decision

Supplying `direction` to `GET /v1/lineage/exportAsync` selects column-impact CSV. The job uses
the same directional search as the column view, with path preservation, the selected depth,
`query_filter`, the optional `column_filter` and the time window. Only column mappings produce
rows, even without a column filter. Omitting `direction` retains the regular graph CSV.

Table Impact Analysis keeps its entity-count endpoint. Its query filter comes from the table
view; an inactive Column selection does not affect either the table or its CSV.

## Consequences

CSV is not limited to the current page. The permission filter and asynchronous job handling
remain unchanged. Changes to the directional search should be checked against the screen and CSV.
