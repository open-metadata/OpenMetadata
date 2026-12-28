# AI-mode global search shows each section as it lands and learns the data-asset types once per session

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** chirag-madlani
- **Guard:** `GlobalSearchModal.browser.test.tsx` (sections land independently, an open type tab keeps its rows, the data-asset types are asked once, per-type searches hit their own index), `useGlobalSearchResults.test.ts`
- **Related:** #40575, #40577, ADR:2026-11-24-global-search-sources-and-query-action-extension-points

## Context
The ⌘K search waited for both `entityTypeCounts` calls (`dataAsset` and `all`) before it sent any
`search/query`, so data assets, which do not depend on the counts, waited for the slowest count
(1.2s on a deployed environment). The `dataAsset` count was repeated for every query only to learn
which entity types roll up into the Data assets tab, an answer the query does not change. Each
per-type search ran on the `all` alias with an `entityType` filter, computed Explore's facet
aggregations and returned fields such as the ~7KB `embedding` vector, none of which the modal uses.

## Decision
- Every search for a query starts at once. Only the other entity-type searches wait, for the `all`
  count and the data-asset type set, because they need to know which types matched.
- Results are published as sections land, once the section on the open tab is in (Data assets on
  All). Until then the previous list stays. Section order is fixed whatever order requests finish:
  sources, Data assets, other types in count order, Tasks.
- The set of entity types in the `dataAsset` alias is loaded once per signed-in user per page
  session with a match-all (`q=*`) count and is not reloaded per query. A failed load is retried by
  the next search; a different user reloads it.
- A non-asset type is searched on its own index (`index=<entityType>`), as `entityTypeCounts`
  builds its per-type counts, never on `all` with a type filter.
- Modal searches send `include_aggregations=false` and exclude `UNUSED_SOURCE_FIELDS`
  (`GlobalSearch.constants.ts`). `columns` stays: the summary panel counts them.

## Consequences
Data assets, tasks and sources show without waiting on the counts, and each per-type search reads
one index. The cost is a stale type set: a data-asset type with no documents visible to the user
when the set loads (the first metric created later that session, say) is listed as its own tab,
and its rows also appear under Data assets, until the page reloads. Revisit if that matters:
`SearchEntityTypeCounts.normalizeCounts` returning zero-count buckets would make the set complete
at load. A field added to `UNUSED_SOURCE_FIELDS` must not be read by a row, link, breadcrumb or
the summary panel, in OSS or Collate.
