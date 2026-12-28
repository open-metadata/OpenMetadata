# The AI-mode Explore filter bar shows six quick filters and lists the rest under More filters

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** shah-harshit, design team
- **Guard:** `ExploreQuickFilters.test.tsx` (`More filters` block: cap, menu count, pick adds and
  opens, a filter with a value stays on the bar); `ExploreV1.test.tsx` (AI mode: Custom Properties
  hidden until applied, shown from the URL, listed in the menu; classic mode: on the bar, no menu); `ExploreTree.browser.test.tsx` (Service
  and Service Type are menu items)
- **Related:** #40679, ADR:2026-12-09-explore-custom-property-filter-is-its-own-url-param

## Context
Design feedback on the AI-mode Explore page: the filter bar wrapped to a second row and pushed the
results down. The design prototype keeps one row of quick filters ending in `+ More filters N`, with
eight filters visible. Core `FilterSelect` triggers are wider than the prototype's (14px text,
wider padding). Measured at 1512px: eight filters wrap; seven leave 9px of slack; six (Data Assets
through Tier) plus the menu trigger stay on one row down to about 1380px.

## Decision
- In AI mode, Explore passes `maxVisibleFields = EXPLORE_MAX_VISIBLE_FILTERS` (6) to
  `ExploreQuickFilters`; the first six configured fields always show on the bar. Classic mode
  passes no cap and keeps its full-width wrapping bar, with Custom Properties always on it.
- Fields past the cap are listed under **More filters**, whose trigger counts the listed items.
  Picking one puts it on the bar and opens it. It stays on the bar while it is open or holds a
  value, and goes back to the menu when it closes empty.
- In AI mode, Custom Properties is a menu item too, shown only when the search config has
  custom-property fields. It sits on the bar while open or while `customPropertyFilter` is set.
- Callers that pass no cap (classic Explore, the asset drawer, lineage) keep the old wrapping bar.

## Consequences
Certification, Service, Service Type, Status and Custom Properties take one more click when
empty. Tests that open those filters go through `openQuickFilter` (browser tests) or
`openExploreQuickFilter` (Playwright). Below about 1380px the bar still wraps. Revisit with a
width-measured overflow if the cap stops fitting (new fields, wider triggers, or design wanting
all eight visible).
