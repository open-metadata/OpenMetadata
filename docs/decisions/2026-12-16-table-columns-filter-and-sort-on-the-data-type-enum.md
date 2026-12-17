# Table columns filter and sort on the data type enum, before paging

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** UI maintainers
- **Guard:** `TableResourceIT#searchColumns_dataTypeFilterReturnsMatchesAcrossPages`, `TableResourceIT#columns_sortByDataTypeOrdersListAndSearchBeforePaging`, `ChildFieldFilterTest`, `ChildFieldPageReaderTest`
- **Related:** #19604, #40769, ADR:2026-11-24-column-deep-link-page-mirrors-server-column-sort, ADR:2026-12-10-column-search-filters-on-the-description-with-a-three-way-hasdescription

## Context
Users with wide tables asked to filter and sort the Schema tab by column type. The tab pages
columns from the server, so sorting or filtering the loaded page would hide matches on other pages
and leave the page count wrong. Two type values exist on a column: `dataType`, an enum, and
`dataTypeDisplay`, free text from the source (`varchar(255)`, `decimal(10,2)`).

## Decision
- `GET /v1/tables/{id|name/{fqn}}/columns/search` takes `dataTypes`, a comma-separated list of
  `dataType` enum values (`INT,BIGINT`). A column matches when its own `dataType` is one of them.
  A column with no `dataType` never matches. The filter is AND-ed with `q`, `tags`,
  `glossaryTerms` and `hasDescription`, and runs before paging, so `paging.total` counts every
  match.
- The column list and search endpoints accept `sortBy=dataType`. It compares the enum value
  case-insensitively. Untyped columns come last in `asc`. `desc` reverses the whole comparator,
  so they come first there. Ties keep stored order.
- Both work on `dataType`, never on `dataTypeDisplay`. The enum has a small, fixed set of values
  that the UI can offer as options. The display text has one value per length and precision.
- The comparator is `ChildFieldPageReader.childComparator`, and the list and the search share it.
  The filter is `ChildFieldFilter`, which the topic and data model searches use for tags too.

## Consequences
- The Type header's sort and filter in the UI show the same rows on every page as the server
  holds them.
- Filtering by a precision (`varchar(255)` but not `varchar(50)`) is not possible. That would need
  a separate parameter on `dataTypeDisplay`.
- Topic fields and data model columns do not take `dataTypes` or `sortBy=dataType` yet. Adding
  them follows this record.
