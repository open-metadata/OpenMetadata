# A killed ingestion run ends FAILED, recorded by the server after the kill succeeds

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** ulixius9
- **Guard:** `IngestionPipelineRepositoryTest` (`killRecordsTheRunStillGoingAsFailed`, `failedKillLeavesTheRunGoing`, `killStillSucceedsWhenRecordingARunFails`)
- **Related:** [#34148](https://github.com/open-metadata/OpenMetadata/issues/34148), [#39627](https://github.com/open-metadata/OpenMetadata/pull/39627)

## Context

`POST /ingestionPipelines/kill/{id}` only forwarded the kill to the orchestrator. A killed workflow
usually dies before it can report its end, so its run stayed `running` forever and repeated kills
never fixed it.

## Decision

When the orchestrator accepts a kill (2xx) of an ingestion pipeline, the server records each recent
run that has not finished as `failed`, with `endDate` set to the kill time, written through
`addPipelineStatus` so the search index and lifecycle handlers see it. A non-2xx kill writes
nothing, since the run may still be going. A failed status write is logged per run and does not
change the kill response.

Killed ingestion runs end `failed`, not `stopped`, because that is what Airflow already reports for a
killed run. App runs stopped through `AppResource` keep ending `stopped`.

## Consequences

A killed run no longer looks in progress, and it counts as a failure in run history and alerts.
Unifying ingestion and app kills on one state would need this record superseded and the Airflow
behaviour reconciled.
