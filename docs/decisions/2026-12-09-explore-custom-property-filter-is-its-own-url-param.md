# Explore keeps the Custom Properties quick filter in its own URL param, ANDed into every query

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Rohit0301
- **Guard:** `ExploreCustomPropertyQuickFilter.browser.test.tsx` (AND/OR results, reload of every
  condition from the URL, tree counts carry the filter, Clear all removes it);
  `ExplorePureUtils.test.ts#getCustomPropertyQueryFilter` (the one-`must` wrap) and
  `#getExploreResetFiltersSearchParams` (Reset all clears it);
  `QueryBuilderPureUtils.test.ts` (a root `must`, or a root `should` over rule groups, reads back
  every condition)
- **Related:** #40188, ADR:2026-11-19-explore-urls-carry-the-elasticsearch-filter-not-the-tree

## Context
Customers filter Explore by custom property values (for example a `data_steward` email) often
enough to want a quick filter instead of the Advanced Search modal. The quick filter is a flat
query builder whose rows are custom-property rules; it needs a URL home so links and reloads keep
it, without disturbing the Advanced Search `queryFilter` that already has its own shape and
reader.

## Decision
- The filter lives in `customPropertyFilter` as `{ "query": <Elasticsearch query> }` exactly as the
  flat builder writes it: a root `bool` of one `must` (all conditions) over the rules, or of one
  `must` holding a `should` over the rules (any condition). It is not the Advanced Search group
  shape and is never merged into `queryFilter`.
- Explore ANDs it, wrapped as a single required `must` clause (`getCustomPropertyQueryFilter`), into
  every query it runs: results, tab counts, sharded-family lookup, export, the quick filters'
  option counts and the browse-tree counts. Wrapping keeps an "any" filter required beside the
  other filters instead of becoming optional `should` clauses.
- It is independent of Advanced Search: both can be set and both apply. Clear all in its popover
  and Reset all remove it; it persists across tab switches like the other quick filters.

## Consequences
A new place Explore queries from must combine this param too, or its counts disagree with the
results. The flat builder's ES output must keep reading back through `getJsonTreeFromQueryFilter`;
a new operator or property type needs its reader before it can reopen in the popover. Revisit if
the quick filter and Advanced Search are unified into one builder.
