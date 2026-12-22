# Team membership graph writes have their own lane in the live-write queue

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** OpenMetadata maintainers (search, graph and access control)
- **Guard:** `RdfLiveWriteLaneTest`, `RdfLiveWriteRecoveryIT`
  (`aMembershipChangeIsAppliedBeforeEarlierOrderedRowsAndInItsOwnOrder`,
  `aMembershipWriteAwaitingItsRetryHoldsBackOnlyTheMembershipWritesAfterIt`,
  `aMembershipWriteAwaitingItsRetryReadsAsDegradedBehindAnOlderHealthyWrite`)
- **Related:** #40706, #40598, open-metadata/ai-platform#2476,
  ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id,
  ADR:2026-10-11-rdf-freshness-watermarks-have-one-writer-per-table

## Context

Live graph writes are delivered from one durable queue, `rdf_live_write_queue`, by one writer
for the whole cluster, oldest row first. A bulk relationship write queues one row per edge:
adding 3,000 test cases to a logical test suite queued 4,885 rows, which took 185 s to drain, and a
team membership edge queued right after reached the graph after 184.8 s (2.1 s on an empty queue).
A graph read that refers to a team by its member digest
(ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id) hides the team's own rows while the
graph's `<team> om:has <user>` edges differ from the database, so for that time results were
narrower than they should be. They never got wider.

## Decision

- Each queue row has a lane (`rdf_live_write_queue.lane`, 2.2.0 migration, indexed with `id`).
  `RdfLiveWriteLane.of` puts in the **membership** lane:
  - the add or removal of a team-to-user `has` edge;
  - the delete of a team or a user. It removes every edge that touches the entity, so it must stay
    in order with that entity's membership edges. Without this, a user's restore could re-add an
    edge that the user's earlier delete, still queued, then removes.

  Every other write goes in the **ordered** lane, and so does any payload that is not a live
  write. Rows enqueued by a server without this change take the ordered lane by default.
- The store reads the lane from the payload when it enqueues, so producers and the writer are
  unchanged.
- Each lane is first in, first out. A drain step applies the oldest due row of the membership lane,
  or, if no membership row is due, the oldest due row of the ordered lane. A row waiting for its
  retry holds back only the rows of its own lane. So an add then a removal of the same membership
  apply in that order, even if the add has to be retried.
- Applying an ordered write after a later membership write is safe. The ordered writes that can
  state or remove these edges read the database when they apply: an entity update loads the
  entity, or deletes it when it is gone or soft-deleted, and a relationship add checks the row and
  both ends. The ordered lane never removes a membership edge unconditionally.
- Nothing else changes: the single writer and its fence, the enqueue lock, the 500-row enqueue
  chunks, the 100-write drain budget, retries, backoff, the maintenance wait and dead letters. The
  acknowledged watermark is still the lowest queued id minus one, so a row applied early never
  moves it past an older row that is still queued. The projection reads as lagging when the oldest
  row of either lane is retrying or is 30 s old.

## Consequences

A membership change waits only behind other membership writes: the edges of other memberships
and the deletes of teams and users. A bulk write of other relationships no longer delays it. A bulk
change of memberships, such as a team edit or import that touches thousands of users, still
drains at one row per edge, now ahead of other queued writes, which wait behind it. Batching a bulk
call into one graph write was not done: the 4,885 rows include entity refreshes as well as edges,
and each edge add checks the database on its own. A rolling upgrade can drain with an older server
that ignores lanes; it delivers oldest first, as before. A new kind of write that can remove a
`<team> om:has <user>` edge without reading the database must go in the membership lane.
