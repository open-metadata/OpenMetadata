# Documents linked to an asset reach its AI context as their approved memories, for callers who may open them

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial); v2 2026-12-15 (memories chosen among approved ones in the
  query, so unapproved candidates do not crowd them out)
- **Deciders:** Karan Hotchandani
- **Guard:** `AIContextBuilderTest` (`linkedDocuments_*`),
  `AIContextKnowledgeAuthorizationIT.assetContext_carriesApprovedPillsOfLinkedDocumentsTheCallerMayOpen`,
  `AIContextKnowledgeAuthorizationIT.assetContext_findsAnApprovedPillAmongManyUnapprovedOnesOfALinkedDocument`
- **Related:** ADR:2026-12-07-documents-link-data-assets-through-related-entities,
  ADR:2026-11-06-a-documents-extracted-memories-are-approved-from-the-document,
  ADR:2026-11-03-context-center-listings-show-and-count-only-what-the-caller-may-read

## Context

A Context Center document can be linked to the data assets it is about
(`asset --RELATED_TO--> contextFile`). The link showed on the asset's page but not in the asset's AI
context (`GET /v1/<entity>/name/{fqn}/context`, the MCP asset context), so an agent answering about
the asset never saw what the linked document says. Articles linked to an asset already reach it.

## Decision

- **What reaches the agent.** For each linked document, the memories extracted from it
  (`contextFile --MENTIONED_IN--> contextMemory`) that are `Approved`, as knowledge pills in the
  context's `articles` list, after the pills attached to the asset itself. Never the document's
  extracted text: an approved memory is what a person signed off on; the raw text is not.
- **Who gets them.** Only a caller who may open the document, by the rule the Documents listing
  applies (`ContextFileRepository.retainVisible`: the caller's `ViewBasic` row check, then the
  file's sharing, so a Private document reaches only its owners and admins and a Shared one only the
  people it names). Each pill then passes the memory's own visibility, as attached pills do. A
  build with no caller (persona materialization) reads no linked documents: which ones may be read
  depends on who asks, and persona documents are shared by every member and drop pills anyway.
- **Live only.** A soft-deleted (archived) document or memory is not read.
- **Caps — no new limit.** At most `MAX_PILLS_SCANNED` (100) linked documents are read, and at most
  `MAX_PILLS_SCANNED` of their memories, picked in the query among the approved, live ones (newest
  first): extraction leaves most candidates unapproved, and capping before that filter would let
  them, or documents with no approved memory yet, push approved ones out. Their pills share the asset's pill cap (`MAX_ARTICLES`, 20, the asset's own pills
  first) and the bundle's knowledge budget (`DEFAULT_KNOWLEDGE_BUDGET_CHARS`), so the prompt does not
  grow past what an asset with many attached pills already produces.

## Consequences

- An agent asking about an asset sees what its linked documents say once their memories are
  approved; unapproved, rejected or archived memories never reach it.
- The context path adds, only when the caller is known, one relationship read for the links, one
  batched read of the linked documents (without their text), and one query for the ids of their
  approved memories (`ContextMemoryDAO.listExtractedFromFiles`) plus one batched memory read.
- The asset context is built per request for the caller and is not cached, so one caller's
  document pills cannot reach another. A cache of it keyed by asset alone would have to key by
  caller, or drop document pills, before it could hold them.
- A linked document's pills render as the asset's own pills do; the agent cannot tell which
  document a pill came from beyond the pill's own name. Naming the source would need the pill item
  to carry it.
