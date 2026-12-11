# Column search filters on the description with a three-way hasDescription

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Platform team
- **Guard:** `TableResourceIT#searchColumns_missingDescriptionFilterReturnsMatchesAcrossPages`, `TableResourceIT#searchColumns_missingDescriptionKeepsNestedMatchesAndCombinesWithTags`
- **Related:** #40314, PR #40330

## Context

On tables with 100+ columns users need to find the columns that still have no description. The
table Schema tab pages its columns from the server, so the filter cannot run on the loaded page;
the column search endpoints (`GET /v1/tables/{id}/columns/search`, `GET
/v1/tables/name/{fqn}/columns/search`) needed a parameter for it, and the UI depends on its meaning.

## Decision

- The parameter is `hasDescription`, optional and three-way: `false` keeps columns whose
  description is missing, `true` keeps described columns, and leaving it out does not filter on the
  description. It is not a one-way `missingDescription` flag, whose `false` would mean "no filter"
  rather than "described only".
- A description is missing when it is null, empty or only whitespace. This matches the
  `hasDescription` check in `ColumnMetadataGrouper.calculateGroupStatus` and Data Insights.
- It is AND-ed with `q`, `tags` and `glossaryTerms`. Like the tag filter, a nested column that
  matches is returned under its ancestors even when they do not match, and `paging.total` counts the
  matching top-level columns across the whole table, not the page.
- The endpoint keeps one parameter per concept. A generic filter expression (AIP-160 `filter`,
  OData `$filter`) for list endpoints is an API-wide decision, not one to introduce through this
  endpoint.

## Consequences

- Clients ask for either direction with one parameter, and the UI's "No description" option sends
  `hasDescription=false`.
- Changing what counts as missing (for example treating empty markup such as `<p></p>` as missing)
  changes this contract and the Column Bulk Operations status together; amend this record.
- Topic fields and data model columns have the same kind of column search and do not take the
  parameter yet; adding it there follows this record.
