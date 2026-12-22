# Failed-row samples use current column classification

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Accepted issue #37485 implementation plan
- **Guard:** FailedRowsSamplePolicyTest and TestCaseResourceIT
- **Related:** #37485

## Context

Failed-row samples contain output column names and rows of values. The saved values can outlive
their source columns. When a name is missing from the current catalog, the reader cannot use the
column's classification to decide whether to show the saved value.

## Decision

Mask a restricted failed-row sample position unless its output name resolves unambiguously to a
plain column on the current source table. Match column names case-insensitively. Apply the existing
table and column sensitivity checks using the current catalog tags. A sensitive table masks all
positions.

For the built-in system TableDiff, check both current tables. A data position remains visible
only when both possible sources are plain. When an alternate comparison key list is configured,
classify the possible key columns together. Unavailable sources, uncertain key mappings, and
source overrides mask the affected values. Preserve a unique first `diffType` field containing
only `+` or `-` when both tables resolve, neither table is sensitive, and neither has a column
with the marker's name. These signs drive row coloring.

Keep the existing `TableData` format, linked-table tag hydration, authorization, sample lifecycle,
and alert routing. Authorized readers receive the saved values. Certification presentation tag
lookup and consistency across catalog reads retain their existing behavior.

## Consequences

Removed columns and other unmatched outputs are masked for restricted readers. The decision uses
current names and comparison settings. A reused column name or a changed comparison can therefore
change how an older sample is displayed. The stored sample carries no execution-time mapping.
