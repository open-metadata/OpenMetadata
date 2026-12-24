# The lineage layered layout places each architecture layer in its own ELK partition

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial); v2 2026-12-21 (columns drawn on the edge canvas;
  faster ELK options for the grouped layout, with measurements; relayout when an asset changes layer)
- **Deciders:** muyanli
- **Guard:** `architectureLayerLayout.utils.test.ts` (a node's column is its layer's position; a node
  with no layer takes the column of its nearest layered upstream node, else its nearest layered
  downstream node, else the first, the lower column on a tie; columns are drawn only for layers
  with nodes); `ElkLayoutUtils.integration.test.ts` (layers run left to right in layer order with
  the toggle on; the layout is unchanged with the toggle or the overlay off);
  `useCanvasEdgeRenderer.test.ts` (the columns are drawn before the edges);
  `architectureLayerCanvas.utils.test.ts` (the PNG export draws the same columns under the edges);
  `LineageSettings.browser.test.tsx` (the legend, the toggle and the columns on the canvas)
- **Related:** #35872, #40236, #41165,
  ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag

## Context
The Architecture Layer overlay shows each asset's layer on the asset lineage canvas, but the layout
ignores layers: ELK places nodes by lineage depth alone, so in a large graph the bronze, silver and
gold nodes are mixed and the flow from one layer to the next is hard to follow. The canvas already
lays out with ELK's `layered` algorithm (`ELKUtil.ts`), with `elk.partitioning.activate` set to
`false`, and `ELKLayout.layoutGraph` already accepts extra layout options.

## Decision
- The layered layout is opt-in: a "Group by layer" toggle in a legend panel that the canvas shows
  only while the Architecture Layer overlay is on and layers are configured. The legend lists the
  layers in order with their colors. The toggle is canvas state in the lineage store for this
  session, not a setting. With the toggle or the overlay off, the layout options are exactly
  today's.
- With the toggle on, the layout sets `elk.partitioning.activate` to `true`, and each node's
  `elk.partitioning.partition` is the position of its layer in `architectureLayers` (0 for the first
  layer). The layer is the one the overlay's matcher gives, so the canvas and the layout never
  disagree about a node's layer.
- A node with no layer still needs a column. It takes the column of its nearest upstream node that
  has a layer, by number of hops; if it has none, the nearest such downstream node; if it has
  neither, the first column. On a tie the lower column wins. This keeps unlayered nodes next to the
  data they come from. Only their position changes: they keep no layer stripe and no layer tag.
  Column-level edges are not followed: their table edge joins the same nodes.
- Each column that holds a node of its own layer is drawn behind the nodes and edges: a light tint
  of the layer color, a dashed border and the layer name. Columns span the full height of the
  graph. A column holding only unlayered nodes, or no nodes, gets no band. The edge canvas draws
  the columns before the edges, with the same function the PNG export uses, so there is no extra
  overlay to keep in step with the viewport, and the export matches the screen.
- Edges are not changed. An edge that goes backward runs right to left between columns, and it keeps
  the layer-order warning style of the overlay.
- Partitions make ELK's default layering and crossing minimization much slower on large graphs.
  The grouped layout therefore uses longest-path layering and thoroughness 2. Measured with real
  ELK on generated lineage graphs (mostly layer-to-layer edges): 250 nodes 0.8 s plain, 3.9 s
  grouped with the default options, 1.3 s with these; 500 nodes 2.0 s, 13.9 s and 4.0 s. The plain
  layout keeps its options.
- The graph is laid out again when the toggle changes, when the overlay is turned off while grouped,
  when the configured layers change while grouped, and when an asset moves to another layer
  while grouped, for example after its tags are edited in the drawer. The drawer's save also
  updates the stored lineage, so a later redraw keeps it.

## Consequences
Large graphs read as a flow from layer to layer, and backward lineage stands out by direction as
well as by style. The cost is a less compact layout: partitions can add width, and ELK's partition
constraint can add edge crossings. That is why the layout is opt-in and off by default. An
unlayered node is placed by its neighbors, so it can sit in a column it does not belong to; its
missing stripe and tag show that it has no layer. If users want the layout by default, a saved
default would be a new optional field in `lineageSettings` and a new record. The Lineage Map
(`lineage/scene`) is not changed; rolling it up by layer is a later phase with server-side support.
