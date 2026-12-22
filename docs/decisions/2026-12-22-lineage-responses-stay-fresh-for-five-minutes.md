# Lineage API responses stay fresh for five minutes, and every lineage write in the UI invalidates them

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** chirag-madlani
- **Guard:** `rest/queries/lineageQuery.test.ts` (cache hit, refetch after invalidation) and
  `utils/EntityLineagePureUtils.test.ts` (`addLineageHandler`/`removeLineageHandler` invalidate on
  success only), and `components/Lineage/Lineage/Lineage.test.tsx` (edge-detail save and refetch)
- **Related:** `rest/queries/lineageQuery.ts`

## Context
The Lineage tab and Impact Analysis fetched lineage imperatively with no cache. Impact Analysis
unmounts on every switch to the graph, and leaving and returning to an asset's Lineage tab
refetches, so a large lineage was walked again each time. The app's React Query default
(`staleTime: 0`) refetches on every mount, so moving the calls onto React Query alone saves nothing.

## Decision
Lineage graph, entity-count and lineage-count responses (`lineageGraphQuery`,
`lineageByEntityCountQuery`, `lineagePagingQuery`) are fresh for 5 minutes (`LINEAGE_STALE_TIME`).
Every lineage write made in the UI (add, delete or update an edge, and the graph's refetch after
an edit) calls `invalidateLineageQueries()`. Data-quality lineage is the exception: it follows
test results, so it is stale at once and only shares concurrent requests.

## Consequences
Remounts and repeated expands within the window cost no request. Changes made outside the
lineage editor (an ingestion run, a node's owner, tier or soft delete) appear in an open
session only after the window, or after a lineage edit invalidates it; a page reload always
refetches. A new lineage write path must call `invalidateLineageQueries()`. Revisit the window if
users report stale lineage after ingestion, or if the server's lineage cache makes refetches cheap
enough to drop it.
