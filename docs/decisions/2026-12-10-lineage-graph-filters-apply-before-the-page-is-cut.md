# Lineage graph filters apply before the page is cut

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial); v2 2026-12-11 (every route to a match is kept, and its
  other edges are sent as cross links); v3 2026-12-17 (shared slim-walk caching across filtered
  pages, reveals, and aggregations, plus in-memory FQN/displayName matching)
- **Deciders:** Adrià Manero
- **Guard:** `LineageFilterIT` (`getLineage_filter_findsMatchOutsideTheFirstPage`,
  `getLineage_upstreamFilter_keepsTheNodeBetweenMatchAndRoot`,
  `getLineage_filter_loadMoreOfANodePagesTheChildrenItsCountPromised`,
  `getLineage_filter_keepsANodeOnALongerRouteToAMatchAndSendsItsEdgeAsACrossLink`,
  `getLineage_parentFqnWithoutAFilterIsRefused`, `aggregate_*`),
  `SubResourceAuthorizationIT` (`lineageAggregate_*`, `lineageParentPage_*`,
  `lineageFilteredPage_keepsANodeTheRootReachesAnotherWay`,
  `lineageFilteredPage_dropsACrossLinkFromAHiddenNodeOnAnotherPage`,
  `lineageFilteredExport_keepsWhatTheRootReachesOnTheWholeLineage`,
  `lineageSearch_aFilteredPipelineKeepsTheTableItWrites`),
  `FilteredLineagePageTest`, `SearchLineagePermissionFilterTest`, `LineageDomainFilterTest`,
  `LineageSceneLoaderTest`, `LineageWalkQueryMatcherTest`, `AbstractLineageGraphBuilderTest`,
  `SearchRepositoryBehaviorTest`, `LineageResourceAggregateLineageTest`,
  `ElasticSearchAggregationRbacTest`, `OpenSearchAggregationRbacTest`,
  `EntityLineagePureUtils.test.ts`, `LineageBeyondLoadedPage.spec.ts`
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
- With a node-level filter, a lineage search walks the whole lineage within the requested depth
  (structural filters only, slim documents), finds the matches with one search over the walked
  nodes, and keeps every node on a route from the root to a match: a node is kept when a match can
  be reached from it along the walk's edges without stepping back toward the root. A node on a
  longer route is kept as well as the nodes on the shortest one, so the filtered graph shows every
  way data reaches the match, as the unfiltered graph does. Only the edges the walk follows count,
  so a route longer than the requested depth keeps nothing, as the unfiltered graph does not draw
  it either. An edge back toward the root, as in a cycle, keeps no node: no route from the root to
  a match needs it. `/getLineage`,
  `/getLineage/{direction}` and the focused scenes of the hierarchical lineage map ask for a graph
  page (`graphPage`), cut only then by the rules below, at their own size. Any other caller, such
  as the CSV export or the MCP root cause tool, gets every kept node and every edge between them.
  Whole documents are loaded for the returned nodes only.
- A node's children are its kept neighbours one level further from the root, in FQN order. The
  root's children are paged by `from` and `size`; each deeper level shows at most `size` children
  of the nodes shown above it. Each node's `paging` count is its number of kept children. A client
  pages the rest by asking `/getLineage/{direction}` for the root, with the same filter and depth,
  `parent_fqn` set to that node and `from` to the children it shows. The page comes from the same
  walk from the root, so it holds exactly the children the count promised, at their depth from the
  root. Asking for the node itself instead would walk from it: on a diamond, a node the root
  reaches directly would become its child, and the page would repeat or move nodes.
- `parent_fqn` needs a node-level filter that keeps paths, and is a 400 without one: only the
  filtered walk counts children this way. A parent the caller cannot view is a 403, as a root is.
- For the count to hold, a graph page links each parent only to the children shown under it,
  always its first children in name order, in `upstreamEdges` and `downstreamEdges`. Every other
  edge the walk followed between two kept nodes (between nodes of the same level, on a longer
  route, or back toward the root) is a cross link, sent in `crossEdges` with the page that shows its target. A cross link
  is drawn but never counted as a child, and its source may be on a page not loaded yet: the graph
  keeps the cross links it has received and draws each one once both its ends are loaded. The
  hierarchical lineage map pages nothing, so its focused scenes draw cross links as their other
  edges.
- What a non-admin may see of a filtered lineage, a graph page (root or parent) or an export, is
  decided on the whole lineage it is cut from, walked from the root without the node-level
  filter: the domain filter and the view-permission filter keep the nodes the root reaches through
  nodes the caller may see, there as on an unfiltered graph, and the result keeps only those. A
  graph page's own edges cannot decide it: they are only tree links, and a parent page leaves the
  root out. This is the rule `filterPage` applies to entity-count pages
  (ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view, v2), whose graph is
  likewise walked without the node-level filter, and it checks up to 10,000 nodes, as the
  aggregation does. A graph page draws only links the walk found, so a page node the root
  reaches through visible nodes on the page itself is settled there; the whole lineage is walked
  only when a visible node is cut off on the page (its drawn parent is hidden, or the page is a
  parent page), or when a cross link names a node on another page, which the page cannot judge. Any other filtered lineage, an export included, draws every edge between its
  nodes, some the walk never followed, so it is always decided on the walk. One request walks the
  whole lineage once, for both checks: the walk is held for that request only, for at most a
  minute, and the server holds at most ten walks' worth of nodes at the 10,000-per-level ceiling. A node kept whose drawn parent is hidden is shown without
  an edge to it.
- The root carries its child count for each requested direction, with or without a filter.
- `POST /v1/lineage/aggregate` runs a `/search/aggregate` request over every entity of an entity's
  lineage within the given depths. It authorizes the root and filters the walked lineage by domain
  and view permission as `/getLineage` does, so it never counts or names a node the graph would
  hide. Because it covers the whole lineage, it checks up to 10,000 nodes for a non-admin, the
  ceiling of ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request, not the 1,000 a page
  of search lineage checks. The graph's filter dropdown uses it.
- A walked node with no edge from the level above (the tables a pipeline or stored procedure root
  writes, which an edge names only as its pipeline) hangs off the root. An edge is drawn only
  between two shown nodes, so a node kept at one end of an edge the root carries keeps the other
  end too, and the edge that joins them to the root is drawn.
- The graph's search box finds matches with one request to that aggregation per search of two or
  more characters (FQN or display name containing the text, within the graph's filter), and draws
  a match that is not loaded yet by asking `/getLineage` for the root
  narrowed to the match's `fullyQualifiedName`, which is therefore a node-level filter field.
  That answer holds one node and its path, so its counts are not the graph's: the nodes a search
  draws carry no child counts, and show no "Load more" for their own children until the graph is
  loaded again.
- A walk reads at most 10,000 documents per level, the search engine's default result window.

## Consequences
A filter finds every match within the depth, so the graph and Impact Analysis agree, and every
route to a match is shown. A REST caller of a filtered `/getLineage` gets the parent-to-child edges
in `upstreamEdges` and `downstreamEdges` and every other edge between kept nodes in `crossEdges`,
where the path preserver this replaces mixed them; internal callers that do not page, such as the
export and the MCP root cause tool, still get every edge between kept nodes in the first two. A
cross link to a node on another page makes a non-admin's graph page take the whole walk. A filtered
request costs a whole-lineage walk of slim documents plus two searches; results of filtered
requests are not cached.

Two limits cut a filtered lineage without saying so. A walk reads at most 10,000 nodes per level,
the search engine's default result window (`index.max_result_window`): a level beyond that is cut at
10,000, so a match past it is not found, and neither the response nor the graph says the level was
cut. For a non-admin, at most 10,000 nodes of the walk are checked for view permission
(ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request): the rest are hidden, and only a
server log line records it. Both are accepted for now, since the lineages measured are well below
them (the largest reported level holds 1,477 nodes, the whole lineage about 6,600). Revisit when a
level nears 10,000 nodes: read past the window with `search_after` under one configurable budget,
check the nearest nodes first, and tell the caller when a result is cut.

A non-admin's filtered graph page walks the whole lineage a second time only when a visible node
is cut off on it, which every parent page is; a non-admin's filtered export always does. A domain-restricted user's graph always carries a
domain clause, so every load, expand and Load more of theirs takes the whole walk. Measured on a
local server (median of 7, the domain clause on every filtered load): on 1,500 direct children, a
graph load took 39 ms without the clause and 113 ms with it as admin, 119 ms as a plain non-admin
and 113 ms as a domain-restricted user; on 5,100 nodes over two levels, 40 ms without the clause
and 281, 301 and 283 ms with it. Deciding visibility on the whole walk for every page, without
first settling the page's own nodes, had cost 255 and 295 ms, and 613 and 811 ms. As admin, the
filter options took 205 ms and a search 285 ms on 5,100 nodes. That cost was accepted so that those users
see every node of their domain, not one page of it.
Revisit if domain-scoped graph loads become a latency complaint.

## Amendment (v3, 2026-12-17)

### Decision
- Whole-lineage slim walks for filtered `/getLineage` pages, single-FQN node reveals, and
  `POST /v1/lineage/aggregate` share one field projection (`AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS`,
  which includes `displayName` and `domains.fullyQualifiedName`) and stamp the authorized root's
  `entityType`, `rootId`, and `isConnectedVia(root.getType())` so all three paths hit the same
  `LineageGraphCache` slot when `enableCaching` is enabled.
- `LineageWalkQueryMatcher` evaluates exact `fullyQualifiedName` `term` filters (used when revealing
  a selected search match) and case-insensitive `fullyQualifiedName` / `displayName.keyword`
  `wildcard` clauses (used by the lineage search combobox) in memory against the walked nodes:
  - A sole `fullyQualifiedName` reveal resolves against the walked nodes with zero ES/OS match
    queries; combined with additional filters it narrows the match query to that single FQN hash.
  - Matching name/FQN wildcard clauses are stripped from the `/v1/lineage/aggregate` ES/OS query
    (preserving `minimum_should_match: 0` when all `must` clauses are stripped alongside an optional
    `should` clause with no active `filter`), and `terms.include` is omitted on both Elasticsearch
    and OpenSearch when the pattern is empty or the match-all `".*"`.

### Consequences
- Searching and revealing nodes in large lineages avoid full-index leading-wildcard scans, redundant
  `".*"` terms regex compilation, and repeated multi-hop walks when `LineageGraphCache` is enabled.
- Because `displayName` is included in the cached slim walk and `LineageGraphCache` is currently
  invalidated on lineage edge mutations rather than entity metadata edits, deployments where
  `lineageSettings.graphPerformanceConfig.enableCaching` is `true` (the schema default in
  `lineageSettings.json` and fallback in `LineageGraphConfiguration`, whereas fresh installs
  currently seed `false` in `SettingsCache`) accept up to `cacheTTLSeconds` (default 300s) of
  staleness for `displayName`-based lineage search matches after an entity rename, and in-memory
  matching uses `Locale.ROOT` case folding rather than ES/OS analyzer folding. Revisit by wiring
  `LineageGraphCache` invalidation on entity `displayName` updates if post-rename staleness becomes
  a user complaint.
