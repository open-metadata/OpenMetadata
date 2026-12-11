# Children see a parent's change: derived task assignees follow it, and workflows can start on it

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial) · v2 2026-12-09 (opt-in: workflows start on inherited changes) · v3 2026-12-11 (no option: every workflow that listens to updates starts on inherited changes)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `DerivedTaskAssigneesIT`, `DerivedAssigneesTest`,
  `ParentChangeTest`, `InheritedFieldsTest`, `InheritedChangeFanOutTest`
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
   the tasks it feeds is added by naming its field in `ParentChange`. The change event must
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

7. **Workflows start on inherited changes.** An inherited change is an update the parent made, so
   every `eventBasedEntity` workflow in Default approval mode that listens to `Updated` also starts
   for an entity when a field it inherits changes on a parent, judged as if the entity had changed
   the field: include, exclude, the filter and every node read the entity with its inherited values.
   There is no option to turn this off: an asset that inherits a value is governed by it, the same
   as by a value of its own. A workflow that listens only to `Created` does not start, and an Enforce
   workflow never starts from a change. The deployed trigger and the fan-out decide with one rule
   (`EventBasedEntityTrigger.startsOnInheritedChanges`), so the fan-out never signals a trigger that
   does not listen. Existing workflows gain the inherited start event on the first server start after
   the upgrade, with no migration step (ADR:2026-11-23-a-changed-workflow-is-deployed-when-the-server-starts).
   v2 made this an opt-in start-node option; v3 removes the option.
   - **Which fields, which children.** Repositories apply inheritance in code, so
     `InheritedFields` declares it once (child type → parent type → fields), guarded by an
     integration test against real reads. A change reaches the types that inherit a changed field
     directly or through the entities between them; a move reaches every field the children
     inherit. Only inheritance along the FQN is reached; inheritance through links or
     relationships (a test case from its table, a data product from its domain) is not.
   - **What a child sees.** A run carries an `InheritedChange` (parent and fields, small by
     design) instead of a version. `TriggeringChange` judges it in place of the entity's stored
     change: a field counts only while the child still takes it from that parent — references
     filled while empty must be the parent's, all marked inherited; merged fields (reviewers,
     tags) always count; plain values must equal the parent's. A child, or an entity between,
     with a value of its own is not started. Such a run reviews none of the child's own edits, so
     a rejection rolls back nothing of the child.
   - **Scale.** Children are walked as durable background jobs, one page of 500 each, by the
     name-hash index. A page only queues each child's run (the inherited start event leaves
     asynchronously, so the engine's job executor filters and runs it) and then queues the next
     page; no page waits on a run or an approval it opens. While the engine has more than 2,000
     runs queued, the next page waits ten seconds, so the load stays at the executor's pace. A
     page a lost or stopped server left behind is requeued by the stale-job cleanup and run again
     (its entities may start twice; the newer run replaces the open one), the next page is queued
     only after a page's entities are started, so the rest of the walk is queued once, and a
     failing page is retried five times.
   - **Bots.** As for an entity's own change: a change by a bot no workflow lists, or by workflow
     automation, starts nothing; a listed bot reaches only the types a workflow listing it
     targets, and each workflow's filter checks its own list.
   - **No double notification.** `WorkflowRerun` judges an open task about a child with the same
     inherited change its trigger will, so the refresh leaves a task its workflow restarts to the
     new run. An Enforce review never starts from an event and keeps being re-assigned.

## Consequences

An entity workflow's open approval stays with whoever its entity names now. A rule
that a child's own owners replace the parent's, while reviewers merge, is honoured because each
task is derived from its own entity. The cost is one indexed page query per owner or reviewer
change, plus a re-derivation per open entity-workflow task under it. Team membership changes are
not reached, because the team is not an FQN prefix of the asset. A moved term's own approval is
left to its workflow, which starts again on the move. Revisit if team membership needs to follow
too, or if task volume under a single parent makes the page walk too slow for the consumer.

Because every Default workflow listening to updates now starts on inherited changes, a parent's
change reaches every child workflow on upgrade. The seeded glossary-term approval workflow starts
for every term of a glossary whose owners, reviewers or domains change: a term with reviewers goes
to In Review with a new approval, so approved terms are reviewed again, and an open approval is
replaced by the new run's task, so votes already cast are lost and its assignees are notified
again. A service's domain or tag change restarts the approval of the AI assets under it, and a
Lifecycle playbook runs again for each child that inherits the changed field.
