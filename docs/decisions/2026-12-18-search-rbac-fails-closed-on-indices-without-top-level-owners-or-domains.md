# Search RBAC fails closed on indices that map no top-level owners or domains

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Detail
- **Guard:** `org.openmetadata.service.search.security.IndexFieldPresenceMappingGuardTest` (registry drifts from the shipped mappings → fails), `org.openmetadata.service.search.security.SearchPolicyPushdownUnmappedFieldTest` (a negated owner/domain leaf on an unmapped target renders `match_none`, not `match_all`)
- **Related:** {{detail_github_issue_ref}}, ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy (the snapshot-copy field-presence machinery this mirrors for the live read path)

## Context

`SearchPolicyPushdown` renders the compiled RBAC row predicate into the Elasticsearch/OpenSearch
query that is the **sole** access-control filter of every policy-filtered search, listing,
aggregation, count and export read. `NoOwner` and `NoDomain` are `bool.must_not(exists/nested
owners.id | domains.id ...)`. On the live time-series indices that map no top-level `owners` or
`domains` (`mcp_execution_search_index`, `test_case_result_search_index`,
`test_case_resolution_status_search_index` — confirmed against the shipped mappings), the inner
`exists`/`nested` (the nested query sets `ignore_unmapped: true`) matches nothing, so the negation
matches **every** document: a `DomainOnlyAccessRole` caller reading `index=mcpExecution` (the
predicate compiles to `or(NoDomain, InDomains(...))`) saw every MCP execution row in the instance,
across domains the authorizer denied. The compiled predicate is index-agnostic and cached per
subject, and the requested index does not participate in compilation, so the leak was invisible to
the cached-evaluator path. The `user_search_index` is the same shape but is already guarded by the
`entityType=user` branch in `ownerPresence`; the time-series indices have no `entityType` field and
no top-level `owners`/`domains`, so the existing guard did not reach them.

## Decision

The live read path resolves, at `ReadPolicyFactory.forRead` time (the index is known there),
whether the read's target index expression reaches any index that maps no top-level `owners` /
`domains`, threads that `IndexFieldPresence` through `ReadPolicy.fieldPresence` →
`SearchPolicyRenderer.renderFilter` → `SearchPolicyPushdown`, and the pushdown:

- renders `NoOwner`/`NoDomain` and the positive owner/domain leaves they share a disjunction with
  (`OwnedBy`, `AnyTeamOwner`, `OwnerUnderTeams`/`hasAnyOwner`, `InDomains`, `ExactDomains`) as
  `match_none` (and marks the plan inexact) when the field is unmapped on the target, so
  `or(NoDomain, InDomains)` collapses to `match_none` rather than matching every document;
- fixes `renderNot`'s polarity: an inner `match_none` that is **inexact** (the leaf could not be
  evaluated) negates to `match_none` (fail-closed), while an **exact** `match_none` (`Const.FALSE`)
  still negates to `match_all`.

A small static registry in `IndexFieldPresence` lists the entity types whose live index lacks the
field, kept in sync with the shipped mappings by `IndexFieldPresenceMappingGuardTest`. The DI
snapshot copy target keeps the previous `MAPPED` rendering per partition: a snapshot live
data-quality partition can carry `InResources` scoping to a *mapped* entity type, and a
partition-level field-presence would over-collapse an owner/domain leaf inside that scope. The
documented exploit is the directly-named live index (`index=mcpExecution/​testCaseResult/​
testCaseResolutionStatus`) with an `All`-resource predicate (no `InResources` scope), which is
fully fixed; a directly-named time-series index read under an `InResources`-scoped,
owner/domain-referencing predicate now fails closed (excludes that index's docs) rather than
leaking — safe, if occasionally over-restrictive.

The alternative considered was rendering the leaves as `_index`-scoped disjunctions (match the
real negation on indices that map the field, exclude the rest), which is correct for mixed
multi-index reads too. It was rejected for this change because it would restructure the rendering
shape of every owner/domain leaf and the user self-ownership branch, changing the JSON of many
existing tests for a case the documented exploit does not exercise; the snapshot path already
partitions and scopes its own reads.

## Consequences

A directly-named live read of an index that maps no top-level `owners`/`domains` under an
owner/domain RBAC predicate now returns no rows (fail-closed) instead of every row (fail-open). A
new time-series index that maps no top-level `owners`/`domains` MUST be added to the registry in
`IndexFieldPresence` (and the mapping-guard test extended), or its owner/domain leaves will
fail-open as before; the guard test makes that drift fail CI. The cached predicate evaluator path
(`evaluateConditions`/`evaluatePlan`, used by the vector-index filter and legacy helpers) and the
DI snapshot path keep the `MAPPED` rendering, so no mapped-target behavior changes. To revisit
this, the `_index`-scoped rendering remains the sound generalisation for mixed reads.
