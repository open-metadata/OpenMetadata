# Every writer of a business process's document state, and its hard delete, locks the entity row first, and If-Match is checked under that lock

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha. A default chosen during implementation (commit `504c78bcdba`) and reported for review. Harsha did not make this call.
- **Guard:** `BusinessProcessConcurrencyIT` (`twoSavesThatNameTheSameDraft_oneIsStoredAndTheOtherIs412`, `twoFirstSaves_oneIsStoredAndTheOtherIs428`, `twoLinkEditsOfOneEntity_bothStay`, `aSaveRacingAPublish_publishesTheDraftThePublishNamedOrNothing`, `aSaveRacingAHardDelete_leavesNoRows`, `aPublishThatMeetsADeadlock_isReplayedAndPublishesOnce`), run on MySQL and PostgreSQL
- **Related:** ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash, ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller

## Context
A draft save, a link edit and a publish each read several rows of one process (the draft, the
published summary, the link rows) and write several. The entity version's compare-and-set covers
only the entity row. Without one lock, a link edit can compute steps from a draft that a concurrent
save has just replaced, two edits of one link row lose each other's ids, and a hard delete can sweep
the rows between two statements of a writer. The design first planned to lock the
`currentDocument` row, but a process that was never published has none.

## Decision
- `BusinessProcessLifecycle.locked` runs `EntityDAO.findJsonByIdForUpdate` on the
  `business_process_entity` row as the first statement of the transaction of `saveDraft`,
  `changeLinks` and `publish`. It must be first: under MySQL's REPEATABLE READ a plain read before it
  would fix a snapshot older than the lock.
- Everything the writer decides is computed after the lock: the `If-Match` check against the draft
  sha256, the draft graph, the staged link rows and the publish diff. The upload is hashed and parsed
  before the transaction, so the lock is not held while XML is parsed.
- `If-Match` names the draft sha256, weak prefix and quotes stripped. A save or publish of a process
  that has a draft needs it: missing or `*` is 428, another sha256 is 412. Sending the same bytes as
  the draft again is a 200 that writes nothing, whatever `If-Match` says. A link edit is a delta and
  takes no `If-Match`.
- `BusinessProcessRepository.lockRowsForDelete` takes the same row locks for a hard delete, so the
  delete waits for a running writer and holds the lock while it sweeps.
- A publish writes its entity version with the updater directly, not `updateIfCurrent`. The lock
  already keeps a metadata edit from moving the version, so no compare-and-set retry loop exists, and
  `updateIfCurrent` would route through `ApprovalGate` after the document and link rows were written.

## Consequences
The writers of one process run one after the other, and a hard delete leaves no row behind. A writer
of one process never waits on another process. A publish takes the entity row and then the
version-history row. A generic entity update takes them the other way, so the two can deadlock.
`DeadlockRetry` replays the loser, at most 4 attempts. A replacement for `findJsonByIdForUpdate`
must keep the lock-first order in all three writers and the delete.
