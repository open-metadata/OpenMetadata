# A workflow step writes the database or calls out, never both under a lock

- **Status:** Accepted
- **Revisions:** v1 2026-12-25 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `WorkflowLayersArchTest` (`onlyRunStepsHoldThePipelineServiceClient`,
  `onlyTheSinkStepWritesToASink`), `NoOutsideCallsUnderLock` on `WorkflowSinkTaskIT` and
  `WorkflowPipelineNodeIT`, `WaitLoopTest`, `UnitOfWorkTest`, `UnitOfWorkFailureIT`,
  `WorkflowFollowUpIT`
- **Related:** #40857, ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first,
  ADR:2026-12-24-a-unit-of-work-writes-its-change-events-last

## Context
A workflow job or request is one database transaction, a unit of work, which is undone and run again
when the database refuses it. Undoing it does not undo a call to another system. A step that called
one inside its unit repeated the call on every replay, and held the entity's and the run's locks
until the answer came: a delete of the entity waited for a slow webhook. A batch step that handed
its entities to helper threads held the lock those threads needed. Work done after the commit was
kept in memory, so a crash in between lost it. And each place that caught an error decided for
itself whether the transaction could go on.

## Decision
**Two kinds of step.** A database step runs under the locks and may be replayed. An outside step
calls another system or hands work to other threads, and is declared with `OutsideStep`, directly or
through `WaitLoop`:

- its job is not exclusive, which is the flag that keeps both the engine's lock on the run and the
  entity's guard row (`JobsLockTheirSubjectFirst`) away from it;
- its result commits before the next element runs, in a job that takes both locks;
- it never ends the run. It saves its failure and the next job raises the error, because another
  branch of the run may be working meanwhile.

**A call is safe to ask for twice.** A crash between the call and its commit repeats it, so it carries
an identity that does not change. A pipeline run gets an id derived from the node's run
(`RunOptions.runId`), and a runner that takes it reads "already exists" as "started". A webhook
carries its idempotency key. Creating a pipeline only saves it: the run step deploys it once it is
committed, so a rollback leaves nothing scheduled that OpenMetadata does not know.

**`UnitOfWork` alone decides what a failure means.**

| What failed | What happens |
|---|---|
| The database undid the transaction | The unit runs again, even if some code caught the error |
| A lock wait timed out, or the engine found a row changed by someone else | The unit commits if the code recovers and finishes, and runs again if it then fails |
| The connection was lost during the commit | It does not run again, since it may have been saved |
| Another system failed | The unit never runs again. An outside step tries again on its timer until its deadline |
| Any other error | The unit fails |

Code that means to carry on after an error says so with a savepoint: `contained` for work that may
be lost, `isolated` for work whose failure the caller handles.

**Work that must follow a commit is a follow-up job** (`FollowUps`), written in the same transaction:
closing the tasks of ended runs, ending the run of a closed task, closing the review task of a change
request, restarting a lifecycle. The engine tries it three times, then keeps it as a dead letter,
counted by `workflow.followup.deadletter`. Work that may be lost, such as a cache eviction, stays an
effect in memory.

**Calls made while a unit holds a workflow lock are counted** by
`om.unit.outside.calls.under.lock` and logged with their caller. The count is expected to be zero.

## Consequences
- A sink or a pipeline service that is slow delays its own run, never an edit, a delete or a
  termination.
- Starting an internal application has no identity to send, so a crash can start it twice. Those runs
  can be repeated.
- A runner that ignores the run id can still start two runs after a lost answer.
- A follow-up runs moments after the request answers. A caller that needs its result waits for it.
- An outside step holds one engine connection, with no locks, while it waits for the answer.
- Rejected: a queue table for every outside call. A crash after the call and before the save forces
  a second call there too, and the engine's job table is already a durable queue.
