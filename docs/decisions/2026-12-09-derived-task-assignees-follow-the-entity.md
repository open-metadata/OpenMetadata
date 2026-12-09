# Derived task assignees follow the entity's owners and reviewers, including inherited ones

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `DerivedTaskAssigneesIT`, `DerivedAssigneesTest`, `AssigneeSourceChangeTest`
- **Related:** customer request to refresh approvals when glossary reviewers change; amends
  ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters (open steps' thresholds are
  recomputed when their assignees change)

## Context

A task copies its assignees when it opens: from the node's assignee rule (reviewers, owners,
candidates) or from the asset's owners. Owners and reviewers are often inherited — a Table's from
its Schema and Database, a glossary term's from its parent term and Glossary — and inherited values
are computed on read, never stored on the child, so the child records no change and no event
fires for it when a parent changes. Workflows start only from their own entity's events. A
Glossary reviewer swapped from A to B therefore left every term's open approval with A, who may
have left.

## Decision

1. When an entity's `owners` or `reviewers` change, or it moves to another `parent` or `glossary`
   — by anyone, bots included — the governance change-event consumer looks at every open task
   about that entity or anything under it by FQN, after the change event is recorded. These are
   the fields children inherit their assignees through; a new source that is an FQN ancestor of
   the tasks it feeds is added by naming its field in `AssigneeSourceChange`. The change event must
   name the field: a CSV batch import records its versions without field changes today, so an
   imported change does not reach these tasks until the import records its changes the way an
   update does.
2. Only an entity workflow's approval step follows the entity: the workflows that listen to the
   entity's change events. Tasks no entity workflow holds — task workflows such as description or
   suggestion requests, and tasks created by hand — keep the assignees they were given. A step's
   task is derived again only while it holds exactly the list its node's rule published in its
   `<node>_assignees` workflow variable, less the users who already voted, and the node published
   `<node>_assigneesChosenByRule = true` (it applied its rule rather than copying the task's own
   assignees). Nothing is added to the Task schema to track this. The list is derived again with
   the rule the running node was deployed with, applied to the entity as it is, without the
   requester and without the voters; votes already cast stay. A task reassigned by hand, or opened
   before steps published their choice, is left alone.
   - A step's task about the changed entity itself is left to its own workflow when that workflow
     starts again on this change (Default mode, listens to `Updated`, include/exclude admits a
     changed field, its filter keeps the entity, and the change's author starts it): the new run
     supersedes the task when it opens its own, and moving it as well would notify the new
     assignees twice. An Enforce workflow never starts again from a change event, so its task is
     moved. A custom workflow whose new run ends without opening a task leaves the old one with its
     old assignees.
3. When the rule finds nobody, the node's empty-assignee strategy decides as it did when the step
   opened: `assignAdmins` asks the admins, `wait` leaves the task unassigned, and `none` approves
   the step automatically (recorded as `NoAssignees`). A change request under review gets the same
   automatic approval decision the step records when it opens with nobody to ask, so its edit is
   published. A `none` step that already has a rejection is left as it is: the rejection decides it,
   and its current assignees can still act. "Nobody" must be a fact, never a failed read: a team,
   the admins or the workflow definition that cannot be read fail the refresh of that task, which
   stays as it is, and the task is read again just before an automatic approval.
4. When the list changes, the step's thresholds and a change request's stored review policy are
   recomputed from the node's configured thresholds the way a step opened now sets them, capped at
   the users the step is put to: those asked now plus everyone who already voted, either way. So a
   threshold lowered while reviewers were missing comes back when they return, and a rejection
   never lowers the approvals still needed. A refresh that moves nobody writes nothing.
5. The write happens under the task's row lock and only while the task is as it was read, so a
   concurrent reassignment wins. It is recorded as the governance bot's change, so the new assignees
   are notified once. The step and the change request's policy follow after the row commits; one
   left behind by a failure is brought back in line by the next refresh that finds the row already
   holding the derived list. A failure is logged and never fails the change event.
6. The parent's change is not part of a child task's approval preview: the preview and its
   rejection undo only the child's own versions.

## Consequences

An entity workflow's open approval stays with whoever its entity names now. A rule
that a child's own owners replace the parent's, while reviewers merge, is honoured because each
task is derived from its own entity. The cost is one indexed page query per owner or reviewer
change, plus a re-derivation per open entity-workflow task under it. Team membership changes are
not reached, because the team is not an FQN prefix of the asset. A moved term's own approval is
left to its workflow, which starts again on the move. Revisit if team membership needs to follow
too, or if task volume under a single parent makes the page walk too slow for the consumer.
