# Paged UI lists step 15/25/50 and paged card grids step 12/24/48

- **Status:** Accepted
- **Revisions:** v1 2026-10-13 (initial) · v2 2026-12-21 (application lists use a fixed page of 48)
- **Deciders:** Sweta Agarwalla
- **Guard:** `PaginationUtils.test.ts` (`view page sizes` describe block)
- **Related:** —

## Context
Page sizes had drifted page by page: 10, 9, 20 and 5 sat beside the app-wide 15/25/50, a card grid
offered 15/25/50 (rows that never fill), and one list offered 12/24/48. The core-components
`PaginationCardWithControls` defaulted to 10 with 10/25/50, so any page that did not pass its own
options showed a scale no other page used. The `pageSize` URL param and the `globalPageSize`
preference are shared across pages, so a size from one scale could land in a picker with no
matching entry.

## Decision
- A paged **list or table** defaults to 15 and offers 15/25/50 (`LIST_PAGE_SIZE_OPTIONS`,
  `PAGE_SIZE_BASE` in `src/constants/constants.ts`).
- A paged **card grid** defaults to 12 and offers 12/24/48 (`GRID_PAGE_SIZE_OPTIONS`,
  `GRID_PAGE_SIZE_BASE`), so rows of 2, 3 or 4 cards fill evenly.
- A page with a table/card toggle takes its scale from the view it is in
  (`getViewPageSizeOptions` in `utils/PaginationUtils.ts`)
  and returns to page 1 when the view changes.
- A grid page passes `GRID_PAGE_SIZE_OPTIONS` to `usePaging` so a list-scale size from the shared
  URL is reconciled to its own scale.
- The size the user picks is remembered per scale (`useSavedPageSize`): list sizes in
  `globalPageSize`, grid sizes in `globalGridPageSize`. A page that switches views comes back to
  the size last picked in each, and a grid size never lands in a list picker.
- Every paged view starts from that saved size; no page sets a fixed starting size of its own.
  This includes views with no size picker (Metrics, KPIs, Domains, Data Products, reindex
  failures, Context Center memories). A size carried in the URL (`pageSize` param or settings
  hash) still wins, so a shared link opens at its own size, but only for the view it was opened
  in: a table/card switch drops it from the URL, and the new view (and any later switch back)
  starts at the saved size for its scale. A size the current view does not offer is ignored, and
  so are the page and cursor counted at it: the view opens on page 1 at its saved size and drops
  the link's paging from the URL or hash. Only the visible route rewrites the URL, since app mode
  keeps hidden routes mounted on it. When the saved size changes while a view stays mounted, its
  page returns to 1 before the next request, unless the URL carries its own size: that page, such
  as one restored by browser Back, is kept. Fixed
  fetch batches that are not a paged view (e.g. loading all glossary terms, approval tasks) are
  out of scope.
- `usePaging` treats a caller that declares no options as on the list scale, so a grid size left
  in the shared URL param, or an off-scale size an older build stored in the preference, never
  reaches a 15/25/50 picker.
- Shared defaults (core `PaginationCardWithControls`, `TableV2` client paging, the atoms listing
  hooks) are 15.
- Out of scope: fetch limits that are not a paged view — typeahead/suggestion searches, tree-select
  batches, count-only queries, bulk fetches, and "show more" previews.

## Consequences
A new paged view picks one of the two scales instead of inventing a size. The two scales share no
value, so switching a page between list and grid changes its size to the one last picked on the
new scale (its first step until the user picks one). Playwright specs that wait on a list request's `limit`/`size` must use the scale of the page
they open. Adding a third scale, or a page size outside these, means amending this record.

## Amendment (v2, 2026-12-21)

The application lists use a fixed page of 48 with no page-size picker: installed apps and the
marketplace, both in the AI-mode settings modal (`ApplicationsList`, `MarketplaceList`) and on the
classic Settings pages (`ApplicationPage`, `MarketPlacePage`), page with
`APPLICATIONS_PAGE_SIZE_OPTIONS = [48]`. An install has a few dozen apps at most, so a 12-card page
left an empty band above the pinned pager on tall screens and split a short list over pages. With
one option there is nothing to pick: the saved `globalGridPageSize` is read but ignored, since it
is never 48-only, and these views never write it (their page changes pass no size). A grid size
carried in the URL is reconciled to 48 like any other off-scale size.
