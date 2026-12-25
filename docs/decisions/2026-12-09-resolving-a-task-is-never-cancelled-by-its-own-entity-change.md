# Resolving a task is never cancelled by the entity change it causes

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial) · v2 2026-12-15 (a close from outside a resolution and the
  resolution never act on one task at once, on any server: both hold the task's database lock, and
  the close waits for the resolution; a run a parent's change started yields to the reviewer) ·
  v3 2026-12-16 (guard automatic supersession and cleanup of parallel approval tasks) ·
  v4 2026-12-21 (the task's lock is the row lock `WorkflowUnit` takes in the resolution's own unit
  of work, after the subject's workflow guard row, so no advisory lock and no extra connection; a
  termination waits for a reviewer instead of refusing at once)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `TaskChangeEventIT` (`approvingAnEntityApprovalTaskRecordsOnlyTheApproval`,
  `rejectingAnEntityApprovalTaskRecordsOnlyTheRejection`,
  `rejectingAnEntityUpdateRecordsOnlyTheRejection`,
  `sendingAnEntityBackToDraftCancelsItsOpenApprovalTask`); `WorkflowDefinitionResourceIT`
  (`test_aContractApprovalNeedingTwoVotesRecordsOnlyTheDecidingOne`,
  `test_aTransitionThatLeavesReviewWithoutAnOutcomeStillClosesTheTask`,
  `test_anApprovalThatSetsTheStatusAfterAParallelGatewayRecordsOnlyTheDecision`,
  `test_closingOneOfParallelApprovalsClosesItsSibling`); `WorkflowUnitTest`
  (`aCloseTheResolutionAsksForSkipsTheTaskItDecided`,
  `aCloseTheResolutionAsksForRunsWhenItLeavesTheTaskOpen`,
  `aResolutionOfATaskCancelledSinceItWasReadIsRefused`,
  `aRunLocksATaskOpenedWhileItWaitedForTheOthers`); `LockPlanTest`; `WorkflowTaskCloserTest`;
  `DerivedTaskAssigneesIT` (`glossaryReviewerChange_leavesAnApprovalBeingResolvedToItsReviewer`,
  `termEdit_supersedesAnApprovalOnlyAfterTheResolutionInProgressEnds`,
  `resolve_waitsForAnotherServerSupersedingTheApprovalAndIsRefusedOnceItIsCancelled`,
  `close_waitsForAReviewerResolvingTheTaskAndIsRefusedOnceTheyApprove`,
  `terminate_isRefusedWhileAnotherServerResolvesTheRunsApprovalAndEndsItOnceThatEnds`);
  `WorkflowInstanceTerminatorTest`
  (`theOpenTasksAreLockedBeforeTheDeleteSoNoReviewerDecidesOneUnderIt`,
  `aTaskOpenedWhileTheTerminationWaitedIsLockedAndClosedToo`); `CreateTaskTest`
  (`aPriorApprovalAReviewerDecidedSinceItWasListedKeepsItsRun`); `WorkflowCommandTransactionIT`
  (`anApproveRacingANewerRunsSupersedeEndsWithOneOutcome`,
  `anApproveRacingAnAdminTerminateEndsWithOneOutcome`,
  `anEditDuringAnApproveIsWrittenAtOnceAndLeavesTheApprovalDecided`);
  `AIRegistryApprovalIT.laterAutomaticEventSupersedesOnlyItsEarlierReview`
- **Related:** #40150; ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it;
  ADR:2026-10-13-a-memory-conflict-opens-a-review-task-and-approving-it-supersedes-the-disputed-memory
  (the same rule for memory reviews, item 6); ADR:2026-12-09-derived-task-assignees-follow-the-entity
  (runs a parent's change starts)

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
- `TaskWorkflowHandler.resolveTask` runs the whole resolution, the workflow step it completes and
  the entity change that step applies, in one unit of work, through `WorkflowUnit`. The unit locks
  the subject's workflow guard row
  (ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first), then the task row (`SELECT
  ... FOR UPDATE`), and reads the task again under the locks. It refuses with 409 a task Cancelled, or moved to another status, since the
  caller read it, so a task closed while the resolution waited keeps its Cancelled status.
- A close the resolution itself asks for, on its own thread, such as the close
  `TaskRepository.closeApprovalTasksForEntity` makes when the step takes the entity out of review,
  waits until the resolution's body ends. Then it runs only if the task is still undecided. A
  resolution that records an outcome is never preceded by a Cancelled update. A resolution that
  records none still leaves the task closed, as before: a custom transition with no resolution
  type whose workflow takes the entity out of review. A resolution that fails rolls back with the
  closes it deferred. Every close deferred during one resolution runs, in the order deferred, each
  reading the task again.
- Every other close takes the same row locks, in the same unit as the change that asks for it, on
  any thread and any server: the node the engine runs on its own thread after a parallel gateway, a
  newer run superseding the approval, a status change made directly, a change request closing its
  review task, a user or reconciler closing a task and ending its run, and the close of the tasks
  of a run that is terminated or ended. It waits until the resolution commits, reads the task again
  and closes it only if it is still undecided. A reviewer's decision recorded first stands, and
  the run that carries it finishes and keeps its status. A user's close of a task decided meanwhile
  is refused with 409. Closing a terminated run's tasks leaves an approval task its reviewer
  approved: Approved stays non-terminal only for an access request, which is still to be fulfilled.
- Every unit locks in one order (`LockPlan`): the subjects' guard rows by entity type, then id,
  then tasks by id. A unit that would lock a new subject after it holds a task row is refused
  before it waits, so two units never wait on each other in a cycle. The locks are the unit's own
  row locks, held on its transaction's connection until it commits or rolls back: no advisory lock
  and no extra connection. A request thread waits up to 5 seconds a try, three tries within 15
  seconds, then answers 503. An engine job waits up to 10 seconds a try, four tries within a
  minute, then fails and the engine retries it.
- An admin's termination (`WorkflowInstanceTerminator`) locks the guard row of the run's entity
  before it writes anything, then every open task of the run, and their subjects, lists them again once it holds them and locks any task the run opened while it
  waited, then deletes the process and closes the tasks in the same unit. A run's open tasks
  include those of its parallel branches, found through the run: Flowable keeps each task's id as
  a process-wide variable, which the branches overwrite. A reviewer resolving one of them is waited
  for. A wait that runs out answers 409, or 202 with a stop request for a periodic batch run, and
  the run keeps running. A delete that fails leaves the run and its tasks open.
- A superseded run is ended holding its tasks still open in other branches, so a reviewer resolving
  one finishes first and the decision stands; the tasks still open are then closed with the run.
  The supersede ends a prior run only while its task is still Cancelled, and a change request ends
  its review run only while no reviewer decided the task.
- A run that a parent's change started (v2) yields, ending without a task (or closing the one it
  opened), when the asset's review was decided after its trigger let it start, or when this thread
  is resolving the approval it supersedes. It checks before opening its task and again after the
  supersede, which waits for a reviewer resolving that approval elsewhere. The trigger already
  leaves a decided asset alone; this is the same rule read again at the step. Any newer run whose
  new approval was cancelled while it superseded, by a reviewer's decision taking the asset out of
  review, ends without a task instead of waiting on it.

## Consequences
- Resolving an approval task records one task update with its outcome, and the entity's own status
  change still records its own event.
- The deferred close lives on the resolving thread only. Any other thread, on this server or
  another, sees the resolution through its row locks: it waits for the resolution to commit, then
  finds the outcome recorded and leaves it.
- An edit of the asset made while a reviewer resolves its approval is written without waiting
  for the resolution, as any concurrent edit is: it never takes the guard row. An approval close
  it asks for after it committed, such as a status change out of review, waits for the
  resolution, so that edit's response returns once the resolution has committed; the run its
  change starts waits for the resolution too. When the decision
  takes the asset out of review, it cancels the new run's approval too, and that run ends without a task (v2): the
  reviewer's decision stands over the edit, and the edit gets no review of its own. A vote short
  of its threshold leaves the approval open, and the newer run supersedes it as before.
- A run a parent's change started that yields to a resolution which leaves the approval open (a
  vote short of its threshold) does not move that approval to the new reviewers: the assignee
  refresh leaves tasks whose run restarts to that run. The next change to the parent moves it.
- Two reviewers resolving one task, on one server or two, take turns; the second is refused with
  409 when the first decided it. A termination waits up to its request budget instead of being
  refused at once, so an admin may wait a few seconds for a reviewer to finish.
- Memory reviews keep their own `MemoryConflictResolution.DECIDING` guard. It is keyed on the memory
  being decided and guards the memory supersede hook, not the task close, so it was left as is.

## Amendment (v3, 2026-12-16)

An automatic approval can supersede an earlier event run of the same workflow on the same asset.
It ends the earlier run only when its guarded close actually cancels that run's open approval.
A reviewer who has already decided the task keeps that outcome.

When an entity leaves review and the catalog commits a cancellation, the service ends the process
waiting on that task. Cleanup checks each sibling approval again under its own task lock. A
parallel reviewer can therefore finish a decision that was in progress when cleanup listed the
siblings. An approval still open after that check is cancelled. See
ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it.
