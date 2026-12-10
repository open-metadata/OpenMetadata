# A restore claims a search retry row until search is updated

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** sonika-shah
- **Guard:** `SearchIndexRetryQueueIT` (`testRestoreClaimIsNotClaimableAndIsReleasedOnlyByItsToken`, `testRestoreClaimKeepsItsOwnRowApartFromOtherRetryRows`, `testStaleRestoreClaimRestoresTheSubtreeInSearch`), `RestoreHierarchyIT` (sync and async restore release the claim; `restoreOfAnEntityWhoseNameIsLongerThanTheRetryQueueColumn`), `SearchIndexRetryWorkerTest` (`aRestoreRowReplaysTheRestoreOnlyWhileTheEntityIsLive`, `aFailedRetryOfARestoreRowKeepsItARestoreRow`), `SearchIndexRetryQueueTest.aRestoreRowIsRecognisedWhateverFailureFollowedIt`
- **Related:** #27997 (bulk and async restore)

## Context
Restoring an entity restores its whole subtree in one database transaction. Its search documents
are updated afterwards: the per-level reindex drains after the commit, and the restore endpoints
then restore the descendants' `deleted` flag with one update-by-query (`restoreFromSearch`). A
server that stops in that window (a deploy, an out-of-memory kill, a failed liveness probe) leaves
the database restored and search showing the subtree as deleted. Nothing repairs it: the entity is
no longer deleted, so restoring again answers 400, and the search retry queue only receives a row
when a search call throws, which a killed process never does. On a large database this window lasts
tens of seconds; only a reindex brings the subtree back to Explore.

## Decision
- When the entity being restored is deleted and indexed in search, the restore writes a row for it
  to `search_index_retry_queue` as the **last write of its transaction**, already `IN_PROGRESS`
  with a fresh claim token and `claimedAt` set to the current time. A crash before the commit rolls
  the row back with the restore. Writing it last keeps the uncommitted row from being held while the
  subtree is restored.
- The row is keyed by the entity id with an empty `entityFqn`. No name can make the insert fail (the
  column is shorter than the longest FQN, and ASCII-only on some MySQL clusters), and a retry row an
  ordinary search failure wrote for the entity, keyed by its FQN, stays a separate row. A second
  claim for the same entity while one exists writes nothing.
- The retry worker claims only `PENDING*` rows, so it leaves this row alone while the restore runs.
- The row is deleted by its claim token in a post-commit action registered after the restore's own
  work, so it runs after the per-level search writes. The resource paths (sync and async restore,
  notification template restore) restore the descendants' search documents in that same action,
  before the row is released. If that action throws, the row is set to `PENDING` at once.
- A failed search restore is recorded as a restore row too: the search layer swallows the failure
  and writes a retry row whose reason starts with `restoreSearchPending`. The worker keeps that
  prefix when a retry of the row fails again.
- If the server dies, the row stays `IN_PROGRESS`. The worker's stale recovery (10 minutes, any
  pod) sets it back to `PENDING`. Replaying a restore row first restores the `deleted` flag on every
  descendant (`restoreFromSearch`, no limit), then reindexes the subtree from the database (bounded
  by the worker's cascade limit), so a descendant deleted again since keeps its flag. The replay
  does nothing when the entity has been deleted again.

## Consequences
- A restore costs one extra primary-key insert and one primary-key delete.
- After a crash, search is repaired about 11 minutes after the commit at the earliest, without a
  reindex: the 10-minute stale threshold is the worker's existing one, shared with every claim, and
  the worker must be running with search reachable.
- A restore whose post-commit search work runs longer than 10 minutes may be replayed a second time
  by the worker. The replay writes the committed state, so the result is the same.
- In a subtree larger than the cascade limit, a descendant deleted again between the crash and the
  replay can show as live in search until it is next written.
- In-flight restores show in the search indexing app's retry queue as `IN_PROGRESS` rows.
- Nested restores (a dashboard's charts) also write and release a claim; it costs two statements and
  protects nothing extra.
- Recursive delete is not covered. Its search cascade runs inside `delete()`, and a hard-deleted
  entity can no longer be read to replay it, so it needs its own design.
