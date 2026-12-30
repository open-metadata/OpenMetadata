# Entity writes lock their own row, then share-lock relationship endpoints

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Sriharsha Chintalapani, Mohit Yadav
- **Guard:** `EntityRelationshipAtomicityIT` (`updatesOfTwoEntitiesThatLinkEachOtherBothCommit`,
  `concurrentUpdatesOfOneEntityQueueInsteadOfDeadlocking`,
  `writerRejectsAnEndpointDeletedByAnotherTransaction`,
  `committedWriterIsCleanedUpByConcurrentDeletion`), `EntityUpdateLockOrderIT`,
  `OntologyConcurrentHardDeleteIT`
- **Related:** #35559, #35570

## Context

A relationship written while one of its endpoints is hard-deleted in another transaction outlived
the endpoint: the delete swept the edges it could see, then the writer's uncommitted edge committed.
Locking the endpoints closes that window, but two edits of one entity that both held a share lock on
its row deadlocked when each went on to rewrite the row, and two edits of entities that link to each
other (a team and its user, a persona and its user, two tables with mutual foreign keys) can wait on
each other's rows.

## Decision

- An update or PATCH locks its own row for rewrite before any other write
  (`EntityDAO.findByIdForUpdate`, `findByNameForUpdate`, `findVersionByIdForUpdate`,
  `lockIdsForRewrite`).
- A relationship writer locks both endpoints as endpoints (`EntityDAO.lockEndpointIds`,
  `findByIdForShare`), and a hard delete locks its rows exclusively (`lockIdsForUpdate`, through
  `EntityRepository.lockRowsForDelete`) before it sweeps their edges.
- Because the own row comes first, an update that returns an entity to its previous version locks
  the entity row before it deletes that version's history row, as a version bump does before it
  inserts one. This replaces the earlier rule that the revert took the history row first.
- Every multi-row lock takes its rows in id order, and on MySQL reads only the listed rows: the
  statement is pinned to the primary-key range (`EntityDAO.primaryKeyHint`). A locking scan of the
  whole key, which MySQL plans when the list covers much of the table or its statistics are stale,
  waits on and locks rows of other transactions, so two hard deletes of disjoint rows deadlocked.
- PostgreSQL: the rewrite lock is `FOR NO KEY UPDATE` and the endpoint lock is `FOR KEY SHARE`.
  The two do not conflict, so edits of entities that link to each other never wait on each other;
  both conflict with the delete's `FOR UPDATE`.
- MySQL: the rewrite lock is `FOR UPDATE` and the endpoint lock is `FOR SHARE`, because InnoDB has
  no key-share mode. Edits of entities that link to each other can deadlock; the outermost
  transaction boundary replays the victim (`DeadlockRetry`).

Coverage: the endpoint locks cover the relationships written through `EntityRepository`
(`addRelationship`, `bulkAddToRelationship`, `bulkInsertRelationships`, followers and data
products). Writers that insert through the relationship DAO directly (lineage, tasks,
announcements, data product assets, time-series records and applications) take no endpoint lock, as
before this record. A hard delete racing one of them can still leave an edge to a row that is gone,
and a child created while its parent's hard delete enumerates children can still be orphaned.

## Consequences

For the covered writers, a hard delete can no longer leave a relationship to a row that is gone. On
MySQL, concurrent edits of linked entities pay a deadlock and a replay of one request; a unit
running inside a transaction its caller opened cannot replay, so the deadlock reaches that caller.
The `FOR NO KEY UPDATE` variants no longer block PostgreSQL's key-share locks, which only this
protocol takes. Revisit if OpenMetadata adds foreign keys whose checks take key-share locks on
entity rows.
