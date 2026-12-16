# A lineage node's children page and draw in lower-cased name, then fqnHash, order

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial) · v2 2026-12-16 (UI passes ELK the order as node positions; same-name ties drawn by FQN)
- **Deciders:** Rohit0301
- **Guard:** `EsUtilsTest` / `OsUtilsTest` (sort fields), `AbstractLineageGraphBuilderTest` (upstream order and tie-break), `FilteredLineagePageTest` (filtered order), `EntityLineageNodeUtils.test.ts` (`createNodes` order), `ElkLayoutUtils.integration.test.ts` (drawn order), `LineageResourceIT#testDirectionalLineagePagesChildrenByName`
- **Related:** #40431

## Context
The lineage graph shows a node's children 50 at a time and adds a "Load more" node for the rest.
The downstream page was an unsorted search, the upstream page a slice of the stored edge list, and
ELK reordered each column freely, so "Load more" landed mid-column and a next page was mixed into
the children already shown. Four places decide the order, and they only work if they agree: the
downstream search, the in-memory upstream slice, the filtered page, and the UI layout.

## Decision
- Children are ordered by lower-cased entity name, then by `fqnHash`, compared by code point.
- Downstream: the lineage `getSearchRequest` (`EsUtils`, `OsUtils`) sorts by `name.keyword`, then
  `fqnHash.keyword`. Not `fullyQualifiedName`: the `testCase` index behind the `all` alias maps it as
  `text`, which the engines refuse to sort on.
- Upstream: `AbstractLineageGraphBuilder.sortUpstreamByName` sorts the stored edges the same way
  before slicing a page (name from the FQN's last segment; `buildHash(fqn)` when an edge has no
  stored hash).
- Filtered page: `FilteredLineagePage` keeps each parent's children in that order (through
  `AbstractLineageGraphBuilder.childSortKey`, shared with the upstream sort) and pages from it.
- UI: `getELKLayoutedElements` passes ELK the nodes in that order with every "Load more" last, and
  ELK runs with `considerModelOrder.strategy: PREFER_NODES`, which keeps the input order wherever it
  adds no crossings. Not `NODES_AND_EDGES` (follows edge order too) nor `forceNodeModelOrder` (puts
  every "Load more" at the bottom of a shared column).

## Consequences
A next page continues below the children already shown and each parent's "Load more" ends its
group. Changing the key in one place requires changing all four. On graphs where a child has
several parents, crossing minimisation still wins, so the order there is best effort.

Known gaps, accepted as rare: `name.keyword` has `ignore_above: 256`, so the search sorts a longer
name last while the client sides sort it by name; Java and JS compare UTF-16 code units while the
engine compares UTF-8 bytes, which differ for supplementary characters and U+E000–U+FFFF; and
lower-casing `İ` differs between Lucene and `toLowerCase`.

## Amendment
v2 2026-12-16 (#40756) replaces how the UI keeps that order; server paging is unchanged.
- `PREFER_NODES` is dropped: its model-order pass grows about cubically with a layer's nodes and
  froze the tab on a 2,551-node graph (over 100 s). ELK runs with `semiInteractive` crossing
  minimisation instead, which keeps each layer in the order of the `elk.position` given per node
  (the 2,551-node graph lays out in about 1–2 s).
- `getELKLayoutedElements` ranks the nodes walking out from the root, one layer at a time per
  direction: a layer is ordered by the mean rank of its parents, so siblings stay together, and
  ties keep the `createNodes` order (every "Load more" last, the rest by lower-cased name compared
  by code point, then FQN). With several parents per node this is one barycenter pass, so crossings
  there are best effort. ELK's in-layer constraints (`positionChoiceConstraint`, `inLayerSuccOf`)
  were tried and had no effect.
- The UI breaks same-name ties by FQN rather than `fqnHash`, so two same-named children split
  across a page boundary can be drawn in the opposite order to how they were paged. Accepted as rare.
