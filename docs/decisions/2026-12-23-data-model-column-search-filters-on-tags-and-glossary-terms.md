# Data model column search filters on tags and glossary terms before it pages

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `DashboardDataModelResourceIT#searchColumns_tagFilterReturnsMatchesAcrossPages`, `ChildFieldFilterTest`, `ChildFieldTagFilter.browser.test.tsx`
- **Related:** #40769, #40781, #19604, ADR:2026-11-16-topic-schema-field-search-returns-flat-rows, ADR:2026-12-16-table-columns-filter-and-sort-on-the-data-type-enum

## Context

The data model Schema tab pages its columns from the server, but its Tags and Glossary Terms header
filters ran on the loaded page only, so a tagged column on another page was never listed. The UI's
`SearchDataModelColumnsParams` and the server have to agree on how those filters are sent and what
they match.

## Decision

- `GET /v1/dashboard/datamodels/{id}/columns/search` and
  `GET /v1/dashboard/datamodels/name/{fqn}/columns/search` take `tags` and `glossaryTerms`, each a
  comma-separated list of FQNs.
- Within a list any value matches. The two lists are AND-ed with each other and with `q`.
- Nested columns are flattened and each column matches on its own tags: its direct tag labels plus
  the tags its glossary terms derive, as the column list responses show them. A parent does not
  match on its children's tags.
- The filters run before sorting and paging, so `paging.total` counts every match.
- `sortBy` stays `name`, `displayName` or `ordinalPosition`. Data model columns have no `dataType`
  sort; that sort is the table's alone.

## Consequences

The data model tab, the topic tab and the table tab filter tags the same way through the shared
`ChildFieldFilter`, so a fix to tag matching lands in all three. Adding a `dataType` sort or filter
to data models, or matching a parent on its children's tags, needs a new record.
