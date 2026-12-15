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

`GET /v1/lineage/exportColumnImpactAsync` exports column mappings. It requires one direction
and one positive depth in that direction. The job uses the column view's directional search
with path preservation, `query_filter`, optional `column_filter` and the time window. It emits
only column mappings even without a column filter. The existing `/exportAsync` graph endpoint
keeps its original paired depths and row semantics.

Table Impact Analysis keeps its entity-count endpoint. Its query filter comes from the table
view; an inactive Column selection does not affect either the table or its CSV.

## Consequences

CSV is not limited to the current page. The permission filter and asynchronous job handling
remain unchanged. Changes to the directional search should be checked against the screen and CSV.
