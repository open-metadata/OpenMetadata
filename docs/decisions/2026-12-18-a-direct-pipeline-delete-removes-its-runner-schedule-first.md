# A direct pipeline delete removes its runner schedule before its rows

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** @manerow
- **Guard:** `IngestionPipelineRepositoryTest` (`aDirectHardDeleteWithTheRunnerDownFailsBeforeThePipelineIsRemoved`, `aDirectHardDeleteReachesTheRunnerOnce`, `postDeleteTearsDownACascadeDescendantAndToleratesTheRunnerBeingDown`, `preDeleteLeavesTheRunnerAloneOnSoftDeleteAndInsideACascade`, `aForceDeleteWithTheRunnerDownStillDeletesAndReportsTheSkippedCleanup`), `K8sPipelineClientTest`
- **Related:** #41010, ADR:2026-10-29-deleting-a-pipeline-dag-stops-its-active-run

## Context

A hard delete committed the pipeline's rows first and only then, in `postDelete`, asked the
runner (Airflow DAG, Kubernetes CronJob) to remove the schedule. When that call failed, nothing
could undo the commit: the pipeline was gone, its schedule kept running, and nothing in
OpenMetadata knew about it any more. The Kubernetes client made it silent as well, by returning a
500 response that the repository never reads.

## Decision

- `EntityRepository.preDelete` receives `hardDelete`. It runs before the entity's rows are
  removed, on a direct delete and for each cascade descendant, and a throw from it keeps the
  entity.
- `IngestionPipelineRepository` removes the runner schedule in `preDelete` on a hard delete outside
  a cascade (`isInHardDeleteCascade`). When the runner cannot do it,
  the delete of a deployed pipeline fails and can be retried; `postDelete` then leaves the runner
  alone.
- Exceptions to "a failure keeps the pipeline", where an unreachable runner is tolerated and the
  schedule may be left behind, with a warning: force delete, and descendants of a cascade (a
  service or test suite delete). A cascade runs `preDelete` inside its transaction, so its
  teardown stays in `postDelete`, after the commit.
- A runner client reports a failed delete by raising `IngestionRunnerUnavailableException`. The
  repository ignores the response object, so a failure response reads as a success.

## Consequences

- A direct delete can no longer leave a schedule running for a pipeline that is gone.
- If the schedule is removed and the row delete then fails, the pipeline stays with no schedule
  until it is redeployed. That is visible and recoverable, unlike an orphaned schedule.
- A cascade with the runner down can still leave schedules behind. Removing those needs a cleanup
  that compares the runner's schedules with the pipelines; add one if it happens in practice.
- With the runner deletion ahead of the commit, a runner that refuses a delete could now simply
  fail it; ADR:2026-10-29-deleting-a-pipeline-dag-stops-its-active-run names that as the
  condition to revisit its choice.
