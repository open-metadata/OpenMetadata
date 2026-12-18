# A workflow redeploy closes the tasks of the runs it ends

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Governance workflows team
- **Guard:** `WorkflowDefinitionResourceIT.test_redeployClosesTheOpenTasksOfTheRunsItEnds`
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
for. Before the delete, the runs of those processes are recorded as CANCELLED with the reason
("Workflow 'X' was redeployed, which ended this run", or "... was deleted ..."), and the ids of the
tasks they have open are read. The trigger processes are deleted first, so Flowable cascades the
delete into their main processes and no trigger carries on. Once the processes are gone, the tasks
are closed as the governance bot with the same reason, through `WorkflowTaskCloser`: a task a
reviewer is resolving right now is closed when that resolution ends, if it leaves the task
undecided.

## Consequences
No open task is left without a run behind it, and the run history says why it ended. The entity
keeps the status the ended run gave it (a glossary term stays In Review); editing it starts a new
run with a new task. A workflow delete closes its runs' tasks the same way.
