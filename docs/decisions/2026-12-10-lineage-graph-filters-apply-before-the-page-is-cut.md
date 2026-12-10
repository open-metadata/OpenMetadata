# Lineage graph filters apply before the page is cut

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `LineageFilterIT` (`getLineage_filter_findsMatchOutsideTheFirstPage`,
  `getLineage_upstreamFilter_keepsTheNodeBetweenMatchAndRoot`, `aggregate_*`),
  `SubResourceAuthorizationIT#lineageAggregate_leavesOutNeighboursTheCallerCannotView`,
  `FilteredLineagePageTest`, `LineageBeyondLoadedPage.spec.ts`
- **Related:** ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request,
  ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view

## Context
The lineage graph shows a page of each level (`size`, 50 by default in the UI). A filter on a node
field (service, domain, owner, tag, name...) was applied to that page only: `/getLineage` walked
the graph one page per level, then matched the nodes it had loaded. On an asset with 1,477 direct
downstream nodes, a match outside the first page was never found, and the filter dropdown listed
only values of the loaded nodes. Impact Analysis did not have the problem because it walks the
whole lineage first.

## Decision
- With a node-level filter, `/getLineage` and `/getLineage/{direction}` walk the whole lineage
  within the requested depth (structural filters only, slim documents), find the matches with one
  search over the walked nodes, keep the nodes on the path from the root to each match, and only
  then cut the page. Whole documents are loaded for the returned page only.
- A node's children are its kept neighbours one level further from the root, in FQN order. The
  root's children are paged by `from` and `size`; each deeper level shows at most `size` children
  of the nodes shown above it. Each node's `paging` count is its number of kept children, so a
  client pages the rest by asking for that node with the same filter, `from` set to the children
  it shows, and the depth left below that node.
- The root carries its child count for each requested direction, with or without a filter.
- `POST /v1/lineage/aggregate` runs a `/search/aggregate` request over every entity of an entity's
  lineage within the given depths. It authorizes the root and filters the walked lineage by domain
  and view permission exactly as `/getLineage` does, so it never counts or names a node the graph
  would hide. The graph's filter dropdown uses it.
- The graph's search box finds matches with that aggregation over `fullyQualifiedName` and
  `displayName`, and draws a match that is not loaded yet by asking `/getLineage` for the root
  narrowed to the match's `fullyQualifiedName`, which is therefore a node-level filter field.
- A walk reads at most 10,000 documents per level, the search engine's default result window.

## Consequences
A filter finds every match within the depth, so the graph and Impact Analysis agree. A filtered
request costs a whole-lineage walk of slim documents plus two searches; results of filtered
requests are not cached. A level with more than 10,000 nodes is still cut at 10,000. Revisit if
levels that large appear, which would need a scrolling walk.
