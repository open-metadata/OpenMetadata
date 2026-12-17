# A recursive CSV import groups each table's rows and stores large results compressed

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial) · v2 2026-12-10 (test case import visibility) ·
  v3 2026-12-16 (what counts as an unchanged row) ·
  v4 2026-12-16 (an import names what it changed)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `CsvRecordOrdererTest`, `CsvBatchBoundaryTest`, `CsvImportPerformanceTest` (one patch per
  edited table, original row order in the results), `EntityCsvImportLoopTest` (cancel after the
  batch is indexed, one count per record), `CsvEntityDiffTest`, `CsvImportExportJobHandlerTest`
  (`completeImportJobCompressesLargeResultsAndRoundTripsCleanly`,
  `importThrottlesProgressDatabaseWritesAcrossSmallBatches`), `TestCaseImportExportE2eFlow.spec.ts`
- **Related:** #39721, PR #40033, ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write

## Context

A recursive `DatabaseService` export that had been sorted in a spreadsheet (77,449 rows, 1,703
tables) took hours to re-import. Sorting scattered each table's column rows across many fixed
100-row batches, so each batch re-patched every table it touched: 48,998 table patches, up to 377
on one table, each followed by synchronous search refreshes. The import also polled for
cancellation on every row, wrote progress on every batch, and stored a 10 MB plain results JSON in
the async job table.

## Decision

- **Grouping.** When a CSV has `entityType` and `fullyQualifiedName` columns, its rows are
  imported in this order: databases, schemas, then each table followed by all of its column rows,
  then stored procedures, then any other rows. Relative order within each group is kept.
  `CsvRecordOrderer` does this.
- **Batch boundaries.** A batch flushes once it holds at least the batch size (100) rows, and only
  between two rows that belong to different tables. A table's rows are never split across batches,
  so a batch can grow past 100 rows for a wide table. `CsvBatchBoundary` does this.
- **Result order.** The import results CSV is written back in the file's original row order,
  whatever order the rows were imported in.
- **Stored result format.** An import result whose JSON is 64 KiB (65,536 characters) or more is
  stored in the job's `result` column as gzip+base64 (`CsvExportPayload.compress`). Readers tell the
  two forms apart with `CsvExportPayload.isCompressed` and must keep reading plain JSON, which
  existing rows and small results use. Anything else that reads that column has to follow this rule.
- **Progress writes.** Async import progress is written to the database at most once per 500 rows
  or per 2 seconds, whichever comes first, and always at completion.
- **Cancellation.** A cancel is checked once per batch, after the batch is written and its search
  updates are flushed, so every row a cancelled import stored is also indexed.
- **Unchanged rows.** A row is skipped when `CsvEntityDiff` finds the stored entity and the row's
  result equal: the whole entity compared as JSON, without audit fields, with references compared
  by type and id, tags by source and FQN, and `DERIVED` tags ignored. A stored inherited reference
  that the row names again in the same field is not an edit, because an export writes inherited
  values as plain cells; the same reference named in another field is. Custom property values are
  compared as stored, because their keys can be any name; only a value that is itself a reference,
  or a list of them, is compared by type and id. Every importer uses this one check.
- **Search writes.** Table, column and entity index updates made during a batch are written in one
  bulk call with `refresh=false` when the batch ends.
- **Lookup caches.** The per-import reference caches in `EntityCsv` (including ROLE, POLICY and
  TEST_DEFINITION lookups) hold at most 1,000 entries each and are discarded when the import ends.

## Consequences

- An edited table is patched at most once per import, however the file is sorted. Re-importing an
  unchanged file writes nothing.
- Batch size is a minimum, not a maximum. A table with thousands of columns forms one batch, and
  memory grows with the widest table rather than with the file.
- The 64 KiB threshold keeps small results readable in the database, with no decompression cost on
  the common path. Lowering it changes nothing for readers. Removing the plain-JSON read path would
  break results stored before this change.
- 500 rows or 2 seconds keeps the progress bar responsive on both fast and slow imports while
  cutting progress writes about fivefold on large files. A caller that needs per-row progress has
  to change this record.
- Cancel granularity is one batch, and a table is never split, so a cancel during a very wide
  table takes effect after that table's batch.
- With `refresh=false`, the last batch's results become searchable at the next index refresh
  (about a second by default), not when the import returns. If the server dies after a batch
  commits and before its bulk search write, up to one batch of index updates is lost with nothing
  in `SearchIndexRetryQueue`, which is filled only when a bulk write fails. Before this change,
  created and updated rows already had that gap; table and column patches now share it. A reindex
  repairs it. Writing to the retry queue before each bulk call would close it.
- During a rolling upgrade, or after a rollback, a server older than this change parses the stored
  result as plain JSON, so its `/import-result` fails for results stored compressed. Results under
  64 KiB are unaffected. The window is accepted: import results are read shortly after the import,
  usually from the server that ran it.
- 1,000 cache entries covers the distinct roles, policies and test definitions of a typical import,
  with memory bounded per AGENTS.md. A larger catalog misses the cache and still reads correctly.

## Amendment · 2026-12-10

The Data Quality tab queries search once when a test case import completes. It can keep showing the
old display names even after the next automatic refresh. Test case imports now refresh the test
case index once after flushing all batched updates, including successful edits in a partially
successful import. Individual batches still use `refresh=false`. If the final refresh fails, the
server logs the failure and returns the row results for the edits already committed.

### v3 2026-12-16 — what counts as an unchanged row

- **Custom properties** are compared as stored, as "Unchanged rows" above now says. A blank table
  cell equals a missing one, and whole numbers are compared by value.
- **Inherited domains** are the one inherited value an export leaves blank. A domain in a row is
  therefore always an edit, even when it names the domain the entity inherits: it is stored as the
  entity's own and no longer follows the parent.
- **Repeated rows.** When a file holds several rows for one entity, each is compared with what the
  row before it stored, and the last one wins. The rows queued so far are written first, so a
  repeated row ends that write batch early, search updates included.
  A blank cell that keeps the stored value (a tag's style, a term's properties) keeps what the
  earlier row stored.

### v4 2026-12-16 — an import names what it changed

- **Change description.** An imported update records the fields its row changed, as an API edit
  does (`ApprovalGate.importChangeDescription`). The search update hands a parent's change down to
  its children only when the change description names the field, and the skip of unchanged rows
  means no later write refreshes those children. Version history and change events show the fields
  too. Versions imported before this stay without them.
- **Indexed fields.** The search write loads the fields a reindex reads and keeps the ones the
  import already loaded, which that load would clear.
