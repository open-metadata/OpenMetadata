# A task's stage change names who completed the step before

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** manerow
- **Guard:** `TaskChangeEventIT`, `CreateTaskTest`, `SetApprovalAssigneesImplTest`
- **Related:** #41684

## Context
When a workflow moved a task to a middle stage, the task and its change event named whoever started
the workflow. An incident opened by a bot and acknowledged by a person said the bot acknowledged it,
and alert filters on the updater matched the bot. The name came from the workflow variable
`taskUpdatedBy`, which also names the requester, whom the approval steps leave out of the assignees.

## Decision
- A transition sets its own variable, `taskTransitionedBy`, in the same command that completes the
  step. The next stage records the change under that user.
- `taskUpdatedBy` is never overwritten: after the first step it would no longer name the requester,
  who could then be assigned their own request.
- The variable is removed once read. A later stage opened by a timer is recorded as before, not
  under the last person who acted.
- The task of a change request keeps its requester as `updatedBy` at this point, because the next
  revision of the request finds the task by that name.

## Consequences
- An incident's status history, which mirrors its task, now names who acknowledged or assigned it.
- Events recorded before this change keep the name they have.
