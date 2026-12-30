# AI-mode global search hands natural-language queries to Explore on Enter and searches nothing while typing

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Chirag Madlani
- **Guard:** `GlobalSearchModal.test.tsx` › "natural-language search"; `GlobalSearch.utils.test.ts` › `getKeyAction` NLQ rows; `GlobalSearchNlq.browser.test.tsx`; `useAppConfigurations.test.ts` › natural-language search; `NavbarNlqToggle.browser.test.tsx`, `MarketplaceSearchBar.test.tsx` and `MarketplaceSearchInput.test.tsx` › the toggle saves the choice
- **Related:** ADR:2026-11-24-global-search-sources-and-query-action-extension-points

## Context
The AI-mode search modal (⌘K) runs keyword searches on every debounced keystroke and shows a tab
bar of per-type counts. Natural-language queries (NLQ) are answered by the server's NLQ search,
which calls an LLM and a vector index: too slow and too costly per keystroke, and its result is a
translated filter, not per-type counts. Classic mode's navbar already treats NLQ as Enter-only.

## Decision
When the server reports NLQ enabled and the user has it on (the persisted `isNLPActive` preference
Explore also reads), the modal, outside a scoped source search:

- sends no search, count or task request while the user types;
- hides the type tabs and counts and the facet and task filter bars, and turning NLQ on or off
  drops the tab, filters and sort they held so none ride along unseen into Explore;
- lists Classic's pre-filled AI query suggestions instead of recent searches, and offers no
  keyboard rows of its own;
- on a plain Enter with a non-empty query, closes and opens Explore with `search=<query>`,
  where Explore runs the NLQ search. Enter on an empty query does nothing.
- reads the NLQ status the app loaded at start (`useAppConfigurations`, alongside the other
  app-wide settings, with the saved choice applied), so the toggle and suggestions are there on
  the first open and opening the modal sends no status request;
- keeps the query action a plugin contributes, unchanged: its row shows once the user types and
  ⌘/Ctrl+Enter runs it (ADR:2026-11-24-global-search-sources-and-query-action-extension-points).

## Consequences
The NLQ status is fetched once per app load, by both shells, and the per-component loads in the
classic navbar and the Marketplace search bars are gone. Because the saved choice is applied at
start, classic mode honours it from the first page, not only after Explore has mounted.
NLQ costs one request per submitted question, not per keystroke, and the modal shows no preview of
NLQ results. Previewing them in the modal would need a cheap NLQ path (or an explicit "search"
action that is not typing) and a result shape the modal can list; revisit then.
