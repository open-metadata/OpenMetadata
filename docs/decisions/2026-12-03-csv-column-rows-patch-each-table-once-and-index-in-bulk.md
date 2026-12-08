# A CSV import patches each table once and indexes the patched tables in one bulk request per batch

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial) · v2 2026-12-08 (a hierarchy's rows are imported in tree order)
- **Deciders:** Aydin Geeringh
- **Guard:** `EntityCsvTableBatchTest`, `CsvBatchBoundaryTest`, `TableSearchBatchTest`,
  `CsvImportPlannerTest` (the tree order, its blanked-row numbers, results in file order),
  `EntityCsvTest#test_createColumnEntityDoesNotFoldIntoAQueuedTableUpdate`,
  `EntityCsvTableBatchTest#columnRowsEqualToTheStoredColumnsSendNoPatch`,
  `CsvImportFlexibleFilesIT#partialSpreadsheetFileChangesOnlyItsColumnsAndKeepsConstraints`
- **Related:** ADR:2026-12-03-csv-import-maps-uploads-onto-the-importers-layout-and-skips-unchanged-rows,
  ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write

## Context

A customer's database service import (77,449 rows, mostly column rows, ~44 columns per table)
wrote about 4 rows a second, while its dry run read about 290. Column rows are written as one
PATCH per table at the end of each 100-row batch. Measured locally (1,000 tables × 40 columns,
descriptions changed on 15% of the columns, 6,027 rows after the planner skipped the unchanged ones),
the import took 567 s. Table PATCHes took 98% of that: 1,046 PATCHes for 998 tables. 82% of each
PATCH was one synchronous search write, rewriting the table document and the table's column
documents with requests that refresh the index (p50 198 ms). As the refreshes piled up, single
PATCHes took 2–45 s. The database work was 44 ms per PATCH on average. A table whose rows crossed
a batch boundary was patched twice; the second PATCH was merged into the first as the same user's
session edit.

## Decision

1. Each column edit is still that table's PATCH (`TableRepository.patch`), with its rules,
   version, change description and approval gate.
2. While a batch writes its table PATCHes, their search writes are captured in the deferral scope
   a PATCH's own transaction uses (`TableSearchBatch`). After the last PATCH of the batch, the
   captured table-document rewrites are replaced by the import's bulk index request
   (`SearchRepository.updateEntitiesBulk`), which also writes the tables' column documents. Every
   other captured write runs as before. A PATCH that throws keeps none of its search writes, and
   its table is queued for a search retry.
3. A batch does not end between two rows of one table (`CsvBatchBoundary`): past 100 rows it runs
   on until the next row belongs to another table, or to none. A file whose rows are grouped by
   table, as an export writes them, patches each table once.
4. Both `importCsv` entry points run the same batch loop, so an import of parsed records (service,
   database and schema imports) also stops when its job is cancelled.

## Consequences

- The same local import takes 87 s: 999 PATCHes at 49 ms each, plus 59 bulk requests (15 s).
- An imported table's search documents are written up to one batch after its PATCH, and are
  searchable after the index's next refresh rather than when the PATCH returns. A search in that
  window, while the import job runs, still finds the table as it was.
- The bulk request upserts column documents and does not delete any. An import adds and edits
  columns, never renames or removes them; if it ever does, its tables need the delete-and-rebuild
  the single PATCH does.
- A batch is as large as its widest table's changed rows, which is bounded by that table's width.
- Rows of one table spread through a file were patched once per run of adjacent rows, until v2
  put a hierarchy's rows in tree order (Amendment).
- Revisit if PATCH gains a search side effect the bulk request does not make.

## Amendment

v2, 2026-12-08: a hierarchy's rows are imported in tree order.

A file sorted in a spreadsheet scatters each table's column rows through the file, so decision 3
alone patched a table once per batch that held one of its rows: on a 78,005-row service, 7,560
edited column rows of 210 tables, sorted by name, took about 7,560 PATCHes and 91 s.

The plan now gives the pipeline a hierarchy's changed rows (an importer keyed by entityType and
fullyQualifiedName: a database service, database or schema, or a service's assets) in tree order:
each entity before its descendants, siblings in the order the file first names them, and rows of
one name in file order. A stored procedure named like a table in its schema follows that table's
rows. A table's rows are therefore adjacent however the file is sorted, and decision 3 patches each
table once: the same sorted file imports in 12 s. A file in export order keeps its order, apart
from such a stored procedure. The record numbers the blanked-row check uses count rows in this
order, and the results return to file order, matched by their values.

Tree order puts a table's row before its column rows, and the pipeline folded column rows into a
table the batch had queued, so for a table the file both updates and edits columns of, the column
edits were written with the queued update, which records no change event for them (the gate
still saw them: a gated column edit held the whole update). A column row now folds into its table only when the batch creates that table; a
table it only updates takes the column rows as one PATCH after the update, as decision 1 states.
The batch writes its queued entities before its table PATCHes, and a PATCH applies to the stored
table, so both changes land. A table updated with column rows costs that one more write; a column
row equal to the stored column costs none, because a PATCH that changes nothing is not sent (a
blank cell leaves an absent value absent, and a row that names a column's own stored tags keeps
their labels; derived tags, which the export does not write, are not compared). That matters to an
import that does not skip unchanged rows, such as a non-admin's. Such rows are still authorized:
a table whose rows all change nothing needs EDIT_ALL, as any row that changes nothing does
(ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write), so a non-admin cannot test
guesses against a column they may not edit; an unchanged row beside changed ones is authorized as
their PATCH, as REST would authorize it.
