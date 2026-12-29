# Listings opt in to Explore's `customPropertyFilter` URL parameter

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** @Vansh0310
- **Guard:** `useUrlState.test.tsx`, `DomainFilterUtils.test.ts`, `ListingCustomPropertyFilter.test.tsx`, `DomainTreeView.test.tsx`, `ListingCustomProperties.browser.test.tsx` (also pins the `domainList` and `dataProductList` preference keys)
- **Related:** open-metadata/openmetadata-collate#10036, #41554, ADR:2026-12-09-explore-custom-property-filter-is-its-own-url-param, ADR:2026-10-09-metric-list-column-prefs-live-in-user-preferences

## Context

The Domains and Data Products lists gained Explore's Custom Properties filter and a Customize menu
with a column per custom property. The filter is kept in the URL, so its name and format end up in
saved links, and AI mode keeps these pages mounted in the background, where they see the URL of
the page on screen.

## Decision

- Listings use the parameter name and value format of Explore: `customPropertyFilter`, holding the
  serialized search filter.
- A listing reads or clears the parameter only when it passes `enableCustomPropertyFilter` to
  `useListingData`. The Domains and Data Products lists do; the sub-domain list does not.
- The filter is added to the search query as **one** required clause, so an "any" (OR) filter cannot
  loosen the search or the quick filters.
- A listing ignores the parameter while its route is hidden (`useIsRouteVisible`).
- A value the search cannot apply reads as no filter and stays in the URL until the filters are
  cleared or replaced. Listings do not rewrite the URL on load: a list mounted in the background
  shares it with the page on screen.
- Column choices are stored in `preferences.selectedEntityTableColumns` under `domainList` and
  `dataProductList`. Only which columns show is stored; an order set by dragging lasts until the
  user leaves the page, as on every other table with the Customize menu.
- The Customize menu lists **Status** even when no entity on the page has one, and the column then
  stays hidden. The menu and the saved choice would otherwise change from one page of results to
  the next.

## Consequences

- Explore's filter component and query code are reused as they are. A change to Explore's format
  also changes saved links to these lists.
- Another list built on `useListingData` can opt in; one that does not is unaffected by the
  parameter in its URL.
- Renaming a preference key resets every user's columns on that list.
