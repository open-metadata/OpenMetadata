# Async core pickers report loading, name their empty state, and skip client filtering

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `combobox.test.tsx`, `autocomplete.test.tsx`, `select.test.tsx`, `render-field-element.test.tsx`, `tree-select.test.tsx`
- **Related:** #40953, #40955

## Context
Async search pickers rendered "No data found" while a remote search was still loading — on open,
through the search debounce and during the fetch — because `Autocomplete`, `Select.ComboBox` and
`getField` had no loading state, and `Autocomplete`'s client `contains` filter emptied the
previous page of results before the remote search answered. Each caller patched this differently
(a swapped `emptyState`, `aria-busy`, fake "no data" items), so the fix belongs in the primitives.

## Decision
1. **Loading is opt-in and replaces the list.** `Autocomplete` and `Select.ComboBox` take
   `isLoading`; while it is true the list shows only the shared loading row, hiding earlier
   results so the user sees the search start and cannot pick a result of the previous query.
   `isLoading` means a new search is pending, never paging in more results. Sync
   (client-filtered) pickers do not pass it, and `Select` has none.
2. **Empty-state precedence:** a caller's `emptyState`, else `No {entityLabel} found` when
   `entityLabel` (a plural noun) is set, else `No data found`.
3. **A ComboBox that passes `isLoading` (true or false) or `entityLabel` is async**, so
   `allowsEmptyCollection` defaults on and the empty list stays open to show loading and the
   empty state. An explicit `allowsEmptyCollection` wins.
4. **A `getField` autocomplete-type field that supplies `onSearchChange` searches remotely** and
   does not client-filter its items: `filterOption` defaults to accept-all. A caller-supplied
   `filterOption` wins.
5. **`TreeSelect` with `searchable` and `fetchData` is loading from the keystroke**, not only once
   its debounce fires.

## Consequences
Callers set `isLoading` before their debounce and drop hand-made loading markup; infinite-scroll
callers keep a separate flag for the next page, or the list would blank while it loads. A
`getField` field that both searches remotely and wants local filtering must pass its own
`filterOption`.
