# Lineage counts cover only the assets the caller can view

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Search and lineage maintainers
- **Guard:** `LineageCountVisibilityIT`; `SearchLineageVisibilityTest`
  (`graphVisibilityKeepsEveryNearRootNodeWhenWalkExceedsCeiling`,
  `graphVisibilityDecidesWidePageOverThousandWithoutDroppingPageNodes`,
  `graphCountsOfAPageNodeCoverItsNeighboursPastTheCeiling`,
  `theCeilingAuthorizesAtMostAThousandNodesBeyondThePage`,
  `aWalkCutByItsPerHopLimitDoesNotCountNodesItNeverDecided`,
  `aWalkAsLargeAsItsPerHopLimitIsCountedOverItsDecidedNodes`,
  `visibilityWalksReadAsManyNodesAHopAsTheCountsWithSlimDocuments`,
  `aGraphPageDropsAnAssetThatSharesADecidedFqnButIsHiddenFromTheCaller`,
  `anEntityCountPageDropsAnAssetThatSharesADecidedFqnButIsHiddenFromTheCaller`,
  `anUpstreamWalkMissingASoftDeletedParentIsCountedOverItsDecidedNodes`,
  `anUpstreamWalkMissingAParentItsStructuralFilterLeavesOutIsCountedOverItsDecidedNodes`,
  `aGraphPageKeepsALinkToADecidedNodeOnAnotherPage`,
  `anEntityCountPageKeepsALinkToADecidedNodeOnAnotherPage`,
  `anEntityCountPageDropsALinkToAnotherAssetUnderADecidedFqn`,
  `anEntityCountPageDropsALinkToAnotherAssetUnderAPageNodesFqn`,
  `aGraphPageDropsALinkToAnotherAssetUnderAPageNodesFqn`,
  `aFilteredLineageDropsAnAssetThatSharesADecidedFqnButIsHiddenFromTheCaller`,
  `aFilteredLineageDropsALinkToAnotherAssetUnderADecidedFqn`,
  `aFilteredGraphPageDecidedOnItselfDropsALinkToAnotherAssetUnderAPageNodesFqn`,
  `theCeilingDecidesAtLeastAsManyNodesAsAWalkReadsInOneHop`,
  `anEntityCountPageDeeperThanItsMaxDepthIsDecidedToItsNodeDepth`,
  `aConnectedViaWalkHoldingAPipelineWithinItsDepthIsCountedOverItsDecidedNodes`);
  `AbstractLineageGraphBuilderTest.aFilteredGraphPageDecidesItsOwnNodesFirst`;
  `ESLineageGraphBuilderTest` and `OSLineageGraphBuilderTest`
  (`getLineagePaginationInfo_partialVisibility_countsDepthsThroughCountedNodesOnly`,
  `walkLineage_stopsAfterTheHopThatTakesItPastItsNodeLimit`,
  `walkLineage_doesNotCacheAWalkThatStopped`,
  `walkLineage_answersARepeatedCompleteWalkFromTheCache`);
  `SearchRepositoryBehaviorTest.aDomainOnlyPageKeepsADecidedNodeWhoseLinkToTheRootIsOnAnotherPage`,
  `SearchRepositoryBehaviorTest.aWalkForACallerLimitedByDomainDoesNotStopOnNodesTheirDomainsLeaveOut`;
  `LineageRepositoryTest.testExportByEntityCountCsvAsync_CutsItsPageFromWhatTheCallerMayView`
- **Related:** open-metadata/OpenMetadata#40840, open-metadata/OpenMetadata#40841, supersedes
  ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view; keeps the ceiling of
  ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request;
  ADR:2026-12-07-search-lineage-roots-resolve-by-type-and-id

## Context
Lineage responses carry counts next to the graph: the totals and per-depth counts of a lineage's
pagination info, and each node's upstream and downstream counts, which the UI uses to page and to
offer "load more". They agree with the pages and the graph only when they are taken over the assets
the response shows. ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view decided
which assets a response shows, and kept `/getPaginationInfo` as numbers taken separately. Taking the
counts over the same assets means deciding a walk larger than one page, which can name more assets
than one request authorizes, so the order in which they are decided matters too.

## Decision
Everything in ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view stands except
its `/getPaginationInfo` rule and the order and size of its ceiling:

- **Counts.** For non-admins, `/getPaginationInfo`, the pagination info of
  `/getLineageByEntityCount`, and each node's `entityUpstreamCount` and `entityDownstreamCount` on
  `/getLineage` and `/getLineage/{direction}` (filtered pages included) count only the nodes the root
  reaches through nodes the caller can view: the rule the pages already use. Each counted direction
  is decided on a walk from the root within its depth; for a domain-only caller the walk is first
  narrowed to their domains. An entity-count request is walked as deep as it reads: its node depth
  when that lies past its max depth. Per-depth counts go on from a depth only through counted
  nodes, so no node is counted through a node the caller cannot view. A node the root reaches at
  two depths (a diamond) can still be counted at both on the `maxDepth`-only path, for every caller;
  that case is tracked on its own.
- **Pages agree with counts.** Entity-count pages and the entity-count CSV export are cut from that
  decided set. A page cut from it is not checked again on its own edges: a page taken from the middle
  of a depth need not hold the node that links one of its nodes to the root. Nodes are keyed by FQN,
  which assets of different types can share
  (ADR:2026-12-07-search-lineage-roots-resolve-by-type-and-id), so a page searched apart from its
  walk keeps a node only when its asset is the one decided under that key, or another the caller
  can view. A page keeps its links to decided nodes on other pages (an entity-count page's links to
  the depth before, a filtered page's cross links), and a link ends at the asset the page holds
  under its FQN or the one decided under it, never another asset under that FQN. Totals count FQNs,
  so a page that drops such an asset holds one node fewer than its totals. The filtered lineage of
  the CSV export is cut from its walk and checked the same way.
- **Callers who see everything.** A direction whose walk met no node the caller may not see, and
  was not cut by its limits (below), is counted as it is, so such a caller gets an admin's numbers.
  Admins take no walk. Only those results use the entity-count cache.
- **Decision order.** When a walk names more assets than one request authorizes, a graph page
  decides its own nodes first (for a filtered or `parent_fqn` page, the nodes it shows, which are
  selected from the walk before any is decided), then their neighbours (which those nodes' counts
  cover), then the rest in breadth-first order from the root. Every other walk is decided in that
  breadth-first order alone. The breadth-first order takes each node's neighbours by FQN; nodes it
  does not reach come last, by depth and then FQN. The ceiling therefore leaves out the farthest
  nodes.
- **Ceiling.** A request for one graph page still authorizes at most 1,000 references, and a
  request that covers a whole lineage up to the 10,000 of
  ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request. `/getPaginationInfo`,
  `/getLineageByEntityCount` and the entity-count CSV export count a whole lineage within their
  depths, so they decide up to 10,000. A graph page with more than 1,000 nodes is decided whole, up
  to 10,000. Past the ceiling, nodes are hidden unchecked and not counted.
- **Walk limit.** Every walk that decides counts reads up to 10,000 nodes per hop, as many as the
  count traversals read. A direction is never counted as it is when its walk may have been cut:
  when it names more nodes than the ceiling authorizes, or as many nodes besides its root as one hop
  reads. Such a direction is counted over its decided nodes only. The count walks
  (`/getPaginationInfo`, entity-count pages and their export) stop after the hop at which they hold
  more than the ceiling's 10,000 nodes: the ceiling never decides more, so reading on would change
  no decision. They are not sized or run through a graph strategy first. A caller limited by domain
  is left with fewer nodes than the walk reads, because the domains are pruned after it, so their
  walk is not stopped and the ceiling decides at most 10,000 of the nodes left; the price is a walk
  bounded only by its depths. Graph pages are not stopped: their walks are sized and run through a
  graph strategy as before.
- **Unfetched parents.** Upstream counts count a node's upstream entries, while the walk holds a
  node only for a document it fetched. A direction whose walk names a parent within its depth that it
  holds no node for (one soft-deleted, or one the request's structural filter leaves out) is counted
  over its decided nodes only, so the totals count what the pages show. An admin's counts are left as
  they were and still count such entries.
- **Pipelines as edges.** Upstream counts of a pipeline or stored procedure root also search, at
  every depth, for lineage that runs through that depth's nodes as an edge's pipeline; its walk does
  so at the root only. A direction whose walk holds a pipeline or stored procedure past the root and
  within its depth is counted over its decided nodes only. An admin's counts are left as they were.

## Consequences
Counts, pages and the graph agree for every caller. A non-admin's graph request costs one more walk
(one level past the requested upstream depth, slim documents) and an entity-count page or
`/getPaginationInfo` one walk per counted direction (slim documents, up to 10,000 per hop, and
stopped once it holds more than 10,000 nodes, unless the caller is limited by domain), each followed by one batched authorization of up to 10,000
references. The UI asks for `/getPaginationInfo` on every entity page, to depth 10,000, so this runs
on each non-admin entity page view; their entity-count results are
not cached unless the caller sees everything. Graph layer pages are still cut before the filter, so a page can
hold fewer nodes than its `size`. Revisit if graph pages are cut from the decided set, or if the
per-node authorization cost drops enough to decide whole walks.
