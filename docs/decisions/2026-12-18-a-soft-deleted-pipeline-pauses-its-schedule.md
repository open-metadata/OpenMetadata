# A soft-deleted ingestion pipeline pauses its schedule and a restore resumes it

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IngestionPipelineRepositoryTest#softDeleteAndRestorePauseAndResumeTheScheduleButKeepTheStoredFlag`, `#aPauseThatReachesTheRunnerAfterARestoreHasResumedIsUndone`, `#aPipelineFlippedDuringEveryCallStopsAfterTheLastPass`
- **Related:** open-metadata/OpenMetadata#31842

## Context

Since #31842 a soft delete leaves a pipeline's DAG on the runner, because a restore has no way to
redeploy it. Nothing paused the DAG either, so a soft-deleted pipeline kept running on schedule.
Its service is usually soft-deleted with it, so every run failed looking up the service, about one
in ten of all failed runs in a large fleet we measured.

## Decision

A soft delete pauses the pipeline's schedule and a restore resumes it, through the runner's
existing pause (`toggleIngestion`), handed a copy of the pipeline so the stored `enabled` flag keeps
saying whether the user wants it running. Only a deployed, enabled pipeline is touched, and never
one whose runner name belongs to another deployed pipeline. Both the direct soft delete and a
service's cascade reach `softDeleteAdditionalChildren`; restores reach `postRestore`. The runner
call runs once the change is written (after the commit when it runs in a transaction, as a
restore does) and is best effort: a runner that is down leaves the schedule as it was
and never fails the delete or the restore.

A cascade runs the hooks again for pipelines already deleted or restored, so every runner must set
the schedule from the flag it is given. Airflow and Argo already did; the Kubernetes client flipped
the CronJob's current state, so it now sets `suspend` from the flag too. The pipeline is loaded
after the commit, so a restore that also disables it keeps it paused. A pause only applies to a
pipeline that is still deleted when it is loaded, and a resume to one that is not, so a late call
from an earlier request is skipped. One already at the runner can still land after a later
delete or restore's own call, so once a call is sent the pipeline is loaded again and, if its
deleted state changed meanwhile, the schedule is set to match it. A call reported as failed counts,
since a timed-out call may still be applied. The correction is checked the same way, up to three
passes in all, so only a pipeline deleted and restored again on every pass can still end wrong.

## Consequences

A soft-deleted pipeline stops running and stops recording failed statuses. A pipeline whose pause
failed (runner down) keeps running as before, and its restore resumes a schedule that was never
paused, which changes nothing. On Kubernetes, a toggle whose CronJob had drifted from the stored
flag now follows the flag instead of flipping the CronJob. Deleting a service makes one runner call
per pipeline on the request, as a hard delete already does; running them in the background would let
a quick restore race the pause. A hybrid runner older than this change may still flip the schedule
on a repeated call. A resume that fails on restore leaves the schedule paused while the pipeline
shows as enabled; redeploying the pipeline fixes it. Pipelines soft-deleted before this change are
not paused until they are restored or deleted again. A hard delete still removes the DAG.
