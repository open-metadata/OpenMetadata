# A recursive CSV import groups each table's rows and stores large results compressed

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `CsvRecordOrdererTest`, `CsvBatchBoundaryTest`, `CsvImportPerformanceTest` (one patch per
  edited table, original row order in the results), `CsvImportExportJobHandlerTest`
  (`completeImportJobCompressesLargeResultsAndRoundTripsCleanly`,
  `importThrottlesProgressDatabaseWritesAcrossSmallBatches`)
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
  or per 2 seconds, whichever comes first, and always at completion. Cancellation is checked once
  per batch, not once per row.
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
- 1,000 cache entries covers the distinct roles, policies and test definitions of a typical import,
  with memory bounded per AGENTS.md. A larger catalog misses the cache and still reads correctly.
