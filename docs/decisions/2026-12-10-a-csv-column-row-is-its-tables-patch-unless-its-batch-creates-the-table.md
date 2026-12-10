# A CSV column row is its table's PATCH unless its batch creates the table

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `EntityCsvTest#test_createColumnEntityDoesNotFoldIntoAQueuedTableUpdate`,
  `EntityCsvTableBatchTest#columnRowsEqualToTheStoredColumnsSendNoPatch`,
  `CsvImportFlexibleFilesIT#partialSpreadsheetFileChangesOnlyItsColumnsAndKeepsConstraints`,
  `DatabaseServiceResourceIT#test_recursiveImportCannotEditColumnsOfTableOutsideCallerPermissions`
- **Related:** ADR:2026-12-07-a-recursive-csv-import-groups-each-table-and-stores-large-results-compressed,
  ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write

## Context

A recursive import writes a table's column rows as one PATCH of the table, and imports each table's
rows together (ADR:2026-12-07-a-recursive-csv-import-groups-each-table-and-stores-large-results-compressed).
A table row comes first, so when a file changes a table and its columns, the batch has already
queued the table's update when its column rows arrive. Folded into that queued update, the column
edits were written by the batch write path, which records no change event for them: a CSV edit of
a column reached no audit log, alert or activity feed. A PATCH written by an import had no change
event either, since the REST layer records one from its response and an import has none.

## Decision

1. A column row folds into its table only when its batch creates that table. Otherwise the table's
   column rows are one PATCH, written after the batch's queued entities, so a table the batch
   updates gets its update and then the PATCH.
2. Each PATCH an import writes that changes something and is not held for approval records the
   change event a REST PATCH records (`EntityCsv.recordPatchEvent`).
3. A PATCH that changes nothing is not sent, but its rows are still authorized: as that PATCH when
   it changes something, and with `EDIT_ALL` on the table when none of them does, as any row that
   changes nothing (ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write). A non-admin,
   whose unchanged rows are not skipped, cannot test guesses against a column they may not edit.

## Consequences

- A table whose row and columns one file changes costs two writes instead of one.
- A column row equal to the stored column costs no write, so a non-admin's unchanged file writes
  nothing for its column rows.
- Revisit if the batch write path records change events for the fields it writes.
