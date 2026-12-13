# Approval rejection restores the reviewed edit

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial); v2 2026-12-04 (a prior task without a recorded interval carries its triggering edit, a CSV import version is read against its predecessor, the prior decision lookup shares the read cap, a 1.13 prior marks the preview incomplete)
- **Deciders:** Vamsi-klu, yan-3005
- **Guard:** `ApprovalTaskPreviewIT`, `ApprovalCycleHistoryTest`
- **Related:** #35456, #38857, ADR:2026-11-26-an-approval-preview-lists-the-change-since-its-cycle-began

## Context

An approval workflow can write its own statuses, carry an existing status across a review, or
leave statuses alone. Starting a preview at the last Approved version therefore mixes different
cycles in some workflows. Restoring that whole snapshot on rejection also discards work that
automation did outside review.

## Decision

1. The triggering edit's predecessor opens the cycle. A replacement task carries the oldest start
   recorded in the workflow runtime for the open tasks it supersedes. The task payload shows the
   start to readers. Only runtime state can set the rollback interval. A task without a recorded
   start uses the triggering edit's predecessor, or the latest edit's predecessor when the trigger
   is unavailable. A create begins at version zero. The preview requires no lifecycle status to
   find its start.
2. Rebuild the preview from stored changes at every approval task write. Follow recorded
   predecessor versions for up to 200 changes and check the oldest change's predecessor. Use the
   workflow's bot bypass rule to skip changes written outside review by bots or workflow
   automation. Edits by bots listed in the workflow's `triggeringBots` count as reviewed
   (ADR:2026-11-26-a-workflow-lists-the-bots-whose-changes-start-it). Preserve edits
   consolidated in one version, and cancel changes taken back within the cycle. A version stored
   without field changes, as a CSV import row stores it, is read against the version before it;
   the stored row is left as it is.
3. The reject step uses the interval the task previewed. Undo reviewed changes newest first,
   leaving later writes in place. On a shared field, a later bot write survives, and a later user
   edit restores the bot's value when rejected. Independent properties and named list elements
   merge separately. If a later edit consolidates into the reviewed version, reject fails and
   the reviewer can retry after the task refreshes. The entity's status returns to the latest
   recorded approval or rejection at the start of the cycle, or to Rejected when no decision is
   recorded. An edit carrying an existing Approved status records another approval only when made
   by a reviewer.
4. A partial history, one with a missing version or longer than the read cap, sets
   `proposedChangesIncomplete`. The task card and task-created notification show the warning. The
   changes the walk reached are previewed and undone as above. Changes behind the gap cannot be
   attributed to a reviewer or to automation, so when the cycle's base version is readable every
   field the base and the end of the gap disagree on is previewed and, on rejection, restored to
   the base, as a whole snapshot rollback would; a later edit to the same field still wins, and an
   edit by automation that ends the gap is kept. Without a readable base, only the reached changes
   are previewed and undone. A prior task whose run recorded no interval, one opened before the
   upgrade, carries the predecessor of its run's triggering edit, read from the run's variables. A
   run that recorded neither (opened on 1.13) leaves its start unknown, so the new task previews
   its own cycle and is marked incomplete.
   If a prior task's recorded interval cannot be read, open the task with any carried preview and
   mark it incomplete without recording a new interval.

## Consequences

- The task payload keeps its existing shape, including `proposedChangesBaseVersion` and
  `proposedChangesIncomplete`. The matching workflow step stores the reviewed interval internally.
- Rollback steps outside this approval flow keep their existing behavior.
- Reading the history is bounded. The prior decision is looked up within the same cap, so a
  rejection whose last recorded approval or rejection is more than 200 versions back sets
  Rejected, as when no decision is recorded. An incomplete history with a readable base restores
  the fields behind the gap even when automation changed them, because the gap cannot show who
  did. Only a cycle whose base version is also gone can leave unreviewed content after a
  rejection.
- A task already open before the upgrade has no recorded runtime interval and falls back to its
  triggering edit's predecessor (`legacyReviewedRange`). When a later edit supersedes it, the new
  task's cycle starts before the old task's triggering edit, so the preview shows both edits and a
  rejection undoes both.
