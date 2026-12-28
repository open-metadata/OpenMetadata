# Page glossary terms and their incident relationships independently

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial) · v2 2026-12-18 (the global ontology graph pages the same way)
- **Deciders:** OpenMetadata contributors
- **Guard:** `GlossaryTermRelationEdgeIT.relationPagingCountsOnlyReadableEdges`, useRelationPages.test.ts, GlossaryRelationsGraph.browser.test.tsx, useOntologyExplorer.test.ts, OntologyExplorer.test.tsx
- **Related:** #32962

## Context

Loading the Relations Graph timed out on a glossary of about 4,200 terms. Even one
term can connect to thousands of others, so a term page alone cannot bound the work.

## Decision

Use `GET /v1/glossaryTerms/relationsGraph` with a glossary ID and a term cursor.
While the response contains `nextEdgeOffset`, send that value as `edgeOffset`
with the same term cursor and limits. Then advance to `paging.after` and clear
the offset. Merge nodes and edges by ID because either endpoint can bring an
edge into a page. The term endpoint opts into immediate hierarchy and relationship
paging with `includeHierarchy=true`.

Count only relationships whose two endpoints the caller can view. Both
`edgeOffset` and `nextEdgeOffset` index that readable sequence. Unreadable
relationships never affect `truncated`, `truncationReason` or the continuation
offset. Apply the caller's access predicates to both endpoints before SQL
pagination. When the predicates are inexact, check candidate rows in batches
of 100 and count only authorized rows toward the offset and lookahead.

Start the UI with 50 terms, a 100-node budget and a 200-edge budget. This leaves
room for neighbors while keeping the first layout small. For expansion, allow
50 incident edges plus the root as a 51-node neighborhood. Route batches of
100 or more edges in a worker where available to keep larger layouts responsive.
Stop before adding a page that exceeds 500 nodes or 1,000 edges on the canvas.
These caps match the API's default graph budgets and bound repeated expansion.

## Consequences

A dense term may need multiple requests. A page that cannot fit can leave some
of the canvas budget unused. Search the glossary on the server so users can
focus on a term outside that budget. Offset paging can shift under concurrent
edits, so refresh the graph to pick up changes. No persisted data changes.

## Amendment

v2: The global ontology graph had the same failure. After each 300-term page it
fetched related terms five levels deep, which on a dense catalogue loaded most
of it. It now loads 50 terms per explicit Load more, drawing glossaries one after
another. It draws a relationship only once both terms are loaded and never
fetches related terms that are not on a page. A glossary filter loads that
glossary's terms the same way, without related terms. The global graph has no
canvas cap: it grows only when the user asks for another page. Search queries
every glossary on the server, and a picked match shows that term's
neighbourhood from the term endpoint in place of the pages, which Reset view
restores. A term cannot be focused while a page is loading, so no page lands in
the focused view.

Early pages hold one glossary, so a cross-glossary view stays sparse until more
pages load; search reaches terms outside them.
