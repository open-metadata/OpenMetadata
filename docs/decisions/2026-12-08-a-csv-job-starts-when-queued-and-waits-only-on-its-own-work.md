# A CSV job starts when it is queued and waits only on its own work

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `GenericBackgroundWorkerTest#aJobQueuedWhileThePollerIsIdleRunsWithoutWaitingOutThePoll`, `ThrottledCheckpointTest`, `BulkImportVersionSummaryTest`, `OpenSearchBulkSinkSimpleTest#aFlushReturnsAsSoonAsTheLastInFlightBulkFinishes`, `ElasticSearchBulkSinkSimpleTest#aFlushReturnsAsSoonAsTheLastInFlightBulkFinishes`
- **Related:** ADR:2026-12-03-csv-import-maps-uploads-onto-the-importers-layout-and-skips-unchanged-rows, ADR:2026-12-07-a-recursive-csv-import-groups-each-table-and-stores-large-results-compressed

## Context

A database service import of 78,005 rows (2,100 tables of 36 columns) with 12,000 changed column
rows took 38 s on a local Postgres after unchanged rows were skipped. Its import thread ran for
about 8 s of that. The rest was waiting, and none of it on the import's own work:

- A job waited up to 10 s to start: the background job poller sleeps 10 s when the queue is empty,
  and an import from the UI is two jobs (its validation, then the import).
- The import checked for cancellation once per row, each check a read of the job's row: 77,000
  round trips for a 77,000-row file, minutes against a remote, Multi-AZ database.
- A bulk-import version listed every uploaded row in the target's change description, 2.7 MB on
  the service after one such import. Every read of the service, and of each child that inherits
  from it, parsed it; the next import parsed it once per table.
- Each batch's bulk search request was awaited by polling, at 100 ms ticks (OpenSearch) or a
  backoff up to 1 s (Elasticsearch): 23 s of the import, however fast the search server answered.

## Decision

1. **Queuing a CSV job wakes this server's idle job poller** (`GenericBackgroundWorker.jobQueued`).
   A job queued on another server is still found by polling, at most 10 s later.
2. **A CSV import or export checks for cancellation at most once a second**
   (`ThrottledCheckpoint`); the first check is immediate. An export checks per row, so a cancel
   stops it within a second; an import checks once a batch is written and indexed
   (ADR:2026-12-07-a-recursive-csv-import-groups-each-table-and-stores-large-results-compressed).
3. **A bulk-import version keeps the counts and the rows that changed something or failed, at most
   1,000 of them** (`BulkImportVersionSummary.MAX_ROWS`), each as status, details and name, then a
   line saying how many were left out. An unchanged row wrote nothing, so it is not part of what
   the version changed. Results that cannot be read leave only the counts. The import's own
   results still list every row.
4. **A bulk sink's flush is woken as its last in-flight bulk request finishes**, on both search
   engines; a one-second wait remains only for a missed wake-up.

## Consequences

- The same import, measured the same way, before and after (job status polled every 2 s, so each
  time is within 2 s):

  | 78,005-row service, local Postgres | before | after |
  | --- | ---: | ---: |
  | Import of the file with 12,000 column rows changed | 38 s | 14 s |
  | Its dry run | 10 s | 4 s |
  | The export imported back unchanged | 10 s | 4 s |
  | The export | 10 s | 2 s |
  | The service's stored JSON after the imports | 2.7 MB | 34 KB |
  | Database commits for the changed-rows import | 33,000 | 20,000 |

- A version's "View more" table in the UI shows at most 1,000 rows, changed or failed ones, with a
  line for the rest; the full list is the import's own result, available while its job is kept.
- The search change also shortens every other caller that flushes and waits: the reindex app's
  batches, and any bulk update through `SearchRepository.updateEntitiesBulk`.
- Revisit the 1,000-row cap if a version's view needs every row back; it would then need a store
  of its own, not the target's change description.
