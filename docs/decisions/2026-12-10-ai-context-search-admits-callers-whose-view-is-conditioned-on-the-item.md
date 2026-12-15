# AI context search admits callers whose view is conditioned on the item

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial); v2 2026-12-10 (`company_context`, `get_test_definitions`
  and `semantic_search`; the per-item check is the control); v3 2026-12-10 (`get_test_definitions`
  pages depend only on readable rows)
- **Deciders:** AI context team
- **Guard:** `AIContextFindOwnershipIT`, `McpOwnershipRuleToolsIT`, `AIContextFinderAccessTest`
  (`authorizeKnowledgeAccess_*`), `PolicyEvaluatorTest` (conditional allow), `CompanyContextToolTest`,
  `TestDefinitionsToolTest`, `ReadableTestDefinitionsTest`, `RankedHitsTest`, `ListCursorsTest`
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
  - `get_test_definitions`: ViewBasic at entry, before filter validation and list scope compilation.
    The query applies the caller's list scope
    (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies). When the scope
    does not decide every row, what a page says depends only on the rows the caller may read: each
    row is checked, rows are read until one past the page is readable or the list ends, `hasMore`
    and the next cursor come from those readable rows, there is no cursor back, and the total is
    left out. Cursors are also sealed, and a plain cursor is refused while cursors are sealed. Past
    10,000 rows scanned for one page the call is refused with a request to narrow the listing.
  - `semantic_search` authorizes hits individually. A metric's parent and variant count now
    follow the same per-item checks as in `find_context`.

## Consequences

- An owner-rule caller gets what they own. The vector search is not scoped to the caller, so their
  items compete with ones they cannot view for the search's top hits and may not appear for a broad
  question; a `company_context` page can come back short for the same reason.
- At entry, caller-only and item-dependent conditions are treated alike. A false caller-only allow
  admits the call and grants no items by itself. A caller who separately holds ViewBasic on an
  item can still receive it on `find_context`, `/find` and `/attachedKnowledge`. A true
  caller-only deny excludes every item it applies to.
- Reviewers need a policy that admits the request on surfaces with an entry check. Reviewer
  permissions apply when the check has an entity to evaluate.
- A caller who received every `company_context` hit before now has each pill checked when a rule
  could decide pills differently, as reading the pill by name already did.
- With no encryption key configured (`no_encryption_at_rest`), cursors stay plain and are accepted
  as they are. A `get_test_definitions` cursor names only a row the caller may read either way.
- An owner-rule caller of `get_test_definitions` may wait on many rows read for one page when the
  rows they may read are few among many; the 10,000-row cap bounds it.
- The entry check guards nothing on its own; removing or weakening a per-item check leaks.
