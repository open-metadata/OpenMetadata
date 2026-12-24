# Lineage overviews are counted when they are opened

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `OverviewGroupingTest`, `OverviewCounterTest`, `GroupLineageTest`, `ServiceLineageIT`,
  `DomainLineageRefcountIT`, `ServiceLineageRefcountIT`, `DataProductLineageRollupIT`
- **Related:** ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables

## Context

How services, domains and data products depend on each other was kept as stored totals, moved by
every lineage, domain and ownership write. The totals drifted and needed a command to rebuild them.

## Decision

- **Whatever shows services, domains or data products goes through every edge once and counts**:
  their lineage graph, the lineage map, the platform view and
  `GET /v1/lineage/impact/overview/{by}`, which also counts by architecture layer. Nothing is
  stored, so nothing can drift.
- **`GroupLineage` offers the counted edges as a `LineageEdgeStore`,** so the walker that follows
  assets follows services too, with the same depth, limits and visibility.
- A pair of assets counts once, however many sources report it. A soft-deleted asset is not counted.
- **An edge a pipeline runs is drawn through the pipeline's service.** The direct edge between the
  two services is drawn only for pairs that no pipeline runs, so one flow is not drawn twice.
- Lineage that people draw between two services, domains or data products is stored like any other
  edge, and is shown beside the counted ones with its description.
- The service is the first part of the asset's name. A domain comes from the asset or the nearest
  container that has one, a data product from the asset, a layer from its tag or name pattern.
- **One count runs at a time, and a request takes the result of one that started after it asked.** A
  removed edge is therefore gone from the next answer. A count that takes over a second is reused
  for 5 minutes, and `refresh=true` counts again.
- The overview is for admins, because it covers assets anyone else may not see. The lineage map
  shows other people what they may see. It checks each asset only for a caller whose policies depend
  on the asset; anyone else gets the map an admin gets.
- `POST /v1/lineage/impact/counts` answers for up to 1,000 assets at once how many each is joined to
  directly, of those the caller may see. Rankings and coverage reports used to count the search list.

## Consequences

Memory grows with the number of assets, about 40 bytes each, and not with edges. The stored totals
stay until the release that removes the old rows, so going back needs no rebuild. They can differ
from what is counted: they still include soft-deleted assets, and whatever they had drifted by.

For a caller whose policies depend on the asset, the map looks at the first 10,000 assets that
something leads to, and says that it is a sample.
