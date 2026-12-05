# Query builder value options load 50 at a time, and a later page asks the aggregate API for every bucket up to its end

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Vansh0310
- **Guard:** `AdvancedSearchClassBase.test.ts` (one page of `PAGE_SIZE_LARGE`; a later page skips the debounce and keeps only the buckets past the offset), `OMSelectWidget.browser.test.tsx` and `OMMultiSelectWidget.browser.test.tsx` (scrolling pages in the rest, a typed search pages through itself, a late page for an old search is dropped, the list keeps its place past 100 options), core `combobox.test.tsx` (offset carried across the threshold, reset by a cleared search); the server's bucket order: `SearchUtilsTest#mergeBestMatchAggregationsOnlyAppendsAsTheLimitGrows` (the merge at one limit opens the merge at a larger one)
- **Related:** #26789

## Context
The value dropdowns of every query builder (Explore advanced search, the Documentation agent,
Automator and Applications config, data contract semantic rules, data asset rules, persona context
rules, the curated assets widget) stopped at the first page. The aggregate-backed autocomplete never
sent a `size`, so `/api/v1/search/aggregate` returned its default 10 buckets, and the widgets
ignored `hasMore`. A table past the tenth could be reached only by typing its name.
The aggregate endpoint takes a `size` but no offset.

## Decision
- `AdvancedSearchClassBase.autocomplete` asks for `PAGE_SIZE_LARGE` (50) buckets. For the page at
  `offset` it asks for `offset + PAGE_SIZE_LARGE` buckets and keeps those past `offset`; `hasMore`
  is true while the response fills the requested size. A later page skips the typing debounce.
- This relies on the buckets for a larger `size` starting with the buckets for a smaller one. It
  holds today: with no search the terms buckets come in key order (`_key` ascending in
  `ElasticSearchAggregationManager` and `OpenSearchAggregationManager`), and a search returns
  `SearchUtils.buildMergedBuckets` — exact, then prefix, then contains matches, each in key order,
  deduplicated and cut to the size.
- JSONLogic `searchAutocomplete` keeps its `PAGE_SIZE_BASE` page and maps the offset to a page number.
- Core `Select.ComboBox` carries the scroll offset across its virtualization threshold (100 options),
  as core `Autocomplete` already does across its own (200). Past the threshold a newly mounted
  listbox becomes the scroller, so without this a page that takes the list past 100 options sent the
  user back to the top. Typing or reopening resets the carried offset, so a client-filtered list
  whose cleared search takes it past 100 still opens at the top. A keyboard-focused option still
  wins: React Aria scrolls it into view.
- `OMSelectWidget` loads the next page from a `ListBoxLoadMoreItem` after its options;
  `OMMultiSelectWidget` loads it from `onPopoverScroll`. One page request is in flight at a time,
  and a page is appended only to the list it continues, so a search typed meanwhile wins.

## Consequences
Query builder value lists reach the whole catalogue by scrolling, with no server change. One
gap remains: the multi-select hides picked values and loads more only on a popover scroll, so
once most of a short page (15 for JSONLogic fields) is picked, the list no longer overflows and
the next page is reached by typing.
Each later request re-fetches the buckets already shown, so its response grows with how far the
user has scrolled.
Callers that do not pass `size` (Explore quick filters, the test case list) keep the server default.
Revisit if the aggregate API gains an offset or `after` key (then page by it instead), or if a
change to the bucket order or to `buildMergedBuckets` makes a larger size reorder the buckets
already returned — that would repeat or skip options between pages.
