# AI-mode global search hands natural-language queries to Explore on Enter and searches nothing while typing

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Chirag Madlani
- **Guard:** `GlobalSearchModal.test.tsx` › "natural-language search"; `GlobalSearch.utils.test.ts` › `getKeyAction` NLQ rows; `GlobalSearchNlq.browser.test.tsx`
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
- hides the type tabs and counts, the facet and task filter bars and the plugin query action, and turning NLQ on or off drops the tab, filters and sort they held so none ride along unseen into Explore;
- lists Classic's pre-filled AI query suggestions instead of recent searches, and offers no
  keyboard rows of its own;
- on Enter (also ⌘/Ctrl+Enter) with a non-empty query, closes and opens Explore with `search=<query>`, where Explore
  runs the NLQ search. Enter on an empty query does nothing.

## Consequences
NLQ costs one request per submitted question, not per keystroke, and the modal shows no preview of
NLQ results. Previewing them in the modal would need a cheap NLQ path (or an explicit "search"
action that is not typing) and a result shape the modal can list; revisit then.
While NLQ is on, the query action a plugin contributes (ADR:2026-11-24-global-search-sources-and-query-action-extension-points)
is not offered and ⌘Enter goes to Explore; turning NLQ off restores it.
