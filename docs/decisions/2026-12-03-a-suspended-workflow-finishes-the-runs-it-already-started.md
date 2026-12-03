# A suspended workflow finishes the runs it already started

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial); v2 2026-12-03 (no run recorded for a suspended trigger start, manual start refused)
- **Deciders:** yan-3005
- **Guard:** `WorkflowSuspendOpenTasksIT`
- **Related:** ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains, `WorkflowHandler.suspendWorkflow`, `FilterEntityImpl`, `FetchEntitiesImpl`,
  `WorkflowDefinitionRepository.postDelete`, `WorkflowDefinitionRepository.postRestore`

## Context

Suspending a workflow suspended its trigger definitions together with their running instances. An
approval run lives in a child process of the trigger instance, so when a reviewer decided an open
task the child ran its remaining nodes (the status write, a rollback), then failed to end into its
suspended parent. The entity change was kept, the task was closed as Cancelled, the API answered
409, and the run stayed open forever. A soft delete removed the deployed workflow, so an open task
was decided without the rest of the run: a rejection rolled nothing back and a later stage never
opened. Lifecycle playbooks suspend the workflow they replace, which put every open task of that
workflow in this state.

## Decision

1. Suspending a workflow suspends its main definition only. Its trigger definitions stay active,
   because an approval run is a call activity of a trigger run and Flowable refuses to end a call
   activity whose parent run or parent definition is suspended. While the main definition is
   suspended, the trigger's filter (and a periodic trigger's fetch) starts no new run; a run already
   open keeps going, so its tasks can be approved or rejected and the run finishes as the workflow
   defines. A trigger run that starts while the workflow is suspended starts nothing and is not
   recorded as a run of the workflow, and a manual start (`triggerWorkflow`, `triggerByKey`) is
   refused. Suspending or resuming also reactivates trigger definitions and runs an earlier server
   suspended.
2. A soft delete suspends the workflow the same way and keeps its deployment, so its open runs can
   finish. Only a hard delete removes the deployment and its runs.
3. Restoring a soft-deleted workflow resumes it unless it was suspended before the delete. A
   workflow soft-deleted by an earlier server has no deployment left and is deployed again.

## Consequences

- An open approval task of a suspended or soft-deleted workflow resolves normally: approve applies
  the workflow's approve path, reject its reject path (rollback included), and a multi-stage run
  opens its next stage.
- A suspended workflow can still write to entities through runs that were open when it was
  suspended. Stopping those runs needs a hard delete.
- Runs a soft delete on an earlier server already removed cannot be recovered; their tasks keep the
  direct resolution fallback.
