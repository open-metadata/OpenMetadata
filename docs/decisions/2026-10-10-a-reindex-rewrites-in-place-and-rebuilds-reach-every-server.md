# A reindex rewrites unchanged indexes in place, and a new-index rebuild receives every server's live writes

- **Status:** Accepted
- **Revisions:** v1 2026-10-10 (initial); v2 2026-12-19 (the staged indexes of a rebuild and the
  retries of its bulk writes follow the decisions main took meanwhile; this record's own
  `search_index_write_route` table, outage retry and bulk connection pool were never released)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `SearchReindexInPlaceIT`, `SearchReindexInPlaceRunIT`,
  `StagedIndexClusterRoutingIT`, `SearchIndexPartitionStartIT`, `SearchIndexPromotionIT`,
  `ReindexModePlannerTest`, `StagedIndexCompletenessTest`, `DefaultRecreateHandlerTest`
- **Related:** `docs/plans/2026-10-06-database-search-indexing-design.md`,
  `docs/plans/2026-10-06-database-projection-implementation.md` (in-place reindex, steps 1 and 3),
  ADR:2026-10-10-search-writes-are-ordered-by-when-their-content-was-read,
  ADR:2026-12-16-live-writes-reach-both-the-live-and-the-staged-index-on-every-server,
  ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes,
  ADR:2026-11-24-bulk-items-rejected-for-capacity-are-re-sent

## Context

A full reindex promoted an empty index for every type it could not refill, which erased pipeline
execution history. On several servers, a rebuild promoted an index that missed the live writes the
other servers handled, because only the server running the rebuild knew the staged index. A failed
or stopped run could still replace a complete serving index with a partial one.

## Decision

- Each type is rewritten in place with guarded upserts plus a sweep of documents whose rows are
  gone, rebuilt into a new index when its mapping hash changed or `force` is set, or skipped.
- A new-index run makes its staged indexes known to every server the way
  ADR:2026-12-16-live-writes-reach-both-the-live-and-the-staged-index-on-every-server decides. The
  types rewritten in place travel in the same job row (`inPlaceIndexMapping`); a run that only
  rewrites in place has nothing to route and does not wait for the servers to learn of it.
- While a type has a staged index, a live edit writes its whole document rather than the changed
  fields: the staged index may not hold the document yet, and a partial one written there would look
  complete to the check below.
- A failed run never replaces a serving index that holds documents, and discards what it staged.
  This replaces promoting a partial index over a populated one. Before a new index is promoted,
  rows the partitions did not reach are written to it.
- Each partition records the key it starts after when the job is created, instead of finding it
  with `OFFSET`.

## Consequences

A routine reindex keeps the serving index and its history; only a mapping change or `force` builds
new indexes. Rebuilding into a new index costs every server a second write per document for the
rebuild's duration. A search outage longer than a bulk's two-minute deadline fails the documents
it carried: in place they keep their previous content, and a rebuild that lost any is not promoted
over a populated index.
