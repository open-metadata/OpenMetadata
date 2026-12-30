# Large lineage draws the root's neighbourhood first and reuses recent layouts

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** chirag-madlani
- **Guard:** `ElkLayoutUtils.integration.test.ts` (preview layers, reused layout, cancelled layout), `ELKUtil.integration.test.ts` (layer gap), `LineageLayoutStress.browser.test.tsx` (first view, responsiveness, cancelled and batched redraws), `LineageLargeResponse.browser.test.tsx` (root in view after a preview)
- **Related:** #41407, #41408, ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order

## Context
The Lineage tab laid out the whole graph with ELK on every redraw. A warehouse-shaped graph of
2,041 nodes with 1-3 parents each took 26 s before anything showed, and every column-level or
temp-table toggle paid it again although the tree had not changed. ELK's time grows with the links
between nodes, not the node count: a 2,500-node fan-in lays out in under 2 s, 800 nodes with 1-3
parents each in 3-5 s. Dropping the name order (`semiInteractive` with ranked `elk.position`) saves
only 20-35%, so it is kept.

Measured in Vitest browser mode (Chromium, real worker, mocked response), base and change run back
to back on the same machine. "Back to back" turns column-level lineage on, then hides temp tables a
second later, and stops when the last layout is drawn.

| Graph | | First view | Whole graph | Column-level on | Column-level off | Back to back |
|---|---|---|---|---|---|---|
| 2,041 nodes, 4,029 links | before | 19.8 s | 19.8 s | 18.3 s | 17.2 s | 31.9 s |
| | after | 1.6 s | 7.4 s | 5.7 s | 0.6 s | 6.5 s |
| 3,478 nodes (1,477 direct), 5,474 links | before | 51.9 s | 51.9 s | 39.1 s | 36.1 s | 76.2 s |
| | after | 0.4 s | 10.5 s | 9.8 s | 1.1 s | 11.2 s |

## Decision
- `getELKLayoutedElements` counts the unique source/target links. Above
  `MAX_LINKS_IN_ONE_PASS` (800) it first lays out the deepest layers around the root whose links stay
  within that limit (always the first layer), draws them with every other node and edge hidden, then
  lays out the whole graph. Both passes use the same ranks, so the order does not change between them.
- The last 8 layouts are kept in an LRU keyed by everything ELK reads: node ids, heights, ranks,
  partitions and links. A redraw with the same key reuses the positions without calling ELK,
  answering in a later task as the worker does: `fetchLineageData` unmounts and remounts the canvas around its redraw, and a
  same-task answer drew into the unmounted canvas and looped React Flow's `setNodes`.
- Only the newest redraw is laid out. Redraws asked for in the same task (the effects of one commit)
  run once with the newest data, earlier recenter targets and first-draw flags kept. A redraw in a
  later task cancels the layout still running: `ELKLayout.layoutLatestGraph` rejects the older call
  with `LayoutCancelledError` and ends its worker, so the newer layout does not queue behind it.
  It runs on its own worker, so `layoutGraph` callers (Lineage map, knowledge graph) are never ended.
  A cancelled layout is not an error: it logs nothing and leaves the layer columns alone.
  `redrawLineage` also drops a layout that finishes after a newer redraw started.
- The preview is fitted to the view, and the whole layout is fitted again once it is drawn, as on
  a graph small enough for one pass. Users asked for the whole lineage in view, so we kept that over
  keeping the root in view.
- The page stays usable while the worker lays out, so the user can pan, zoom or drag before the
  layout lands. A press or scroll on the canvas after a redraw starts cancels that redraw's fit or
  recentre; without this the fit reset the view mid-gesture and three lineage E2E tests failed.
- ELK routes edges as `POLYLINE`. React Flow draws the edges and reads only node positions;
  orthogonal routing spent about half of a dense graph's time on bends and widened the gap between
  layers to over 10,000 px on an 800-node multi-parent graph (polyline: 2,400-3,600 px).
- Polyline widens a gap with its steepest edge instead: a 2,551-node fan-in put the root 8,800 px
  right of its parents, past the edge of a fitted view. Columns are therefore placed at ELK's
  column order with a fixed 280 px gap (680 px between node origins), on every graph shape.

## Consequences
A large graph shows its neighbourhood within about 2 s and the rest fills in when the worker
finishes; the first view's nodes move once when the whole layout replaces it. Changes that alter
heights (switching column-level lineage on) still lay out again. The 800-link limit was chosen from
these measurements; revisit it with new ones, not by feel.
