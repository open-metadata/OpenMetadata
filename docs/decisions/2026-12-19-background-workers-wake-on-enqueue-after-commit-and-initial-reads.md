# Background workers wake on enqueue only after commit and initial job reads complete

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `GenericBackgroundWorkerTest`, `CsvAsyncJobResourceIT`, `OntologyBulkIT`
- **Related:** #41128, ADR:2026-11-09-a-server-stop-leaves-memory-extraction-for-recovery,
  ADR:2026-12-11-csv-background-jobs-are-capped-per-user-and-overall

## Context

`GenericBackgroundWorker` previously slept for `NO_JOB_SLEEP_SECONDS` (10s) whenever
`background_jobs` had no ready row. Every local async CSV export/import, ontology bulk or pack
install job, derived-assignee refresh, and immediate memory job idled for up to 10 seconds before
starting.

Waking local pollers on enqueue removes that idle wait, but correctness depends on an ordering
across producers and the poller:

- Signaling before the enclosing database transaction commits wakes the worker before the new row
  is visible, losing the wake.
- Signaling before initial log writes or the caller's initial `QUEUED` read-back lets the worker
  claim and finish the job first, so logs appear out of order or the enqueue API returns a terminal
  status instead of `QUEUED`.
- Draining wake permits after `fetchPendingJob` discards signals that arrived while an empty poll
  was in flight, causing the worker to sleep for 10 seconds anyway.

## Decision

- Background-job producers for immediate jobs (`JobDAO.insertJob`, `CsvAsyncJobManager`,
  `OntologyBulkJobManager`, `OntologyPackInstallJobManager`, `ContextFileProcessingService`,
  `MemoryGlossaryDerivationQueue`) call `GenericBackgroundWorker.notifyJobEnqueued()` via
  `PostCommitActionQueue.runOrDefer` only after the enqueue transaction commits and after the job's
  initial logs and initial `QUEUED` read-back are complete.
- Delayed/debounced jobs whose `runAt` is in the future (such as `JobDAO.enqueuePageMemoryJob` and
  `JobDAO.enqueueMemoryGlossaryDerivationBatch`) do not emit an immediate wake signal; the periodic
  poll picks them up once `runAt` is due.
- `GenericBackgroundWorker.pollAndDispatch()` drains `wakeSignal` permits before calling
  `jobDao.fetchPendingJob(...)`, so any wake arriving during an empty poll is preserved for the
  subsequent `awaitJobOrTimeout(NO_JOB_SLEEP_SECONDS)` wait.
- `GenericBackgroundWorker.notifyJobEnqueued()` wakes only active pollers on the local JVM. The
  10-second periodic poll (`NO_JOB_SLEEP_SECONDS`) and exponential error backoff (`backOff`) remain
  unchanged as the cross-node and error-recovery fallback.

## Consequences

- Local background jobs start immediately after enqueue instead of waiting up to 10 seconds, without
  breaking ordered initial logs or the initial `QUEUED` API response.
- Any new immediate background-job producer must place
  `PostCommitActionQueue.runOrDefer(GenericBackgroundWorker::notifyJobEnqueued)` after its commit,
  initial log writes, and initial read-back, rather than inside a low-level DAO helper that runs
  before those steps.
- Tests that inspect a newly enqueued `PENDING` job before execution (for example cancellation or
  per-user concurrency-cap checks) must seed a future `runAt` or a `RUNNING` row so neither a wake
  signal nor the periodic poll can claim the row first.
- Revisit only if background-job dispatch moves to a distributed queue or cluster-wide notification
  channel.
