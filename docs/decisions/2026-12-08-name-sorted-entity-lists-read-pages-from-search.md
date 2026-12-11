# Name-sorted entity lists read their pages from search, ordered by the label shown

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** UI and backend maintainers
- **Guard:** `EntitySortUtils.test.tsx` ("indexes a Name-sorted entity list reads": every listed
  index maps `displayName.keyword` with `lowercase_normalizer` in every language),
  `ServiceMainTabContent.test.tsx` ("Name column sort"), `useNameSort.test.tsx`,
  `ChildFieldPageReaderTest` and `ChildFieldPaginationIT` (`sortBy=displayName`),
  `BuildSearchIndexDocTest.testEntityInterface_getsCommonFields` (`displayName` falls back to `name`)
- **Related:** #38690, ADR:2026-11-09-curated-assets-sort-a-to-z-by-display-name,
  ADR:2026-11-24-column-deep-link-page-mirrors-server-column-sort

## Context
Entity lists show an asset's display name, but the Name column sorted on `name`, and a sort
function only reorders the page the table holds. For connectors whose `name` is a source ID (a
Power BI report GUID), a sorted list read as random and page 2 ignored the sort. The REST list
endpoints page by a fixed `ORDER BY name, id` cursor; `displayName` is not a database column.

## Decision
- The Name column of a paginated entity list (a service's assets, a database's schemas, a
  schema's tables and stored procedures, a dashboard service's data models, an API collection's
  endpoints, a drive service's files and spreadsheets) is a server sort. While it is active the
  list reads each page from `/search/query` with `sort_field=displayName.keyword`; with no sort the
  REST cursor list stays the source. `/search/query` breaks ties on `name.keyword`, then `id.keyword`.
- The order lives in the URL (`useNameSort`): `nameSort` by default, and its own key for each list
  that shares a page (`dataModelSort`, `fileSort`, `spreadsheetSort`). A parent that fetches the
  REST page skips that fetch while the key holds `asc` or `desc`.
- A sorted page with no search term keeps the REST list's membership: root-scoped lists add
  `must_not exists parent` (containers, directories) or `must_not exists directory` (files,
  spreadsheets). A keyword search still spans the whole service, as it did before.
- Every index such a list queries maps `displayName.keyword` with `lowercase_normalizer`, and search
  documents fill `displayName` from `name` when it is blank. A new list on this path must use an
  index that does the same.
- Child-field endpoints (table, topic and data-model columns and the other child collections)
  accept `sortBy=displayName`: the display name, falling back to name when blank, case-insensitive,
  then name. Lists that hold every row sort in the browser with `columnSorter`, the same order.

## Consequences
No migration and no change to the REST list contract. In exchange a sorted page carries the
search index's limits: a just-renamed asset can sit in its old position until the index refreshes,
`from`/`size` paging stops at 10,000 rows, and display names over 256 characters are not in the
keyword field. A REST `sortBy=displayName` on the list endpoints (a generated sort-key column and
index per entity table, plus a sort-aware cursor) would remove those limits; revisit if they bite.
