# Impact Analysis counts each asset once, from one cached walk of its lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial) · v2 2026-12-23 (a node is the entity the walk reached under its FQN) · v3 2026-12-24 (deleted assets)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LineageDepthWalkTest`, `LineageImpactAnalysisCountsIT`, `LineageBrokenReferenceIT`
- **Related:** ADR:2026-12-09-lineage-csv-export-columns-are-append-only, ADR:2026-10-27-a-missing-search-lineage-root-returns-404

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

## Amendment: a node is the entity the walk reached under its FQN (v2, 2026-12-23)

A chart and a dashboard of one name share an FQN. The walk reached the chart, but the page read
"the document of that FQN" and could get the dashboard. When the dashboard was fed by assets the walk
never reached, its row had no edge toward the root, so the export wrote no row for it: on a
production Looker lineage, 36 of 3,130 listed assets, all such dashboards.

- **The walk records, for each node, the id of the entity it reached under the node's FQN**: the
  hit itself on a downstream hop, the parent its edge names on an upstream hop. A cached walk
  holds that id beside the depth, so the cache's 300,000 nodes take about 130 MB.
- **The page reads each node's document by that id, and a node-level filter judges that entity**,
  so another entity of the same name neither replaces a listed node nor decides whether it matches.
- Nodes are still named by FQN. Two entities of one name that the walk both reaches count once,
  as the one reached first; telling them apart needs a change to the response shape.

## Amendment: deleted assets (v3, 2026-12-24)

A cached walk outlived deletes: a soft-deleted asset stayed listed and counted, and a hard-deleted
one failed the page, until the walk expired. A hard delete also leaves the deleted asset's edges on
its children's documents, so an upstream walk met parents with no document and failed every lineage
they fed.

- **The walk lives in `LineageDepthWalk`**, given the index searches and the database check it
  needs. It loads outside its cache's lock: concurrent reads of one uncached walk wait on one shared
  future, run on the first reader's thread
  (ADR:2026-10-14-cache-misses-that-do-io-load-outside-the-cache-lock). A walk that fails is not
  cached, and a search that times out fails the walk instead of caching a short one.
- **An upstream hop reads each parent its frontier's edges name** with the request's deleted flag
  and structural filter, so a soft-deleted or filtered-out parent is neither counted nor listed. A
  pipeline-connected hop that matches a document through the edges a frontier pipeline runs reaches
  only the parents of those edges.
- **A delete, soft delete or restore clears the server's walks and every cached page**, when the
  asset carries lineage or holds assets that do. Its search writes refresh first. Any root's page
  may list the asset, so the Redis page cache rotates a version stamp held in every cached field
  (ADR:2026-12-17-search-lineage-graph-cache-uses-redis v2) rather than dropping one root. Another
  server's walks see the delete within the expiry.
- **A parent or page node the index has under neither its id nor its name is left out when its
  entity is gone from the database** (a stale edge of a hard-deleted asset). When its entity still
  exists, the index is out of step with it: the counts leave it out with a warning, so the summary
  panel on every asset it feeds keeps answering, and a page cut from that walk fails rather than
  come back short (ADR:2026-10-27-a-missing-search-lineage-root-returns-404 v2). The walk keeps
  each node's entity type for that check.
- **An upstream page reads only its nodes' walked children**, which hold its edges toward the root,
  so a widely used parent's other children are not read. Document reads go in batches of one search
  window.
