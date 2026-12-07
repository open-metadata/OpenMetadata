# Column impact CSV uses the traversal that supplies the visible results

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Vishwajith Vijayakumar (@victrvondoom)
- **Guard:** `LineageImpactAnalysisIT.testColumnView_csvExportsOnlyMatchingColumn` and `LineageImpactAnalysisIT.testGraphCsvWithoutDirectionRetainsColumnMappings`
- **Related:** [#39903](https://github.com/open-metadata/OpenMetadata/issues/39903), [#40015](https://github.com/open-metadata/OpenMetadata/pull/40015)

## Context

Column impact analysis displays a direction-scoped traversal with column filters. Using the
table-impact export instead drops those filters, so a visible column mapping can produce an
empty CSV or a CSV with the wrong rows.

## Decision

On `GET /v1/lineage/exportAsync`, supplying `direction` selects the column-impact export.
It uses the same directional search as the column view, preserving paths and honoring the
requested depths, `query_filter`, optional `column_filter`, and time window. It emits only
returned column mappings, so a search with no matching mappings returns the CSV header alone.
The existing asynchronous job, permission checks, and CSV headers still apply.

Omitting `direction` retains the existing depth-bounded graph export. Table impact keeps its
separate entity-count-bounded export; neither existing caller needs to supply new parameters.

## Consequences

The column view and its download use the same filters without changing the default graph
export or making the table export depend on column search. Changes to directional column
traversal should be checked against both the visible results and the CSV.
