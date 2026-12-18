# Resolving a task is never cancelled by the entity change it causes

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial) · v2 2026-12-15 (a close from outside a resolution and the
  resolution never act on one task at once, on any server: both hold the task's database lock, and
  the close waits for the resolution; a run a parent's change started yields to the reviewer) ·
  v3 2026-12-16 (the task lock and the deferred close are replaced by one transaction:
  ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `TaskChangeEventIT` (`approvingAnEntityApprovalTaskRecordsOnlyTheApproval`,
  `rejectingAnEntityApprovalTaskRecordsOnlyTheRejection`,
  `rejectingAnEntityUpdateRecordsOnlyTheRejection`,
  `sendingAnEntityBackToDraftCancelsItsOpenApprovalTask`); `WorkflowDefinitionResourceIT`
  (`test_aContractApprovalNeedingTwoVotesRecordsOnlyTheDecidingOne`,
  `test_aTransitionThatLeavesReviewWithoutAnOutcomeStillClosesTheTask`,
  `test_anApprovalThatSetsTheStatusAfterAParallelGatewayRecordsOnlyTheDecision`);
  `TaskResolutionScopeTest`; `WorkflowTaskCloserTest`; `DerivedTaskAssigneesIT`
  (`glossaryReviewerChange_leavesAnApprovalBeingResolvedToItsReviewer`,
  `termEdit_supersedesAnApprovalOnlyAfterTheResolutionInProgressEnds`,
  `termEdit_supersedesAnApprovalAnotherServerResolvesOnlyAfterThatResolutionEnds`,
  `resolve_waitsForAnotherServerSupersedingTheApprovalAndIsRefusedOnceItIsCancelled`,
  `close_waitsForAReviewerResolvingTheTaskAndIsRefusedOnceTheyApprove`,
  `terminate_isRefusedWhileAnotherServerResolvesTheRunsApprovalAndEndsItOnceThatEnds`);
  `WorkflowInstanceTerminatorTest`
  (`aTaskAReviewerIsStillResolvingRefusesTheTerminationAndKeepsTheProcess`);
  `CreateTaskTest` (`aPriorApprovalAReviewerDecidedSinceItWasListedKeepsItsRun`,
  `aRunContinuingInsideAResolutionSupersedesAPriorBeingResolvedOnceThatResolutionEnds`);
  `TaskWorkflowHandlerTest`
  (`testResolutionRefusesATaskANewerRunCancelledAfterTheRequestReadIt`)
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
- `TaskWorkflowHandler.resolveTask` opens a `TaskResolutionScope` for the task around the whole
  resolution. That includes the workflow step it completes and the entity change it applies.
- While a task is in scope, `TaskRepository.closeApprovalTaskForEntity` defers closing it to the
  end of the resolution. Then the task is closed only if it is still open. A resolution that
  records an outcome is never preceded by a Cancelled update. A resolution that records none still
  leaves the task closed, as before: a custom transition with no resolution type whose workflow
  takes the entity out of review, or a resolution that fails after the workflow step completed.
- A close made outside any resolution re-reads the task and closes it only if it is still open, so
  it never overwrites an outcome committed since the task was looked up.
- The scope is held per server, not per thread. A workflow step that the engine runs on its own
  thread while the resolution is in progress, such as the node after a parallel gateway (async by
  default), defers its close too.
- Every other open approval task is closed as before, whether it is left behind by a newer run, by
  an edit that sends the entity back to Draft, or by a status change made directly.
- A close made from outside the task's resolution (v2) and the resolution never act on the task at
  once, on any server. That covers a newer run of the same workflow superseding the approval, the
  close an entity's status change makes when no resolution on this server defers it, a change
  request closing its review task, a user or reconciler closing a task and ending its run, and the
  close of the tasks of a run that is terminated or ended. An admin's termination holds every open
  task of the run, in id order, across the delete of its process, and is refused with 409 while a
  reviewer is still resolving one after the wait. It reads the open tasks again once it holds them:
  a task the run opened while it waited is held and closed too. It reads them three times at most
  (`TaskResolutionScope.HOLD_AS_READ_ATTEMPTS`); tasks still changing after that refuse the
  termination with 409, as a resolution in progress does. A run's open tasks include those of its parallel branches,
  found through the run: Flowable keeps each task's id as a process-wide variable, which the
  branches overwrite. A superseded run is ended holding its tasks still open in other branches, so
  a reviewer resolving one finishes first and the decision stands; the tasks still open are then
  closed with the run, once its process is deleted. A delete that fails leaves the run and those
  tasks open, and a run whose tasks another server still resolves, or whose tasks keep changing
  after three reads, keeps running.
  Both hold the task's lock (`TaskLocks`): a database advisory lock keyed on the task id (MySQL
  `GET_LOCK`, PostgreSQL `pg_advisory_lock`) that every server sharing the database sees, so it
  needs no table. The resolutions of a task on one server take it once, from the first one's start
  to the last one's end. A resolution waits up to 30 seconds for it, before it completes any
  workflow step, and a close waits as long for the resolutions in progress
  (`TaskResolutionScope.holdExclusively`). The resolution's workflow step writes the entity outside
  the engine's transaction, so a run deleted under it would leave the entity decided by a step the
  engine then rolls back.
- Holding the task, a close re-reads it and closes it only if it is still open. A reviewer's
  decision recorded first stands, and the run that carries it finishes and keeps its status: the
  supersede ends a prior run only while its task is still Cancelled, and a change request ends its
  review run only while no reviewer decided the task. A user's close of a task a reviewer decided
  meanwhile is refused with 409. Closing a terminated run's tasks leaves an approval task its
  reviewer approved: Approved stays non-terminal only for an access request, which is still to be
  fulfilled. A resolution that starts on the same server while a close holds
  the task is refused with 409 before it records anything.
- A resolution re-reads the task once it holds the lock and refuses a Cancelled task with 409, so
  a task closed while the resolution waited, on any server, keeps its Cancelled status.
- A close made on a thread that is itself resolving another task does not wait: it holds a
  resolution permit and a workflow transaction there. A resolution of the task on this server then
  runs the close when it ends, as it does a status change's, so a supersede still closes a prior
  approval left open by a vote short of its threshold. Every close deferred during one resolution
  runs, in the order deferred, each re-reading the task.
- A run that a parent's change started (v2) yields, ending without a task (or closing the one it
  opened), when the asset's review was decided after its trigger let it start, or when a reviewer
  is resolving the approval it supersedes. It checks before opening its task and again after the
  supersede, which may have waited for that reviewer. The trigger already leaves a decided asset
  alone; this is the same rule read again at the step. Any newer run whose new approval was
  cancelled while it superseded, by a reviewer's decision taking the asset out of review, ends
  without a task instead of waiting on it.

## Consequences
- Resolving an approval task records one task update with its outcome, and the entity's own status
  change still records its own event.
- The deferred close lives in memory on the server running the resolution. A workflow step that
  another server's job executor runs during the resolution, such as an async node after the
  approval, closes the task through the task's lock instead (v2): it waits for the resolution to
  end, then finds the outcome recorded and leaves it.
- A run a parent's change started that yields to a resolution which leaves the approval open (a
  vote short of its threshold) does not move that approval to the new reviewers: the assignee
  refresh leaves tasks whose run restarts to that run. The next change to the parent moves it.
- An asset's own edit made while a reviewer resolves its approval starts a run whose supersede
  waits for that reviewer. When the decision takes the asset out of review, it cancels the new
  run's approval too, and that run ends without a task (v2): the reviewer's decision stands over
  the edit, which already reached the asset, and the edit gets no review of its own. A vote short
  of its threshold leaves the approval open, and the newer run supersedes it as before. Making the
  edit win instead would refuse the reviewer's resolve after it started, which the workflow step's
  entity write cannot undo.
- Each resolution in progress keeps one database connection for the task's lock, besides those
  its work uses, and two reviewers resolving one task on different servers take turns. A close
  holding several tasks, such as a termination, takes all their locks on one connection. A reviewer's
  resolve waits for the lock before any workflow step, so it holds no resolution permit and no
  engine transaction while it waits. A resolution the engine makes itself, such as the automatic
  approval when an assignee refresh leaves nobody to ask, and a close made inside a workflow step,
  such as a newer run's supersede, wait inside their engine job, normally well under a second and
  30 seconds at most.
- Memory reviews keep their own `MemoryConflictResolution.DECIDING` guard. It is keyed on the memory
  being decided and guards the memory supersede hook, not the task close, so it was left as is.

## Amendment (v3, 2026-12-16)
The rule stands: resolving a task records its outcome once and is never preceded by a Cancelled
update caused by its own entity change. What guarantees it changes.

- The engine command, the entity change and the task row now commit in one transaction
  (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction). The approval close an entity's
  status change makes runs after that commit, so it finds the outcome recorded and leaves it.
  `TaskResolutionScope` and its deferred close are gone.
- Writers no longer take the task's advisory lock (`TaskLocks`), wait up to 30 seconds, or re-read
  a run's tasks three times. They lock the subject's row, then the task rows in id order, in the
  database. Every bullet of the Decision above that describes holding the task's lock,
  `holdExclusively`, `HOLD_AS_READ_ATTEMPTS`, a close deferred while a resolution runs, or a close
  that does not wait because its thread resolves another task, is replaced by that order.
- The outcomes stay: a reviewer's decision recorded first stands; a close or termination that
  finds the task decided leaves it (a user's close is refused with 409); a resolution that finds
  the task Cancelled is refused with 409; a run a parent's change started yields when the asset's
  review was decided or its prior approval is being decided. "Being decided" now means its task
  row is locked by another transaction.
- The Consequences about one extra connection per resolution and about the 30 second wait inside
  engine jobs no longer apply.
