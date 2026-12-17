# Lineage counts cover only the assets the caller can view

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Search and lineage maintainers
- **Guard:** `LineageCountVisibilityIT`; `SearchLineageVisibilityTest`
  (`graphVisibilityKeepsEveryNearRootNodeWhenWalkExceedsCeiling`,
  `graphVisibilityDecidesWidePageOverThousandWithoutDroppingPageNodes`,
  `graphCountsOfAPageNodeCoverItsNeighboursPastTheCeiling`,
  `theCeilingAuthorizesAtMostAThousandNodesBeyondThePage`);
  `SearchRepositoryBehaviorTest.aDomainOnlyPageKeepsADecidedNodeWhoseLinkToTheRootIsOnAnotherPage`;
  `LineageRepositoryTest.testExportByEntityCountCsvAsync_CutsItsPageFromWhatTheCallerMayView`
- **Related:** open-metadata/OpenMetadata#40840, open-metadata/OpenMetadata#40841, supersedes
  ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view; keeps the ceiling of
  ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request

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
  narrowed to their domains.
- **Pages agree with counts.** Entity-count pages and the entity-count CSV export are cut from that
  decided set. A page cut from it is not checked again on its own edges: a page taken from the middle
  of a depth need not hold the node that links one of its nodes to the root.
- **Callers who see everything.** A direction whose walk met no node the caller may not see is
  counted as it is, so such a caller gets an admin's numbers. Admins take no walk. Only those results
  use the entity-count cache.
- **Decision order.** When a walk names more assets than one request authorizes, a graph request
  decides the nodes of the page it returns first, then their neighbours (which those nodes' counts
  cover), then the rest in order of distance from the root, ties by FQN. Every other walk is decided
  by distance from the root. The ceiling therefore leaves out the farthest nodes.
- **Ceiling.** A request for one page still authorizes at most 1000 references, and a request that
  covers a whole lineage up to the 10,000 of
  ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request. A graph page with more than 1000
  nodes is decided whole, up to 10,000. Past the ceiling, nodes are hidden unchecked and not counted.

## Consequences
Counts, pages and the graph agree for every caller. A non-admin's graph request costs one more walk
(one level past the requested upstream depth, slim documents) and an entity-count page or
`/getPaginationInfo` one walk per counted direction, each followed by one batched authorization; their
entity-count results are not cached. Graph layer pages are still cut before the filter, so a page can
hold fewer nodes than its `size`. Revisit if graph pages are cut from the decided set, or if the
per-node authorization cost drops enough to decide whole walks.
