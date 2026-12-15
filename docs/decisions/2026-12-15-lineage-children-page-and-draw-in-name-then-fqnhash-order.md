# A lineage node's children page and draw in lower-cased name, then fqnHash, order

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Rohit0301
- **Guard:** `EsUtilsTest` / `OsUtilsTest` (sort fields), `AbstractLineageGraphBuilderTest` (upstream order and tie-break), `ElkLayoutUtils.integration.test.ts` (drawn order), `LineageResourceIT#testDirectionalLineagePagesChildrenByName`
- **Related:** #40431

## Context
The lineage graph shows a node's children 50 at a time and adds a "Load more" node for the rest.
The downstream page was an unsorted search, the upstream page a slice of the stored edge list, and
ELK reordered each column freely, so "Load more" landed mid-column and a next page was mixed into
the children already shown. Three places decide the order, and they only work if they agree: the
downstream search, the in-memory upstream slice, and the UI layout.

## Decision
- Children are ordered by lower-cased entity name, then by `fqnHash`, compared by code point.
- Downstream: the lineage `getSearchRequest` (`EsUtils`, `OsUtils`) sorts by `name.keyword`, then
  `fqnHash.keyword`. Not `fullyQualifiedName`: the `testCase` index behind the `all` alias maps it as
  `text`, which the engines refuse to sort on.
- Upstream: `AbstractLineageGraphBuilder.sortUpstreamByName` sorts the stored edges the same way
  before slicing a page (name from the FQN's last segment; `buildHash(fqn)` when an edge has no
  stored hash).
- UI: `getELKLayoutedElements` passes ELK the nodes in that order with every "Load more" last, and
  ELK runs with `considerModelOrder.strategy: PREFER_NODES`, which keeps the input order wherever it
  adds no crossings. Not `NODES_AND_EDGES` (follows edge order too) nor `forceNodeModelOrder` (puts
  every "Load more" at the bottom of a shared column).

## Consequences
A next page continues below the children already shown and each parent's "Load more" ends its
group. Changing the key in one place requires changing all three. On graphs where a child has
several parents, crossing minimisation still wins, so the order there is best effort.
