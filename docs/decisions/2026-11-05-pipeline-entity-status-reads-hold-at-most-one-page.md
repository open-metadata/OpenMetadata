# Requests under /v1/pipelines read a status history at most 1,000 statuses at a time

- **Status:** Accepted
- **Revisions:** v1 2026-11-05 (initial) · v2 2026-12-09 (the Executions list reads one page;
  cursors mark the ends of the range; `before` pages backwards) · v3 2026-12-10 (runs are ordered,
  ranged and paged by their start time)
- **Deciders:** harshsoni2024
- **Guard:** `PipelineStatusPaginationSqlIT` (rows each read loads, on MySQL and PostgreSQL),
  `PipelineResourceIT.list_pipelineStatuses_pagedByDefault_200_OK`, `PipelineExecution.spec.ts`
- **Related:** #36446 (the status list paged in SQL), #40141 (the Executions list paged on the server)

## Context
`GET /v1/pipelines/{fqn}/status` paged in SQL only when the caller sent a positive `limit`. Without
one, or with 0, it read every status between `startTs` and `endTs` into memory, and `limit` itself
could be 1,000,000. Anyone who can view a pipeline chooses that range, and a history grows by up to
1,000 statuses per bulk write, so one request could hold the whole history in the heap. Two other
reads of a pipeline's status history had the same shape: the bulk write loaded every stored status
between its first and last timestamp to find the rows it overwrites, and the observability summary
loaded every run of the last 30 days to average their runtime.

## Decision
- The status list always pages in SQL. `limit` defaults to 10 and is at most
  `PipelineRepository.MAX_PIPELINE_STATUS_PAGE_SIZE` (1,000); 0 returns only `paging.total`, as the
  entity lists do.
- A client that needs a whole range follows `paging.after` until a page comes back short. The UI's
  Executions tab, the Java SDK's `listPipelineStatuses(fqn, startTs, endTs)` and the Python
  `list_pipeline_statuses` page this way, 1,000 statuses at a time; each keeps its own copy of the
  maximum and cites this record.
- The bulk write reads only the stored statuses at the timestamps it writes, so its lookup is never
  larger than its body, which `@Size(max = 1000)` caps separately.
- The observability average runtime is an `AVG` over the last 30 days computed in SQL
  (ADR:2026-11-06-pipeline-run-runtime-has-one-sql-definition), so it reads no status into the
  server.

## Consequences
- No request under `/v1/pipelines` reads more than 1,000 statuses of a pipeline's history at once,
  however long that history is; the average runtime and the trend and metrics endpoints aggregate
  in SQL. The bound counts statuses, not bytes: how large a single status may be is not limited
  here.
- An API caller that omitted `limit` to receive the whole range now receives 10 statuses and has to
  follow the cursor; a `limit` above 1,000, accepted before, is refused with 400.
- A client that follows the cursor through a whole range still holds that range itself: the
  Executions tab reads every run of the range it shows, one page per request.
- The maximum and the clients' page size are the same number, so lowering the maximum means
  changing those clients with it.

## Amendment — the Executions list reads one page, and the cursors mark the ends of the range

The Executions tab's list view now reads one page of runs per request and sends its task name
search and status filter to the server; only the tree view still follows `paging.after` through
the whole range, because it draws every task across it, and only while the Tree tab is open.
The status filter is the new `taskStatus` parameter: it keeps a run with a task in one of the given
statuses and narrows its tasks to those, as `search` does. `status` still matches the run.

A page returns `before` only when a newer status matches the filter and `after` only when an older
one does, so a client reaches the ends of the range without fetching an empty page. A `before`
page is scanned oldest first and returned newest first, so it is the page just above the cursor
rather than the newest page. Clients that stop at a missing `after` or a short page, as the SDKs
do, are unaffected. The first page no longer carries a `before`; a client polling for newer runs
anchors on the newest timestamp it holds, and a `before` cursor at that timestamp returns the runs
just above it.

## Amendment: runs are ordered, ranged and paged by their start time

The status list orders runs by `runStartTime`, then `timestamp`, newest first; `startTs` and `endTs`
bound `runStartTime`; and a cursor is the pair `runStartTime:timestamp`, opaque to clients
(ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time). A client polling for newer runs
anchors on the `before` cursor of a page it holds, not on a timestamp.
