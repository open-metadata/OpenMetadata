# Lineage graph exports read whole layers

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LineageRepositoryTest#graphExportsAskForEveryNodeOfALayerThatOneSearchCanReturn`
- **Related:** open-metadata/OpenMetadata#40981

## Context
The graph-view CSV exports (`/lineage/export`, `/lineage/exportAsync`) built their
`SearchLineageRequest` without `layerSize`, so the schema default of 1,000 nodes per layer applied: a
root with 1,200 direct downstream assets exported 1,000 of them, with no warning. The Impact Analysis
export (`/lineage/exportByEntityCountAsync`) already reads up to 10,000 nodes.

## Decision
An export asks each layer for `AbstractLineageGraphBuilder.MAX_SEARCH_HITS` (10,000) nodes, the most
one search returns; `SearchRepository.exportRequest` is the one place that builds the request.

## Consequences
An export holds every node up to 10,000 per layer, the same bound as Impact Analysis. A layer past
10,000 nodes is still cut; lifting that needs paged search (`search_after`). The graph view itself
keeps its 1,000-node pages.
