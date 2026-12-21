# A background job keeps its uploaded CSV only while it runs

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** sonika-shah
- **Guard:** `CsvAsyncJobResourceIT` (`test_jobReadsLeaveTheStoredCsvOut`,
  `test_finishedImportDropsItsUploadedCsv`, `test_failedImportDropsItsUploadedCsv`,
  `test_staleImportMarkedFailedDropsItsUploadedCsv`); `OntologyBulkIT`
  (`jobReadsLeaveTheStoredCsvOut`, `finishedBackgroundJobDropsItsUploadedCsv`)
- **Related:** #40351

## Context
A CSV import stores its upload (up to 20 MB) in `background_jobs.jobArgs.csv`, and an ontology
bulk job in `jobArgs.request.csv`, so any server's worker can run it. The jobs list and status
reads selected the whole `jobArgs`, so each read loaded the upload of every listed job and
discarded it; no response carries it.

## Decision
- The upload is read only by the worker running the job, through its own query on the full row.
- Every list or status read of a CSV or ontology bulk job row selects `jobArgs` without it
  (`JobDAO.MYSQL_JOB_ARGS_WITHOUT_CSV`, `JobDAO.POSTGRES_JOB_ARGS_WITHOUT_CSV`). Reads of other job
  types, and the generic `getJob` / `fetchJobById`, still select the full `jobArgs`; no upload is
  held on those paths.
- A job drops the upload from its row when it ends: completed, failed, cancelled, or marked failed
  by the stale-job sweep. Nothing reads it afterwards; a failed job is never retried.
- Rows written before this change are not rewritten. Reads already leave their upload out, and
  finished rows are deleted after 7 days (`BackgroundJobCleanupScheduler.JOB_ROW_RETENTION`).

## Consequences
- A job read costs the same whatever the size of the uploads behind it.
- A new job type that stores an upload in `jobArgs` puts it at `csv` or `request.csv`, or adds its
  path to the two expressions; otherwise every read of its rows loads the upload again.
- An ended job cannot be re-run from its row. Re-running a job from its row would need the upload
  stored elsewhere first.
