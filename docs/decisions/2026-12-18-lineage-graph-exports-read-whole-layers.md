# Lineage graph exports read whole layers and authorize the whole lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LineageRepositoryTest#graphExportsAskForEveryNodeOfALayerThatOneSearchCanReturn`,
  `SearchLineagePermissionFilterTest#aLineageExportChecksUpToTenThousandNodes`,
  `SearchLineagePermissionFilterTest#anImpactAnalysisExportChecksItsPageAgainstUpToTenThousandNodes`
- **Related:** open-metadata/OpenMetadata#40981, ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request

## Context
The graph-view CSV exports (`/lineage/export`, `/lineage/exportAsync`, `/lineage/exportColumnImpactAsync`)
built their `SearchLineageRequest` without `layerSize`, so the schema default of 1,000 nodes per layer
applied: a root with 1,200 direct downstream assets exported 1,000 of them, with no warning. For a
non-admin the export was then authorized with the page ceiling of 1,000 references, which hid the rest
unchecked: on the same lineage a DataConsumer got 742 of 2,400 rows. The Impact Analysis export
(`/lineage/exportByEntityCountAsync`) read up to 10,000 nodes, but a non-admin's page was checked
against a graph read at 1,000 nodes per layer and authorized at 1,000 references, so it was cut the
same way.

## Decision
An export asks each layer for `AbstractLineageGraphBuilder.MAX_SEARCH_HITS` (10,000) nodes, the most
one search returns; `SearchRepository.exportRequest` is the one place that builds the request.
`SearchLineagePermissionFilter.filterLineageFor` and `filterPageFor`, which only exports call,
authorize with the whole-lineage ceiling (10,000), as the lineage filter options do. The graph an
entity-count page is checked against is read up to the filter's own ceiling per layer: a filter reads
no more of a layer than it will check.

## Consequences
An export holds every node up to 10,000 per layer, the same bound as Impact Analysis. A layer past
10,000 nodes is still cut, and a non-admin export past 10,000 nodes still fails closed; lifting either
needs paged search (`search_after`) and a measured authorization cost. The graph view itself keeps
its 1,000-node pages, and the paged Impact Analysis view keeps reading and checking 1,000.
