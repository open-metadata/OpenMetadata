# Resolving a task is never cancelled by the entity change it causes

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `TaskChangeEventIT` (`approvingAnEntityApprovalTaskRecordsOnlyTheApproval`,
  `rejectingAnEntityApprovalTaskRecordsOnlyTheRejection`,
  `rejectingAnEntityUpdateRecordsOnlyTheRejection`,
  `sendingAnEntityBackToDraftCancelsItsOpenApprovalTask`); `TaskResolutionScopeTest`
- **Related:** #40150; ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it

## Context
When an entity leaves review (In Review to Approved or Rejected, or anything to Draft), the entity
repository closes the entity's open approval task as Cancelled, so the task does not stay open after
a status change made outside it. Resolving an approval task causes exactly such a change. The
resolve call completes the workflow's approval step, and the step's next node sets the entity
status, synchronously and inside that same call. The close therefore found the task still Open and
cancelled it. Only after that did the resolver record the real outcome. Every approval resolution
recorded two task updates: Cancelled, carrying a comment like "Approved the data contract", then
Approved or Rejected. Alerts on tasks sent both, and recipients read the first one as their
request being cancelled. The rollback that rejecting an update runs takes the same path.

The close predates workflow-managed tasks. Before 2.0, a task only had Open and Closed, so the
close was harmless. The 2.0 task model maps it to Cancelled.

## Decision
- The task a request is resolving belongs to its resolver until that call returns.
  `TaskWorkflowHandler.resolveTask` opens a `TaskResolutionScope` for the task around the whole
  resolution. That includes the workflow step it completes and the entity change it applies.
- `TaskRepository.closeApprovalTaskForEntity` skips the task in scope. Every other open approval
  task is still closed as before, whether it is left behind by a newer run, by an edit that sends
  the entity back to Draft, or by a status change made directly.
- The scope names one task and is bound to the resolving thread. Nothing is persisted.

## Consequences
- Resolving an approval task records one task update with its outcome, and the entity's own status
  change still records its own event.
- A workflow step that runs after the approval asynchronously, on an engine thread, is outside the
  scope. No step on the approval path runs that way today. If one ever does, its status change races
  the resolver as it did before, and the guard tests above catch it only if the step is in the
  seeded metric approval workflow.
- Carrying the workflow run id on every entity write would remove that limit. It needs the run id
  on the write's actor, the actor on the entity updater, and a public patch that takes it. It was
  not done, because it widens the core write path for every entity and has no equivalent on 2.0.
