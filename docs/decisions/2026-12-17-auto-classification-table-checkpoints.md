# Auto Classification resumes from completed table checkpoints

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial) · v2 2026-12-22 (UI run history and replacement status) · v3 2026-12-22 (table-only API and shared status handling) · v4 2026-12-22 (live table totals) · v5 2026-12-22 (terminal result handoff) · v6 2026-12-23 (terminal status retry)
- **Deciders:** #39688 implementation owner
- **Guard:** `IngestionPipelineCheckpointIT`, `test_classification_workflow.py`, `MetadataAgentsView.browser.test.tsx`, and `useMetadataAgents.test.ts`
- **Related:** [#39688](https://github.com/open-metadata/OpenMetadata/issues/39688), [#39690](https://github.com/open-metadata/OpenMetadata/pull/39690)

## Context

A replacement classification runner can repeat expensive sampling and tag writes for tables that
already finished. Ingestion, the server and the UI need a common meaning for saved completion and
reported recovery. The implementation reuses entity extensions, pipeline status authorization,
batched table discovery and the existing progress stream.

## Decision

Enable checkpoints for database Auto Classification with a pipeline FQN, an explicit run UUID and
the metadata REST sink. This includes sampling-only configurations. Store one entity extension
per pipeline UUID and table UUID, under `ingestionPipeline.checkpoint.table.<tableUUID>` with
schema `ingestionPipelineCheckpoint`. Its payload contains `runId` and warning counts by enabled
step. A successful write replaces that table's previous marker. Lookup returns only markers
matching the requested run UUID. Separate pipelines have independent markers for the same table.
Reads use pipeline `VIEW_ALL` permission and writes use `EDIT_INGESTION_PIPELINE_STATUS`.

Save a marker after a table returns a result without new recorded step errors and, when enabled,
with an available classification model. Preserve existing warning severity. A recovered table
restores one successful record for each enabled step and its saved warning counts. Retry every
table without a matching marker. Errors from earlier attempts do not affect the verdict after a
successful retry. Errors that occur again contribute through the existing success thresholds.
A marker preserves warning counts only. It cannot reconstruct individual messages or stack traces.

Look up markers during discovery batches, which default to 50 tables. Limit each lookup request
to 100 IDs and attempt one save per successful table. Checkpoint requests use a three-second
connection timeout, a five-second read timeout and no HTTP retries. These bounds keep optional
checkpoint traffic from delaying ordinary work for the client's usual retry budget. Log failures
and continue processing. A failed lookup replays that batch, and a failed save leaves the table
eligible for replay. Always attempt subsequent saves after failures.

Recovery requires the replacement to receive the same pipeline identity and run UUID. Assume one
active writer per pipeline. A fresh UUID starts a new run. These rules do not provide mutual
exclusion or guarantee that a deployment launcher preserves the UUID across replacements.

The UI shows the current attempt's table progress, including recovered tables, and a separate
recovered count with an explanatory tooltip. Progress can fall after restart and rise as batches
are rediscovered. The recovered count describes skipped work without declaring a recovery phase.

## Consequences

Storage grows with pipeline/table pairs rather than attempts. No per-run checkpoint history is
kept. A crash after catalog writes and before the marker acknowledgment can repeat work. A lost
acknowledgment or unavailable checkpoint service can also cause replay. Overlapping writers can
overwrite newer markers, so concurrent-run coordination requires a separate design. Additional
traffic is one lookup per discovery batch and one write per successful table under healthy
conditions. Failure delays accumulate per attempted request within the configured timeout bounds.

## Amendment (v2, 2026-12-22)

The classification UI caps each of its two in-memory lists at 100 run IDs per pipeline. One
tracks superseded runs to reject late progress. The other tracks non-queued runs seen during
terminal status reconciliation so a refresh that lists a known older run first can preserve the
confirmed result. The caps bound memory in a long-lived view. Checkpoint lookup separately
accepts up to 100 table IDs per request.

During initialization, the replacement runner attempts to write `Running` for the same run UUID.
For checkpoint-enabled classification, a successful write clears `endDate`. When execution
begins, the runner attempts to send `DISCOVERY` with its wall-clock timestamp. The UI uses an
accepted `DISCOVERY` for the current run UUID after a terminal state, or while tracking a
replacement, as the lower bound for the replacement's `endDate`.

The reconciled row must match the pipeline FQN and run UUID and have a terminal state. When the UI
records a replacement boundary, the row must also have an `endDate` at or after that `DISCOVERY`.
The row can retain its original `timestamp` and `startDate`.
The UI ignores same-run `DISCOVERY` events at or before the last accepted event for that run.
Both checks compare wall-clock timestamps. Clock skew can cause the UI to ignore a
replacement discovery or accept an earlier terminal row whose `endDate` meets the time boundary.

## Amendment (v3, 2026-12-22)

Checkpoint requests target tables. Under `/{pipelineFqn}/checkpoints/{runId}`, the lookup is
`POST /lookup` with `entityIds`, and the write is `PUT /{tableId}`. The write validates warning
counts against the checkpoint schema. Saved counts remain readable after a pipeline configuration
change. Recovery restores counts for the steps enabled in the current attempt.

The shared ingestion status writer now clears an existing row's `endDate` when writing `Running`.
It preserves the row's start timestamp and records a new end time when the run finishes.

## Amendment (v4, 2026-12-22)

Live progress counts tables when the fetcher hands them off or checkpoint lookup restores them.
Each database contributes a rolling estimate that reconciles to the eligible tables it yielded
or recovered. Incomplete discovery hides the total. The ETA uses fresh work for its processing
rate. Checkpoint eligibility and the pipeline verdict use actual processing outcomes.

## Amendment (v5, 2026-12-22)

The classification UI retains one list of up to 100 superseded run IDs per pipeline to reject
late progress. Parent refreshes can update a confirmed run from its matching terminal row.
When that row appears first, the UI resumes using the parent status list. A successor event
can hand off the view sooner. Runner timestamps cannot reliably order runs across hosts.
A parent refresh whose list starts with a different run can leave the earlier run visible if
the stream missed the successor. A page reload rebuilds the view from the persisted status list.

## Amendment (v6, 2026-12-23)

After `PIPELINE_COMPLETE`, the classification card requests the saved verdict. If the current
attempt is still unconfirmed, it retries after 500 ms, then 1,500 ms, then 3,000 ms. Each delay
starts after the preceding read settles. The last retry covers brief outages beyond the first
two delays. If no read confirms the verdict, a later refresh can still reconcile it.
