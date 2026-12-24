# A suspended workflow finishes the runs it already started

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial); v2 2026-12-03 (no run recorded for a suspended trigger start, manual start refused); v3 2026-12-04 (signal delivery skips a suspended workflow, soft delete with no open run undeploys, change request runs end on soft delete)
- **Deciders:** yan-3005
- **Guard:** `WorkflowSuspendOpenTasksIT`
- **Related:** ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains, `WorkflowHandler.suspendWorkflow`, `WorkflowSignalDispatcher`, `FilterEntityImpl`,
  `FetchEntitiesImpl`, `ChangeRequestDelivery`, `WorkflowDefinitionRepository.postDelete`, `WorkflowDefinitionRepository.postRestore`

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
   refused. Signal delivery treats a start event of a suspended workflow's trigger as suspended: an
   entity event starts no trigger run, and a change request finds no listener, so its delivery is
   retried and the resume requeues it. Suspending or resuming also reactivates trigger definitions
   and runs an earlier server suspended.
2. A soft delete with open runs suspends the workflow the same way and keeps its deployment, so
   those runs can finish. With no open run it removes the deployment, as before. Only a hard delete
   removes open runs. A soft delete still cancels the workflow's change requests and ends their
   review runs: a request cannot be applied by a workflow that no longer exists.
3. Restoring a soft-deleted workflow resumes it unless it was suspended before the delete. A
   workflow with no deployment left (no open run at the delete, or deleted by an earlier server) is
   deployed again.

## Consequences

- An open approval task of a suspended or soft-deleted workflow resolves normally: approve applies
  the workflow's approve path, reject its reject path (rollback included), and a multi-stage run
  opens its next stage.
- A suspended workflow can still write to entities through runs that were open when it was
  suspended. Stopping those runs needs a hard delete.
- Runs a soft delete on an earlier server already removed cannot be recovered; their tasks keep the
  direct resolution fallback.
