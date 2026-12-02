# A reused workflow task keeps its stored display name, description and priority

- **Status:** Accepted
- **Revisions:** v1 2026-11-29 (initial)
- **Deciders:** Governance (OpenMetadata)
- **Guard:** `IncidentTaskIntegrationIT#testPriorityRaisedOnTheTaskSurvivesAssignment`,
  `IncidentTaskIntegrationIT#testDescriptionAndDisplayNameEditedOnTheTaskSurviveAssignment`
- **Related:** #38978

## Context
A workflow-managed task starts its Flowable process with the start variables `taskDisplayName`,
`taskDescription` and `taskPriority`, which `TaskWorkflowLifecycleResolver.WorkflowStartVariables`
builds as a snapshot of the draft task. `CreateTask.createOrUpdateTask` copied that snapshot back
onto the stored task at every stage advance, so an edit made after the workflow started (an
incident raised to High, then assigned) was reverted at the next stage.

## Decision
1. When `CreateTask` reuses an existing task, the stored task's `displayName`, `description` and
   `priority` are the source of truth. The three start variables are not applied on that path,
   the same rule `resolveExistingTaskAssignees` already follows for assignees.
2. The start variables apply only when the workflow creates the task. A created task with no
   `taskPriority` gets `Medium`.
3. Every producer of these variables (`TaskRepository.triggerWorkflowManagedTask`,
   `reopenTaskWithWorkflow`, the v200 `MigrationUtil` backfill) builds them from the stored task,
   so the snapshot and the stored row agree when the workflow starts.

## Consequences
Edits to a task's name, description or priority survive every later stage of its workflow. A
workflow definition, including one in a downstream distribution, can no longer change those three
fields on an existing task by setting the start variables partway through a process; it has to
update the task itself. Reviewers and due date are not covered here and would extend this record
if they move to the same rule.
