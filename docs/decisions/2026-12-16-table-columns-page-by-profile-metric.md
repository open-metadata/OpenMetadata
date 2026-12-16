# Table columns page by profile metric on masked values, unvalued columns last

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Backend and UI maintainers
- **Guard:** `ColumnSortOrderTest`, and `TableResourceIT.test_getTableColumnsSortByProfileMetric_*`
- **Related:** #40740, ADR:2026-11-24-column-deep-link-page-mirrors-server-column-sort

## Context
Column Profile pages the columns from the server (`/tables/{id}/columns` and
`/tables/name/{fqn}/columns/search`), but sorted only the rows on the current page by Null %,
Unique %, Distinct %, Value Count and Data Type. The highest Null % column could sit on page 4 while
page 1 claimed to be sorted. The server could sort only by `name` and `ordinalPosition`, and it
attaches and masks profiles only after the page is cut.

## Decision
Both column endpoints accept `sortBy` = `dataType`, `nullProportion`, `uniqueProportion`,
`distinctProportion` or `valuesCount` (`ColumnSortOrder`). Top-level columns are ordered before the
page is cut:

- A profile metric reads the latest profile **after the caller's PII masking**, on copies of the
  columns, so a column the caller sees masked sorts as one with no profile. Its position reveals
  nothing about the hidden metric, and neither the profiles nor the tags masking needs reach the
  response unless `fields` asks for them.
- Columns with no value sort **last in both directions**, and ties break by name ascending, so every
  column lands on one stable page.
- `name` and `ordinalPosition` keep their old rule (the whole comparator reversed for `desc`). The
  rule moved from `TableRepository.columnComparator`, which earlier records cite, to `ColumnSortOrder`.

The Column Profile table sends its sort header as `sortBy`/`sortOrder` and returns to page 1 when
the sort changes. Schema-tab deep links still use only `name` and `ordinalPosition`, so
`getColumnPageForFqn` is unaffected.

## Consequences
A metric sort loads the latest profile of every column, nested ones included, and hydrates their
tags when the caller cannot see PII. That is one batched query per kind per request, paid only when
a metric sort is asked for. Sorting on masked values means two callers can see different orders for
the same table. Moving profiles into the column store, or sorting in the search index, would make it
worth revisiting.
