# Hard-deleting a table drops the foreign keys that referred to it

- **Status:** Accepted
- **Revisions:** v1 2026-12-12 (initial)
- **Deciders:** Harsh Vador
- **Guard:** `TableResourceIT#deleteParentTable_dropsForeignKeysReferringToIt`,
  `#deleteParentTable_childStaysWritable`,
  `#staleForeignKeyOfHardDeletedTable_canBeRemovedFromChild`,
  `#recursiveHardDeleteSchema_dropsForeignKeyOfReferringTableOutsideTheSchema`
- **Related:** #25491, #39793,
  ADR:2026-11-03-a-hard-delete-removes-only-rows-of-the-deleted-entity

## Context
A table's foreign key lives in two places: the referring table's `tableConstraints` JSON
(including `referredColumns`) and a `RELATED_TO` edge between the two tables. A hard delete
swept the edges but left the JSON, so the referring table kept a constraint naming a table that
no longer existed, and unlinking it later failed on the missing table — every write to the
referring table, a restore included, was blocked (#25491). The issue proposed stripping
`referredColumns` from the stored JSON; search indexing (FK upstream relationships), ontology
joins, AI context, the constraint-suggestion task and the UI all read it, so stripping it would
regress all of them. #39793 took the same problem's column-removal form the other way: keep the
JSON, clean the stale constraint up at the root cause.

## Decision
- Hard-deleting a table removes, from every table that refers to it, each constraint whose
  `referredColumns` name the deleted table, through a PATCH credited to the deleter. The single
  delete runs it in its cleanup transaction; the bulk cascade runs it per chunk, before the
  chunk's reference sweep, and skips referrers the same cascade is deleting.
- A soft delete leaves them: the referred table stays resolvable, and a later hard delete runs
  the cleanup.
- Stored `referredColumns` stay on live constraints; nothing strips them from the JSON.
- Unlinking a constraint whose referred table no longer exists is a no-op: the delete that
  removed the table swept its edges already, and failing there would block every later write.

## Consequences
The stored JSON and the relationship table agree after any hard delete, with no migration: rows
stored by older versions keep their stale keys, but those keys no longer block writes and are
skipped on unlink. A referring table whose constraint is dropped is reindexed and emits a change
event like any edited table. Revisiting would mean either stripping `referredColumns` (and
rebuilding every reader from the edges) or a migration that sweeps stale keys.