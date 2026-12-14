# Pipeline runs are ordered by their start time, and timestamp is only their key

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** manerow
- **Guard:** `PipelineStatusTableSqlIT` (the move, the latest run, status pages, trends and hard
  delete, on MySQL and PostgreSQL), `PipelineStatusUtilsTest`,
  `PipelineResourceIT.put_pipelineStatus_latestRunIsTheOneThatStartedLast_200_OK`,
  `#put_pipelineStatus_runThatStartedEarlierKeepsTheLatest_200_OK`,
  `PipelineSummaryLastRunTimeTest`,
  `test_airflow.py` `test_yield_pipeline_status_sends_when_each_run_started_and_ended`,
  `test_airflowapi.py` `TestPipelineStatusTimestampFallback`,
  `PipelineResourceIT#test_hardDeletedPipelineLeavesNoRunsForItsNamesake`,
  `#test_hardDeletedServiceLeavesNoRunsForItsPipelinesNamesakes`,
  `#test_createdPipelinesShowNoRunsLeftUnderTheirNames`
- **Related:** #39307, #40388, #40394,
  ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract,
  ADR:2026-12-11-a-new-pipeline-never-inherits-runs-left-under-its-name (superseded by this record),
  ADR:2026-11-06-pipeline-run-runtime-has-one-sql-definition,
  ADR:2026-11-05-pipeline-entity-status-reads-hold-at-most-one-page,
  ADR:2026-11-18-openlineage-run-status-is-one-row-per-run-keyed-by-its-runid-time

## Context
`PipelineStatus.timestamp` is the key of a run: the server upserts on it. Connectors fill it with
whatever is stable per run: Airflow's logical date, the ingestion clock (Kafka Connect, NiFi), the
time inside an OpenLineage `runId`. The schema already said it is not a wall clock, and #39307 made
the summary's `lastRunTime` stop showing it. But the server still read it as the time a run
happened everywhere else: the latest run was the one with the greatest key, and date ranges, daily
trends, the runtime fallback and RDF all used it. An Airflow backfill of a past slot that failed
today was never the latest run, and a monthly DAG run this morning fell outside "the last 7 days".

## Decision
- `PipelineStatus.startTime` is the wall clock time a run started. When a client does not send
  it, the server sets it to the earliest positive task `startTime` before storing the run; it never
  copies `timestamp` into it.
- A run ranks by `startTime`, else `timestamp`. Runs live in `pipeline_status_time_series`, keyed
  by `(pipelineId, timestamp)`, which holds that value in the generated column `runStartTime`,
  indexed on `(pipelineId, runStartTime, timestamp)`. `PipelineStatusUtils.runStartTime` is the same
  rule in Java.
- The latest run is the one with the greatest `(runStartTime, timestamp)`. Every read that means
  "when the run happened" uses `runStartTime`: the pipeline's `pipelineStatus`, the summaries and
  their status filter, the status list's order, range and cursors, the range and day buckets of the
  trends and metrics, the runtime fallback, RDF `prov:startedAtTime`, and the run search document.
- The pipeline's search document takes a written run only when it is the latest run. Every
  written run still returns `ENTITY_UPDATED`, so its change event and alerts are unchanged.
- `timestamp` stays the key: upserts, deletes, RDF and search document ids, and the tie-break.
  The summary's `lastRunTime` keeps its rule from #39307 (the run's end, else its tasks' times) and
  falls back to `startTime` before the key, so a queued run shows when it was queued.
  `startTs` and `endTs` on the status list bound the start; `minTimestamp` and `maxTimestamp`
  bound the key, for a client that finds a run by its key (OpenLineage).
- The OpenLineage connector sends its run's earliest step start, since steps are read in any order.
- The Airflow connectors (database, REST API and MWAA) send `startTime` as the DAG run's start date, or
  its queued time while it waits, and `endTime` as its end date. A run queued now ranks above the
  previous run before any task starts.
- A run stays until someone deletes it by its key (`DELETE /v1/pipelines/{fqn}/status/{timestamp}`)
  or its pipeline is hard-deleted, which deletes all its runs, directly or through its service's
  recursive delete. The Data Retention app does not clean pipeline runs: their history is kept for
  the pipeline's lifetime.
- Runs are keyed by the pipeline's id, so a pipeline created under a deleted one's name starts with
  no runs. Creating a pipeline no longer purges rows under its FQN hash (it did in
  ADR:2026-12-11-a-new-pipeline-never-inherits-runs-left-under-its-name).
- The 2.1.2 data migration (v212) moves every run of an existing pipeline into the table, setting
  `startTime` from its tasks on the way. The database copies and rewrites each batch with
  `INSERT ... SELECT`, so no run is read into the server and a run's size cannot exhaust the heap
  of the migrate command. It moves the runs under each pipeline's FQN hash, so runs
  a deleted pipeline left under the name of one that exists now move with it; runs under a name no
  pipeline holds stay in `entity_extension_time_series`, never read.

## Consequences
- A failed backfill run written today becomes the pipeline's latest status, in the UI and in the
  summary's status filter.
- A run with no `startTime` and no task that started ranks by its key, as before. Connectors that
  send the run's own start time rank exactly; the rest rank by their earliest task.
- Changing the rule means changing the generated column, `PipelineStatusUtils.runStartTime` and
  the move migration together.
- The table grows with each pipeline's history; a migration on it costs only pipeline runs.
- Revisit if every connector sends `startTime`: the fallback to task starts and to `timestamp`
  could then go.
