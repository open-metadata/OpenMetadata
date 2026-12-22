# Impact Analysis counts each asset once, from one cached walk of its lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LineageDepthWalkTest`, `LineageImpactAnalysisCountsIT`
- **Related:** ADR:2026-12-09-lineage-csv-export-columns-are-append-only

## Context
Impact Analysis (`getLineageByEntityCount`), its CSV export and `getPaginationInfo` each walked the
lineage depth by depth on every request. An asset reached through a second, longer path was added
to every depth that reached it, so the badge counted it again, the table listed it at its deepest
depth, and the depth-1 view held fewer assets than the depth-1 badge. `getPaginationInfo` skipped the
last requested depth downstream and filed the direct parents under depth 0 upstream. A node-level
filter loaded the whole document of every match before cutting a page of 50, and nothing was
cached, so every page and filter change walked again. On a 6.9k-asset, 42k-edge lineage a filtered
page took over a second on `main` and four seconds on 2.0. A filtered export dropped every asset
whose parents the filter left out.

## Decision
- **Each walked asset sits at the shallowest depth it is reached.** The badge, the depth of every
  table row, the depth-N view and `getPaginationInfo` all read that one depth, so an asset is
  counted once. `getPaginationInfo` with depth N counts depths 1..N in both directions.
- **One walk per lineage** — root, direction, depth, structural filter, deleted flag, time window —
  serves every page, node filter and count read from it. Walks are cached per server, weighed by the
  nodes they hold, up to **300,000 nodes** (~100 MB) for **2 minutes**: long enough to page and
  filter one analysis, short enough that another server's lineage write is soon seen. A lineage
  write on the server clears the cache. A walk restricted to the nodes one caller may view is not
  cached, since that set differs per caller.
- **A downstream hop reads only each document's name**, because its search already matched an edge
  from the frontier. Edges are read only when a time window or a pipeline-connected root has to
  check each one.
- **A node-level filter matches by name** over the walked assets; whole documents, edges and tags
  are loaded for the page only.
- **A page keeps each listed node's edges toward the root from anywhere in the walk**: downstream
  its incoming edges, upstream its edges to its walked children. An asset a filter lists is in the
  export even when the asset at the other end of its edge is filtered out; the export loads that
  end once per entity type. The CSV columns do not change.

## Consequences
A first open still walks the lineage (about 0.5 s for 6.9k assets); pages and filter changes
within two minutes do not. Two entities of different types that share an FQN (a chart and a
dashboard of one name) still collapse to one node, because the response keys nodes by FQN; that
needs a change to the response shape. Revisit the cache size if walks of lineages far larger than
10k assets become common.
