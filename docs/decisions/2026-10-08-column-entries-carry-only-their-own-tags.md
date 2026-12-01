# A column's search entry carries only what ColumnSearchIndex builds

- **Status:** Accepted
- **Revisions:** v1 2026-10-08 (initial, on main in #35026); 2.0 backport 2026-12-01 (tags and
  data products skip column entries; 2.0 has no glossary-term inheritance on fields)
- **Deciders:** Mohit Yadav, Teddy Crépineau, Adrià Manero
- **Guard:** `SearchRepositoryBehaviorTest` (`propagateInheritedFieldsToChildrenKeepsTableTagsAndDataProductsOffColumnEntries`,
  `tableTierOnlyChangeRebuildsColumnEntriesWithTheNewTier`,
  `tableClassificationTagOnlyChangeLeavesColumnEntriesInPlace`)

## Context

A column's entry in `column_search_index` had two writers. `ColumnSearchIndex` builds it from the
column and its table: the column's own tags, plus the table's owners, domains, tier and
certification. Separately, a change to a table's tags or data products was copied by query onto
every child index of the table, column entries included. The two raced: a table's tags showed up
on its column entries about one time in eight, so columns appeared on the Assets tab of a tag or
glossary term they do not carry.

## Decision

- A column entry carries only what `ColumnSearchIndex` builds: the column's own tags and the
  table's owners, domains, tier and certification.
- A table's tags and data products stop at the table: their propagation skips `tableColumn`
  (`PropagationDescriptor.skipping`). Child indexes that skip a field are updated by a request of
  their own carrying the remaining fields.
- A change to a table's tier (a `Tier.*` label in `tags`) rebuilds its column entries through
  `ColumnSearchIndex`, so a column without a tier of its own picks up the new one. Other tag
  changes leave column entries in place.

## Consequences

- Searching a classification tag or glossary term returns the columns that carry it, not every
  column of a table that does.
- Entries written before this change keep the leaked tags until they are rebuilt; reindexing
  `tableColumn` (or the upgrade reindex) rebuilds them.
- A new field that a table hands down must say which child indexes it skips, if any.
