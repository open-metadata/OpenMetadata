# The Relations graph loads 100 terms per page and searches model mode on the server

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** karanh37
- **Guard:** reviewer
- **Related:** #32962, PR #40898

## Context
On glossaries with 4,000–5,000 terms and about 25k relations, the Relations graph fetched each
term's neighbours five levels deep. That pulled in nearly the whole catalogue, the tab froze
drawing thousands of nodes, and the requests kept running after the page was left. Drawing 4,269
terms in one go crashed the tab; 300 per page stayed usable, 100 kept the graph readable.

## Decision
- The model graph draws `ONTOLOGY_TERMS_PAGE_SIZE` = 100 terms per page; the user adds pages from
  the "Showing N of M Terms" bar. Neighbours are fetched one level deep, at most one page per load;
  a glossary's graph fetches only related terms from other glossaries, as its own arrive on later
  pages.
- Model-mode graph search runs on `/glossaryTerms/search` (term name, display name, description)
  after a 500 ms debounce (`ONTOLOGY_SEARCH_DEBOUNCE_MS`). Glossary names and relation-type labels
  are no longer matched client-side; Data mode keeps its text match over the asset graph.
- Graph requests go through React Query (`rest/queries/ontologyGraphQuery.ts`) without retries.
  Term pages, by-ids and search results are fresh and kept for 60 s, the glossary list and metrics
  for 5 min. Refresh and graph edits invalidate them; Terms-tab edits do not, so a term may be up to
  60 s stale in the graph.
- `handleScrollNearEdge` stays, with a 2 s cooldown after each page, as a deprecated alias of
  `handleLoadMore` until Collate's Studio canvas moves to the Load more bar.

## Consequences
The graph never renders more than the pages the user asked for, and leaving it stops new requests.
A term outside the loaded pages is reached by search or by loading more, not by panning. Raising
the page size or the stale times needs a measurement on a glossary of this size first.
