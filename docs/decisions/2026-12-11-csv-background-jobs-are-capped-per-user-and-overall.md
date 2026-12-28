# CSV background jobs are capped per user and overall

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial); v2 2026-12-11 (ontology bulk jobs capped too); v3 2026-12-11 (limits configurable)
- **Deciders:** sonika-shah
- **Guard:** `CsvAsyncJobResourceIT` (`test_concurrentSubmissionsPastTheUserCapAreRefused`),
  `CsvAsyncJobManagerTest`, `OntologyBulkIT` (`refusesBackgroundJobsPastTheUserLimit`),
  `OntologyBulkJobManagerTest`
- **Related:** #40351, ADR:2026-12-10-a-background-job-keeps-its-uploaded-csv-only-while-it-runs

## Context
CSV imports and exports run as rows in `background_jobs`, picked up by a fixed pool of workers on
each server. A queued import holds its upload in its row until a worker runs it, so the number of
queued jobs decides how much the jobs table holds and how long the queue takes to drain. Nothing
bounded how many jobs a user could queue, from one tab or several, or how many were queued in all.
Exports store no upload, but they share the same workers and queue, so they count too: the limit
bounds how many jobs one user can have in flight, not only how many uploads are stored.

## Decision
- A user may have at most `backgroundJobLimits.maxActiveJobsPerUser` (default 5,
  `BACKGROUND_JOB_MAX_ACTIVE_PER_USER`) CSV jobs queued or running, counting `CSV_IMPORT`,
  `CSV_EXPORT` and `AUDIT_EXPORT`.
- At most `backgroundJobLimits.maxQueuedJobs` (default 100, `BACKGROUND_JOB_MAX_QUEUED`) of those
  jobs may be queued across all users.
- Both are configuration, not constants, so an operator can change them without a release, and
  E2E, where every test runs as admin, raises the per-user limit the way it raises the session
  limit. Before this there was no limit on either.
- A submission past either limit is refused with `429 Too Many Requests` and a message naming the
  limit. It is not held for later: holding it would store the upload anyway.
- The limits are counted in `background_jobs`, so they hold across servers. `JobDAO.enqueueCsvJob`
  locks the submitter's `user_entity` row, counts, and inserts in one transaction, so two tabs or
  two servers cannot both pass the per-user check. The queue limit is not serialized across users
  and can be passed by one job per user submitting at the same instant.
- Ontology bulk jobs (`ONTOLOGY_BULK`) also store their upload, so they get the same limits with a
  budget of their own (the same two settings, counted over `ONTOLOGY_BULK` only): an ontology job
  never blocks a CSV export, and the refusal names ontology jobs.

## Consequences
- The UI import flow runs its dry run before its apply, so a single import uses one slot at a time.
- A new job type that stores an upload in `jobArgs` and is submitted by users joins
  `CsvAsyncJobManager.LIMITED_JOB_TYPES`, or gets its own budget via `CsvAsyncJobManager.jobLimits`.
- How many jobs run at once is set by the worker pool (`GenericBackgroundWorker.WORKER_POOL_SIZE`
  per server), not by these limits.
