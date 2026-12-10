# AI context search admits callers whose view is conditioned on the item

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** AI context team
- **Guard:** `AIContextFindOwnershipIT`, `AIContextFinderAccessTest` (`authorizeKnowledgeAccess_*`), `PolicyEvaluatorTest` (conditional allow)
- **Related:** open-metadata/openmetadata-collate#9308, ADR:2026-11-16-entity-type-reads-skip-conditional-deny-rules

## Context

`find_context`, `GET /v1/ai/context/find` and `POST /v1/ai/context/attachedKnowledge` first
authorized ViewAll on glossary terms, metrics and pages with no item in the request. A rule that
reads the item cannot be decided there: `isOwner()` has no owners and is false, so a caller whose
only view is "owner can view" got 403 instead of the items they own, and a deny written as
`!isOwner()` refused everyone it applies to.

## Decision

- The entry check asks about each knowledge type with `ResourceContext.forEntityType`, so a
  conditional deny is left to the items, as ADR:2026-11-16-entity-type-reads-skip-conditional-deny-rules
  does for type reads.
- When that check finds no allow, the request is still admitted if one of the caller's own policies
  allows ViewAll on the type under a condition (`PolicyEvaluator.hasConditionalAllow`). An
  unconditional deny, or no allow at all, still refuses.
- Every knowledge item and every candidate asset is then authorized on its own entity
  (`AIContextFinderAccess.knowledgeViewer`, `filterCandidates`). An item the caller may not view is
  not returned, routes to no asset and does not count towards the requested size. A metric's parent
  and variant count answer to the same check
  (ADR:2026-10-31-metric-and-metric-group-responses-hide-relations-the-viewer-cannot-see).

## Consequences

- An owner-rule caller gets what they own. The vector search is not scoped to the caller, so their
  items compete with ones they cannot view for the search's top hits and may not appear for a broad
  question.
- A caller whose conditional allow reads only the caller (e.g. `inAnyTeam('X')`) and is false is
  admitted and gets an empty answer rather than a 403: the entry check cannot tell such a condition
  from one that reads the item.
- The entry check guards nothing on its own; removing or weakening a per-item check leaks.
