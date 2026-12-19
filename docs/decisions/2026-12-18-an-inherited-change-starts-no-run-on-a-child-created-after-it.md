# An inherited change starts no run on a child created after it

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Governance workflows team
- **Guard:** `WorkflowDefinitionResourceIT.test_termCreatedJustAfterItsGlossaryChangedStartsOneApprovalRun`, `ChildrenCreatedAfterTest`
- **Related:** #40982, #40986, ADR:2026-12-09-derived-task-assignees-follow-the-entity

## Context
A change to a parent's inherited fields (owners, reviewers, ...) starts the inherited-change
workflows of its children through background jobs, one page of children each. A page lists the
children when the job runs, seconds or longer after the change. A glossary term created in that
window was listed too: its own creation had started the approval run, then the inherited-change run
superseded it, cancelled the first task and opened a second one on the update path.

## Decision
The fan-out carries the time of the parent's change event. A child created after it is skipped: it
took the changed values when it was created, and the run its own creation started judges them. No
entity stores when it was created, so the creation time is the update time of its first version,
read from the entity while it is still at version 0.1 and from its stored version 0.1 after. A
child whose creation time cannot be read, and every child of a page queued before the change time
was recorded, starts as before.

## Consequences
Creating a term right after its glossary changed starts one run and one task. Each page costs one
more lookup of its children's versions, and one more of the stored first versions of those updated
since the change.
