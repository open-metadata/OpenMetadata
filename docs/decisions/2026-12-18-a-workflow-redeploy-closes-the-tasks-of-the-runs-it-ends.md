# A workflow redeploy closes the tasks of the runs it ends

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial); v2 2026-12-22 (tasks closed after the deploy; decided tasks kept; held edits redelivered); v3 2026-12-22 (the runs to end are read from the list the delete goes through); v4 2026-12-24 (delete and deploy commit in one transaction, with the workflow's versions locked first); v5 2026-12-25 (the tasks are closed by a follow-up job, after the request answers)
- **Deciders:** Governance workflows team
- **Guard:** `WorkflowApprovalRunIT.redeployCancelsTheRunAndClosesItsOpenTask`, `WorkflowApprovalRunIT.redeployHandsAHeldEditToANewReview`, `WorkflowApprovalRunIT.aRedeployEndsARunThatIsStarting`, `WorkflowApprovalRunIT.aRunThatStartsDuringARedeployLeavesNoTask`, `WorkflowApprovalRunIT.aRedeployThatFailsKeepsTheRunAndItsTask`, `WorkflowTaskCloserTest`
- **Related:** #40982, #40983

## Context
`POST /v1/governance/workflowDefinitions/{id}/redeploy` removes every deployment and running
process of the workflow, then deploys it again. It deleted the processes but left their
OpenMetadata tasks open, so an approval task opened before the redeploy pointed at a process that no
longer existed: approving it returned 200 and changed nothing, and the glossary term stayed In
Review. The main processes were deleted before their triggers, which completed each trigger's call
to its main process, so the run was recorded as FINISHED. The same method runs when a workflow
definition is deleted.

## Decision
A redeploy still ends every running process of the workflow; it is the reset an administrator asks
for. Before the delete, the ids of the tasks those processes have open are read. Once a run has no
process left, it is recorded as CANCELLED with the reason ("Workflow 'X' was redeployed, which ended
this run", or "... was deleted ..."). The trigger processes are deleted first, so Flowable cascades the
delete into their main processes and no trigger carries on. Once the processes are gone, and for a
redeploy once the new version is deployed (so closing tasks never lengthens the time the workflow
has no live trigger), the tasks are closed as the governance bot with the same reason, through
`WorkflowTaskCloser`. Only undecided tasks (Open, In Progress, Pending) are closed: an access
request already Approved, Granted or awaiting a manual revoke keeps its status, because the access
is still live at its source. A task a reviewer is resolving right now is closed when that
resolution ends, if it leaves the task undecided. Closing is best effort: a failure is logged and
never undoes the deploy. A held edit whose review task a redeploy cancelled is handed back to the
workflow right away (its change request is marked due and delivered), so a new run opens a new
review; without that, the request stayed Pending and Delivered with no open task, and the recovery
scan, which only retries undelivered requests, never picked it up.

## Consequences
No open task is left without a run behind it, and the run history says why it ended. The entity
keeps the status the ended run gave it (a glossary term stays In Review); editing it starts a new
run with a new task. A workflow delete closes its runs' tasks the same way.

## Amendment v3 (2026-12-22): the runs to end are read from the list the delete goes through
A run's task is stored before Flowable commits the run, so a reviewer, or a test, can see the task
and redeploy while the run is still starting. The runs to end were listed once, before the delete
listed the processes again. A run that committed between the two was deleted without its task being
closed, and the held edit it reviewed was never handed back.

- The delete reads a run and its tasks right before it deletes that process, one process at a time.
  The run is recorded as CANCELLED only once no process of it is left, so a run whose process could
  not be deleted stays running with its task open. A process that finished meanwhile keeps its own end.
- A main process is deleted through the trigger that called it, also when that trigger committed after
  the triggers were listed. Deleted on its own, it would complete the call, and the trigger would
  record the run as FINISHED.
- A run that commits after its definition's processes were listed makes the foreign key refuse the
  deployment's delete. The delete then lists and ends the processes again, at most 3 times, 200 ms
  apart. It does the same when another thread was working on a process or a job.
- The drain of old versions after an ordinary workflow edit deletes no process and no job of one. A
  run that commits while it works keeps its version through the same foreign key and finishes on it.
- A run that has not committed when its definition goes fails to start. The task it had already
  opened is closed, the run is recorded as CANCELLED, and the change request it reviewed is handed
  back (`CreateTask.registerOnRollback`).
- The reviews are handed back also when the new deploy fails. Their requests are then retried like
  any failed delivery, and requeued by the next deploy once those retries are used up.

## Amendment v4 (2026-12-24): one transaction, with the workflow's versions locked first
A run and the task it opens now commit together, so a task can no longer be seen, or left behind,
without its run. The redeploy uses the same transaction, which replaces most of v3.

- The delete of the runs, the deploy of the new version and the workflow definition's own change,
  when there is one, commit in one transaction. A failure keeps the old version, its runs and their
  open tasks, never part of them.
- The redeploy first locks the definition's row, so an edit or a second redeploy waits, and deploys
  the definition as stored then. It then locks every deployed version of the workflow and of its
  triggers. A process, a job and a user task reference their version, so a run that is starting
  either commits before the lock is granted, and is ended with the others, or fails to start and
  saves nothing. No run can appear between listing the runs and deleting them, which is why the three
  passes of v3 are gone.
- Only one workflow's deployments change at a time: a deploy, a redeploy, a delete and each step of the
  drain first lock one row of the engine's property table. The engine deletes a version and its start
  signals by columns without an index, so on MySQL each of those deletes reads the rows of every
  workflow, and two redeploys at once deadlocked. Runs never take that lock.
- The triggers' processes are deleted before the main ones, which ends the main process a trigger
  called with it. A run is recorded as CANCELLED before its process is deleted, in the same
  transaction, so a process that is not deleted keeps its run as it was.
- A process another thread moved on at that moment, a deadlock or a lock wait that timed out replays
  the whole redeploy, within the limits of any API request, and answers 503 if it never gets through.
- The tasks are closed and the held edits handed back once the transaction commits, before the
  request answers. Closing the tasks inside it would lock each task while the delete holds the
  engine's rows, the reverse of the order a reviewer's decision takes them in.
- Gone with v3: `CreateTask.registerOnRollback`, since a step that rolls back takes its task with it,
  and handing the reviews back when the deploy fails, since their runs are then still open.
- Kept from v3: the drain of old versions after an ordinary edit deletes no process and no job of one.

## Amendment v5 (2026-12-25): the tasks are closed by a follow-up job
Closing the tasks and handing the held edits back "once the transaction commits, before the request
answers" was work kept in memory: a server that stopped in between left the tasks open with no run
behind them. Both are now a follow-up job written in the redeploy's own transaction
(ADR:2026-12-25-a-workflow-step-writes-the-database-or-calls-out-never-both-under-a-lock).

- The request answers when the redeploy has committed. The tasks close moments later, so a client
  that reads them right after the answer can still find one open.
- A reviewer who resolves such a task in between decides it directly, since its run is gone, and the
  job leaves a decided task as it is.
- A job that keeps failing ends as a dead letter an admin can see and retry.
