# AI context search admits callers whose view is conditioned on the item

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial); v2 2026-12-10 (`company_context`, `get_test_definitions`
  and `semantic_search`; the per-item check is the control)
- **Deciders:** AI context team
- **Guard:** `AIContextFindOwnershipIT`, `McpOwnershipRuleToolsIT`, `AIContextFinderAccessTest`
  (`authorizeKnowledgeAccess_*`), `PolicyEvaluatorTest` (conditional allow), `CompanyContextToolTest`,
  `RankedHitsTest`
- **Related:** open-metadata/openmetadata-collate#9308, ADR:2026-11-16-entity-type-reads-skip-conditional-deny-rules,
  ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies

## Context

`find_context`, `GET /v1/ai/context/find` and `POST /v1/ai/context/attachedKnowledge` first
authorized ViewAll on glossary terms, metrics and pages with no item in the request. A rule that
reads the item cannot be decided there: `isOwner()` has no owners and is false, so a caller whose
only view is "owner can view" got 403 instead of the items they own, and a deny written as
`!isOwner()` refused everyone it applies to. The MCP tools `company_context` (a search of Context
Center pills) and `get_test_definitions` (a listing) had the same check on their type, and
`semantic_search` showed a metric's parent and variant count without checking them.

## Decision

- The entry check (`EntityTypeAccess`) asks about the type with `ResourceContext.forEntityType`, so
  a conditional deny is left to the items, as ADR:2026-11-16-entity-type-reads-skip-conditional-deny-rules
  does for type reads. When that check finds no allow, the request is still admitted if one of the
  caller's own policies allows the operation on the type under a condition
  (`PolicyEvaluator.hasConditionalAllow`). An unconditional deny, or no allow at all, still refuses.
- The entry check is not the control. It turns away only a caller with no allow at all or with an
  unconditional deny; the seeded `OrganizationPolicy` owner rule (all operations on all resources
  when `isOwner()`) is a conditional allow every user holds while that policy is kept, so for them it
  refuses only on an unconditional deny. What a caller receives is decided by the check on each
  entity returned, which asks what reading that entity asks:
  - `find_context`, `/find` and `/attachedKnowledge`: ViewBasic on each knowledge item and each
    candidate asset (`AIContextFinderAccess.knowledgeViewer`, `filterCandidates`), although the entry
    check asks ViewAll. A caller allowed ViewBasic on every item and ViewAll only on what they own
    gets every item they may ViewBasic. An item the caller may not view is not returned, routes to no
    asset and does not count towards the requested size. A metric's parent and variant count answer
    to the same check (ADR:2026-10-31-metric-and-metric-group-responses-hide-relations-the-viewer-cannot-see).
  - `company_context` by question: ViewAll on each pill, as reading it by name asks. The check runs
    when a rule could decide a pill differently from its type (`RowDecisionGate.mayDiffer`). A pill
    left out is not counted, and the cursor moves past it (`RankedHits.consumedThrough`).
  - `get_test_definitions`: ViewBasic on each row. It reads as the REST listing reads
    (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies): the query
    applies the caller's list scope, and a scope that allows some row authorizes the listing in place
    of the entry check. When the scope does not decide every row, each row is checked, the page is
    refilled from the rows that follow within 5 reads and 1,000 rows, the total is left out, and the
    cursors are sealed with the server's Fernet key, since a cursor names the row it points at.
  - `semantic_search` keeps its entry and per-hit checks; a metric's parent and variant count now
    answer to the per-item check as in `find_context`.

## Consequences

- An owner-rule caller gets what they own. The vector search is not scoped to the caller, so their
  items compete with ones they cannot view for the search's top hits and may not appear for a broad
  question; a `company_context` page can come back short for the same reason.
- A caller whose condition reads only the caller is admitted and gets an empty answer rather than a
  403: the entry check cannot tell such a condition from one that reads the item. This holds for a
  conditional allow that is false (e.g. `inAnyTeam('X')` for someone outside X) and for a conditional
  deny that is true (e.g. `Deny ViewAll if inAnyTeam('Contractors')` for a contractor). A client that
  read 403 as "no access" now reads an empty result.
- A caller who received every `company_context` hit before now has each pill checked when a rule
  could decide pills differently, as reading the pill by name already did.
- Without a Fernet key, `get_test_definitions` cursors stay plain, as the REST listing's do. Past 5
  reads or 1,000 rows a page comes back short or empty with `hasMore`, and a client has to follow
  the cursor.
- The entry check guards nothing on its own; removing or weakening a per-item check leaks.
