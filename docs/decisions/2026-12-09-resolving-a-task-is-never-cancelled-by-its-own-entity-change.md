# Resolving a task is never cancelled by the entity change it causes

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `TaskChangeEventIT` (`approvingAnEntityApprovalTaskRecordsOnlyTheApproval`,
  `rejectingAnEntityApprovalTaskRecordsOnlyTheRejection`,
  `rejectingAnEntityUpdateRecordsOnlyTheRejection`,
  `sendingAnEntityBackToDraftCancelsItsOpenApprovalTask`); `WorkflowDefinitionResourceIT`
  (`test_aContractApprovalNeedingTwoVotesRecordsOnlyTheDecidingOne`,
  `test_aTransitionThatLeavesReviewWithoutAnOutcomeStillClosesTheTask`,
  `test_anApprovalThatSetsTheStatusAfterAParallelGatewayRecordsOnlyTheDecision`);
  `TaskResolutionScopeTest`
- **Related:** #40150; ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it;
  ADR:2026-10-13-a-memory-conflict-opens-a-review-task-and-approving-it-supersedes-the-disputed-memory
  (the same rule for memory reviews, item 6)

## Context
When an entity leaves review (In Review to Approved or Rejected, or anything to Draft), the entity
repository closes the entity's open approval task as Cancelled, so the task does not stay open after
a status change made outside it. Resolving an approval task causes exactly such a change. The
resolve call completes the workflow's approval step, and the step's next node sets the entity
status inside that same call. The close therefore found the task still Open and cancelled it. Only
after that did the resolver record the real outcome. Every approval resolution recorded two task
updates: Cancelled, carrying a comment like "Approved the data contract", then Approved or Rejected.
Alerts on tasks sent both, and recipients read the first one as their request being cancelled. The
rollback that rejecting an update runs takes the same path.

The close predates workflow-managed tasks. Before 2.0, a task only had Open and Closed, so the
close was harmless. The 2.0 task model maps it to Cancelled.

## Decision
- `TaskWorkflowHandler.resolveTask` opens a `TaskResolutionScope` for the task around the whole
  resolution. That includes the workflow step it completes and the entity change it applies.
- While a task is in scope, `TaskRepository.closeApprovalTaskForEntity` defers closing it to the
  end of the resolution. Then the task is closed only if it is still open. A resolution that
  records an outcome is never preceded by a Cancelled update. A resolution that records none still
  leaves the task closed, as before: a custom transition with no resolution type whose workflow
  takes the entity out of review, or a resolution that fails after the workflow step completed.
- A close made outside any resolution re-reads the task and closes it only if it is still open, so
  it never overwrites an outcome committed since the task was looked up. Once cancellation commits,
  it also ends the process waiting on that task under
  ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it.
- The scope is held per server, not per thread. A workflow step that the engine runs on its own
  thread while the resolution is in progress, such as the node after a parallel gateway (async by
  default), defers its close too.
- Every other open approval task is closed as before, whether it is left behind by a newer run, by
  an edit that sends the entity back to Draft, or by a status change made directly.

## Consequences
- Resolving an approval task records one task update with its outcome, and the entity's own status
  change still records its own event.
- The scope lives in memory on the server running the resolution. A workflow step that another
  server's job executor runs before this one records the outcome can still cancel the task first.
  This needs a custom workflow with an async node after the approval, and that node picked up on a
  different server within the resolve call. Closing that gap needs the workflow run id carried on
  every entity write: the run id on the write's actor, the actor on the entity updater, and a public
  patch that takes it. It was not done, because it widens the core write path for every entity and
  has no equivalent on 2.0.
- Memory reviews keep their own `MemoryConflictResolution.DECIDING` guard. It is keyed on the memory
  being decided and guards the memory supersede hook, not the task close, so it was left as is.
