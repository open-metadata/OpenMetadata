# Team membership graph writes have their own lane in the live-write queue

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** OpenMetadata maintainers (search, graph and access control)
- **Guard:** `RdfLiveWriteLaneTest`, `RdfLiveWriteRecoveryIT`
  (`aMembershipChangeOvertakesOrderedRowsButNotAnOlderRowWhoseLaneIsUnknown`,
  `aMembershipWriteAwaitingItsRetryHoldsBackEveryWriteQueuedAfterIt`)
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
graph's `<team> om:has <user>` edges differ from the database, so results are narrower than they
should be while such a read is served. They never get wider. A backlog also has a second effect,
which this decision does not change: once the oldest queued row is 30 s old, the graph reads as
lagging and graph reads are refused (see Consequences).

## Decision

- Each queue row has a lane (`rdf_live_write_queue.lane`, 2.2.0 migration, indexed with `id`).
  `RdfLiveWriteLane.of` puts in the **membership** lane:
  - the add or removal of a team-to-user `has` edge;
  - the delete of a team or a user. It removes every edge that touches the entity, so it must stay
    in order with that entity's membership edges. Without this, a user's restore could re-add an
    edge that the user's earlier delete, still queued, then removes.

  Every other write goes in the **ordered** lane, and so does any payload that is not a live
  write.
- The store reads the lane from the payload when it enqueues, so producers and the writer are
  unchanged. The column is nullable and has no default: a row queued before the migration, or by
  an older server during a rolling upgrade, has an **unknown** lane (`NULL`). It may hold a
  membership write.
- A drain step applies, in this order of preference:
  1. the oldest membership write, if it is due and no row of unknown lane is older than it;
  2. otherwise the oldest row of the queue, of any lane, if it is due.

  If neither is due, nothing is applied. So:
  - membership writes keep their own order, so an add then a removal of the same membership
    apply in that order, even if the add has to be retried;
  - a row of unknown lane is never overtaken by a membership write. While one is queued ahead of
    the oldest membership write, the queue is delivered by id alone, as before lanes;
  - an ordered write, or one of unknown lane, is applied only when it is the oldest row, so it
    never overtakes a membership write. A membership write waiting for its retry holds back every
    row queued after it, and the queue stalls as it did before lanes. Without this, a team's or
    user's delete waiting for its retry would let the restore that followed it apply first, and its
    retry would then remove the restored entity and its edges;
  - an ordered write waiting for its retry holds back every row after it except membership
    writes.
- Applying a membership write before an older ordered write is safe, also while that ordered
  write waits for its retry. A membership add checks the relationship row and both ends when it
  applies. A membership removal and a team's or user's delete remove triples without reading the
  database, so the older ordered write applies after them. Every ordered write that can state
  those triples reads the database when it applies: an entity update loads the entity, or deletes
  it when it is gone or soft-deleted, and a relationship add checks the row and both ends. The
  entity load bypasses the in-process and Redis entity caches, since an asset's cached read bundle
  can still name an owner whose delete was applied first. So it projects the current state and
  cannot bring back what the database no longer holds. The ordered lane never removes a membership
  edge, or the triples of a team or a user, without reading the database. The reverse, an ordered
  write before an older membership write, is not safe, so it is not allowed.
- Nothing else changes: the single writer and its fence, the enqueue lock, the 500-row enqueue
  chunks, the 100-write drain budget, retries, backoff, the maintenance wait and dead letters. The
  acknowledged watermark is still the lowest queued id minus one, so a row applied early never
  moves it past an older row that is still queued. The projection reads as lagging when the oldest
  row of the queue, or the oldest membership write, is retrying or is 30 s old.

## Consequences

A membership change waits only behind other membership writes: the edges of other memberships
and the deletes of teams and users. A bulk write of other relationships no longer delays it.

The gain in what users see is limited. Once the oldest queued row of any lane is 30 s old (or is
retrying), and no maintenance is pausing writes, the projection reads as lagging
(`RdfLiveWriteStore.isDegraded`), `RdfProjectionStateResolver` reports it as `DEGRADED`, and graph
reads that need a ready projection, every non-admin graph read among them, are refused. So the
earlier delivery of a membership edge helps during roughly the first 30 s of a backlog, and again
once the oldest queued row is under 30 s old; in between, the read is refused whether or not the
edge has arrived. Whether a healthy but long backlog should refuse reads is not decided here. Rows
of unknown lane drain in id order first, so lanes take effect once the rows queued before the
upgrade, and those of any older server still running, are delivered. A bulk change of
memberships, such as a team edit or import that touches thousands of users, still drains at one
row per edge, now ahead of other queued writes, which wait behind it. Batching a bulk call into
one graph write was not done: the 4,885 rows include entity refreshes as well as edges, and each
edge add checks the database on its own. A rolling upgrade can drain with an older server that
ignores lanes; it delivers oldest first and waits on the oldest row's retry, as before. A new kind
of write that can remove a `<team> om:has <user>` edge, or a team's or user's triples, without
reading the database must go in the membership lane.
