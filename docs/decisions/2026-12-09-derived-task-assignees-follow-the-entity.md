# Derived task assignees follow the entity's owners and reviewers, including inherited ones

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `DerivedTaskAssigneesIT`, `DerivedAssigneesTest`, `AssigneeSourceChangeTest`
- **Related:** customer request to refresh approvals when glossary reviewers change; amends
  ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters (open tasks are capped again
  when their assignees change) and
  ADR:2026-11-20-suggestion-tasks-fall-back-through-every-owner-to-the-admins (assignees are no
  longer resolved only once)

## Context

A task copies its assignees when it opens: from the node's assignee rule (reviewers, owners,
candidates) or from the asset's owners. Owners and reviewers are often inherited — a Table's from
its Schema and Database, a glossary term's from its parent term and Glossary — and inherited values
are computed on read, never stored on the child, so the child records no change and no event
fires for it when a parent changes. Workflows start only from their own entity's events. A
Glossary reviewer swapped from A to B therefore left every term's open approval with A, who may
have left.

## Decision

1. When an entity's `owners` or `reviewers` change — by anyone, bots included — the governance
   change-event consumer looks at every open task about that entity or anything under it by FQN,
   after the change event is recorded. The change event must name the field: a CSV batch import
   records its versions without field changes today, so an imported owner or reviewer change does
   not reach derived tasks until the import records its changes the way an update does.
2. A task is derived again only while it still holds exactly what its derivation gave. Nothing is
   added to the Task schema to track this; the evidence already exists:
   - **An approval step's assignees** while they equal the list its node's rule published in its
     `<node>_assignees` workflow variable, less the users who already voted, and the node published
     `<node>_assigneesChosenByRule = true` (it applied its rule rather than copying the task's own
     assignees). They are derived again with the rule the running node was deployed with, applied
     to the entity as it is, without the requester and without the voters; votes already cast stay.
     The published variable, the runtime task's candidates and the thresholds follow the new list.
   - **Assignees copied from owners at creation** (a task opened without assignees copies its
     own entity's own owners), on a task about the changed entity itself that no entity workflow's
     approval step holds, while they equal that
     entity's own owners before the change, read from the change event without the owners it
     inherits, teams expanded, without the creator. They become the owners a task opened now would
     be given: the entity's own owners, or, when it has none and a workflow runs the task, the owners
     it inherits, which that workflow's rule assigns from its owner fallback. A task about another
     entity never holds such a copy, so a parent's change never moves a hand pick on a child. A hand
     pick on the entity itself identical to its old owners cannot be told apart from "assigned to
     the owners" and moves with them. When the entity is left with no owners at all, the task keeps the
     assignees it has.
   - Any other task — reassigned by hand, or opened before steps published their choice — is left
     alone.
   - An approval step's task about the changed entity itself is left to its own workflow when that
     workflow starts again on this change (Default mode, listens to `Updated`, include/exclude admits
     a changed field, its filter keeps the entity, and the change's author starts it): the new run
     supersedes the task, and moving it as well would notify the new assignees twice. An Enforce
     workflow never starts again from a change event, so its task is moved. A custom workflow whose
     new run ends before it opens a task leaves the old one with its old assignees; the seeded
     workflows close it through their status change.
3. When a step's rule finds nobody, the node's empty-assignee strategy decides as it did when the
   step opened: `assignAdmins` asks the admins, `wait` leaves the task unassigned, and `none`
   approves an entity workflow's step automatically (recorded as `NoAssignees`) and leaves a task
   workflow's task unassigned. A `none` step that already has a rejection is left as it is instead:
   the rejection decides it, and its current assignees can still act. "Nobody" must be a fact, never
   a failed read: a team or the admins that cannot be read fail the refresh of that task, which
   stays as it is, and the task is read again just before an automatic approval, which happens only
   if it is still open with the assignees the refresh saw. A threshold is lowered, never raised, to
   the users still able to reach it.
4. The write happens under the task's row lock and only while the task is as it was read, so a
   concurrent reassignment wins. It is recorded as the governance bot's change, so the new assignees
   are notified. The step follows after the row commits, and so does a change request's stored
   review policy, lowered like the step's thresholds so its new reviewers can still decide it; a step left behind by a failure there is
   brought back in line by the next refresh that finds the row already holding the derived list. A
   failure is logged and never fails the change event.
5. The parent's change is not part of a child task's approval preview: the preview and its
   rejection undo only the child's own versions.

## Consequences

Any task whose assignees came from an entity stays with whoever that entity names now. A rule
that a child's own owners replace the parent's, while reviewers merge, is honoured because each
task is derived from its own entity. The cost is one indexed page query per owner or reviewer
change, plus a re-derivation per open derived task under it. Domain-owner sources
(`addDomainOwners`, the owner cascade to domains) and team membership changes are not reached,
because the domain or team is not an FQN prefix of the asset. Moving a glossary term is not reached
either: the move names `parent` and `glossary`, not owners or reviewers, so its sub-terms' open
approvals keep the reviewers they inherited before the move. Revisit if they need to follow too,
or if task volume under a single parent makes the page walk too slow for the consumer.
