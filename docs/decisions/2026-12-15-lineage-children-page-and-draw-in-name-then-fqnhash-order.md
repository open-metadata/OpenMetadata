# A lineage node's children page and draw in lower-cased name, then fqnHash, order

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial) · v2 2026-12-16 (UI places "Load more" after the layout; same-name ties drawn by FQN)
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
v2 2026-12-16 (#40756) changes how the UI keeps that order; server paging is unchanged.
- `createNodes` sorts nodes by lower-cased name, compared by code point, then by FQN.
  `getELKLayoutedElements` passes ELK every node except "Load more" in that order and no longer
  sorts them itself; `PREFER_NODES` stays.
- Each "Load more" is placed after the layout, below the lowest of its parent's drawn children
  (the next real column beside the parent when none are drawn), and the nodes under it in that
  column move down so none overlap.
- The UI breaks same-name ties by FQN rather than `fqnHash`, so two same-named children split
  across a page boundary can be drawn in the opposite order to how they were paged. Accepted as rare.
