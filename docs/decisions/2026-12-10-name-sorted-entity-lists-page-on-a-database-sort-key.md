# Name-sorted entity lists page on a database sort key, ordered by the label shown

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** UI and backend maintainers
- **Guard:** `EntityListDisplayNameSortIT` (order, paging both ways, case ties, labels past 256
  characters, root listings, 400s), `EntityListSortParamsTest`, `useNameSort.test.tsx`,
  `ServiceMainTabContent.test.tsx` ("Name column sort")
- **Related:** #38690, ADR:2026-11-03-entity-list-cursors-are-row-values-on-postgres-only,
  ADR:2026-11-09-curated-assets-sort-a-to-z-by-display-name

## Context
Entity lists show an asset's display name, but the Name column sorted on `name`, and a sort
function only reorders the page the table holds. For connectors whose `name` is a source ID (a
Power BI report GUID), a sorted list read as random and page 2 ignored the sort. The REST list
endpoints page by a fixed `(name, id)` cursor, and `displayName` was not a database column.

Writing `name` into a blank `displayName` was rejected: the bot policies deny `EditDisplayName`,
so `EntityUpdater.updateDisplayName` would keep the copied name when ingestion later sends the real
display name; a rename would leave the copy stale; and a user-set display name could no longer be
told apart from a filled one. Reading sorted pages from search was rejected for its limits: index
lag after a rename, a 10,000-row paging window and a 256-character keyword field.

## Decision
- The sort key is the label shown, derived by the database and never stored in the entity JSON:
  `LOWER(LEFT(COALESCE(NULLIF(TRIM(displayName), ''), name), 256))`. MySQL holds it in the virtual column
  `displayNameSort` with an index on `(displayNameSort, id)`; PostgreSQL indexes the expression,
  and `EntityDAO` repeats it verbatim so the planner uses the index. The v220 Java data migration
  (`DisplayNameSortKeys`) adds them, per ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration.
- The list endpoints of database, databaseSchema, table, storedProcedure, topic, dashboard,
  dashboardDataModel, pipeline, mlmodel, container, searchIndex, apiCollection, apiEndpoint,
  directory, file and spreadsheet accept `sortBy=displayName` and `sortOrder=asc|desc`
  (`EntityListSortParams`). Any other `sortBy` or `sortOrder` is a 400; `/v1/tables` also rejects
  `sortBy` with `includeEmptyTestSuite=false`. A new list on this path must add the column or index
  to its table first.
- A DAO whose listing narrows the rows itself (the `root=true` listings of containers, directories,
  files and spreadsheets) overrides `EntityDAO.displayNameSortScope`, so the sorted page keeps the
  same rows as the name-ordered one.
- Paging stays keyset: the cursor carries the raw label and the id, and the database applies the
  same `LOWER(LEFT(...))` to the cursor, so Java never mirrors the database's case folding. Labels
  equal after folding, or sharing their first 256 characters, are ordered by id. Every other filter
  and the exact `paging.total` are unchanged.
- The UI keeps the order in the URL (`useNameSort`) and fetches a sorted page from the same REST
  list it uses unsorted, adding the two parameters. A keyword search still reads from search.

## Consequences
One migration adds the key to sixteen entity tables: on MySQL a virtual column, which adds without
a rebuild, plus an online index build; on PostgreSQL a `CONCURRENTLY` index build, which does not
block writes but takes longer on large tables. Nothing is backfilled and no JSON changes, so the
order follows every rename the moment it commits. A cursor carries its order's key (`name`, or `displayName` for the sorted order),
but a listing does not check that the key matches the order requested: a cursor kept across an
order change lands on an arbitrary page rather than failing. Clients reset to the first page when
the order changes.
