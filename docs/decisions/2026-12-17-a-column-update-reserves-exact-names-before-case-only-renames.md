# A column update reserves exact names before matching case-only renames

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** harshsoni2024
- **Guard:** `ColumnUtilTest`, `TableResourceIT#put_tableTagsStayOnCaseDistinctColumns`,
  `TableResourceIT#put_columnTagUsesTheExactColumnFqn`,
  `TableResourceIT#test_renamedColumnLineagePropagatesInSearch`,
  `TableResourceIT#put_tableDataModelTagsStayOnExactCaseColumns`,
  `TableResourceIT#put_tableDataModelTagsUseOnlyUniqueCaseInsensitiveMatches`,
  `GlossaryTermApprovedTaggingIT#dataModelHoldsGlossaryTermOnExactCaseColumn`,
  `GlossaryTermApprovedTaggingIT#dataModelDiscardsUnapprovedGlossaryTermOnAmbiguousColumn`
- **Related:** #40849, #40851

## Context

Snowflake can supply sibling columns such as `coord`, `Coord`, and `COORD` with the same type.
The shared column updater's case-insensitive first match could write their tags to one stored
column's FQN. An unambiguous case-only rename still needs to carry its table column lineage to
the new FQN. Worksheets can also supply repeated exact headers that already share an FQN.
The dbt data model can use different casing or types when annotating a stored table.

## Decision

During schema updates, compare stored and incoming columns within each sibling list, including
nested lists. A match requires equal data types and array element types.

- Reserve spellings present on both sides before considering case-only renames. A same-name
  type change follows the existing delete-and-add path, which can carry metadata forward at the
  same FQN.
- Pair a case-only rename among the remaining columns when each column is the other's sole
  compatible candidate. Classify the remaining unmatched columns as additions or deletions.
- Keep legacy case-insensitive matching for an entire case-insensitive name group if either
  side repeats an exact spelling in that group.

Use the same matches to classify additions and deletions and to update existing metadata.

For dbt annotations, resolve the model column against the stored columns by exact name first.
The case-insensitive fallback requires exactly one stored candidate. Resolve names independently
of model data types, and use the same result for visible tags and held glossary terms.
Remove unapproved terms from unresolved annotations before storing the model. A pending term
requires a resolved target FQN, as described by
ADR:2026-11-06-only-approved-glossary-terms-can-be-newly-applied-to-an-asset.

## Consequences

Case-distinct columns keep independent tag assignments. A matched table column rename rewrites
lineage to the new FQN. Giving repeated exact headers independent metadata would require
distinct stored FQNs.
