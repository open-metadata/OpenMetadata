# The Pinecone connector removes only its own lineage edges, and only when the records prove them stale

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `ingestion/tests/unit/topology/database/test_pinecone.py` (`TestStaleLineage`,
  `TestContainerResolver`, `test_a_read_says_whether_it_reached_the_end_of_the_namespace`)
- **Related:** #40072, ADR:2026-11-09-override-view-lineage-deletes-only-for-a-provably-tableless-view

## Context

With `sourceUriField` set, each namespace gets lineage from the storage containers holding the
files its records were embedded from. Those files move and get deleted, so edges an earlier run drew
go stale. Other tools draw container-to-table edges too, the sink never updates an existing edge's
description, and a run sees only part of a large namespace. Container lookups go through the search
index, which can fail or lag behind.

## Decision

- The connector's edges are `ExternalTableLineage` container-to-table edges whose description
  contains `Records in this namespace were embedded from`. The description holds no counts, since
  the sink keeps the first one written.
- Each cited URI resolves to the single most specific ingested container: the file, else its
  nearest folder, else the bucket. A path two containers share resolves to none. A search hit
  counts only when its `fullPath` is the path asked for, since the search reads `*` and `?` in a
  path as wildcards.
- An earlier edge from a container is removed only when the run read every record of the
  namespace, and either no cited URI lies under the container or every URI under it resolved to a
  container strictly inside it. The read proves it read every record when it reached the end of
  the namespace (a serverless listing ran out of pages, or a pod index's query came back short of
  its top K) and holds at least as many records as the listing counted.
- A URI under the container that does not resolve (including a failed search), or that resolves no
  deeper than the container (the search missed it), keeps the edge.
- A namespace gets edges from at most its 200 most cited containers. After a full read, an earlier
  edge from a container that is still cited but no longer among those 200 is removed too.
- A stale edge whose delete fails, whether the server rejects it or the request does not reach the
  server, is reported and left for the next run; the run's other edges are still drawn. An edge
  the server no longer has (404) counts as removed.

## Consequences

Edges do not flap when the search fails or lags, and edges others drew are never touched. In a
namespace larger than `lineageRecordLimit`, an edge outlives its file until a run reads the whole
namespace. A pod index's query returns at most 1,000 records, so in a pod namespace of 1,000
records or more, edges are never removed.
