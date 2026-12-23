# TableV2's onChange reports the full filter map on every action

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `TableV2.parity.test.tsx` (clear all, filters on sort, filters on page change, controlled filter after clear all)
- **Related:** #40768, #40787, #19604

## Context

Tables that sort, filter or page on the server rebuild their request from the `filters` argument of
`onChange`. TableV2 used to send an empty filter map with a sort and with a page change, so a
parent that read it dropped its active filters on the next request. Clear filters is a single
action that must reset filters the user set in columns they never opened again, including columns
whose `filteredValue` the parent controls.

## Decision

- Every `onChange` call (`filter`, `sort`, `paginate`) passes the full current filter map: one key
  per filterable column (`key ?? dataIndex`), the selected values for an active column, `null`
  for an inactive one.
- Clear filters reports every filterable column as `null`, with `action: 'filter'`. A controlled
  column shows whatever `filteredValue` the parent passes back; TableV2 does not hide it.
- `extra.currentDataSource` is the rows after the column filters, for every action.

## Consequences

A parent can treat each `onChange` as the whole table state and never needs to merge a sort or
page event with filter state it kept itself. A parent that keeps a filter on purpose after Clear
filters must pass that `filteredValue` back, and the column then still shows it. Changing what an
action reports breaks every server-paged table that reads `filters`, so it needs a new record.
