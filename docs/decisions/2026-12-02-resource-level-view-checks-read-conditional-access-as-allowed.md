# Resource-level View checks read conditional access as allowed; every other check stays strict

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial); v2 2026-12-02 (list 403 → permission placeholder; clarify which conditions the list endpoint honours)
- **Deciders:** Rohit0301
- **Guard:** `src/utils/permissionPolicy.test.ts` (allow-list pinned to `ViewBasic`/`ViewAll`), `PermissionProvider.test.tsx`, `src/pages/ServicesPage/ServicesPage.browser.test.tsx` (incl. the list-403 → placeholder case)
- **Related:** #31783, #33834, #33356, #34091, #36952; supersedes ADR:2026-11-09-table-queries-tab-follows-query-resource-view-access

## Context
At resource level (`GET /permissions`, `GET /permissions/{resource}`) there is no entity, so rules
with conditions such as `hasDomain()` or `isOwner()` cannot be evaluated. The backend answers
`conditionalAllow`, or `conditionalDeny` when a matching conditional rule has a deny effect (e.g.
`DomainOnlyAccessPolicy`). Both mean "depends on the entity". The UI read both as denied, so a
domain-scoped user saw "No permission" on Settings → Services and similar list pages and the list
API was never called, although the backend (#36952) already returns only the rows the caller can read.

## Decision
- `PERMISSION_POLICY.resourceLevelConditionalOperations` (`ViewBasic`, `ViewAll`) lists the
  operations for which a resource-level `conditionalAllow` **or** `conditionalDeny` counts as allowed.
  `PermissionProvider` applies it to the logged-in user's permission map and to `getResourcePermission`.
- Every other operation (Create, Edit*, Delete, Trigger, …) and every entity-level check stays strict.
  `deny` and `notAllow` are denied everywhere.
- The table Queries tab uses the same allow-list; its separate `tableQueriesTabConditionalAllow`
  switch is removed. A `conditionalDeny` on `query` View now keeps the tab, like `conditionalAllow`.

## Consequences
- Domain-scoped users reach list pages and navigation; the backend list API is the authority on what
  they actually see.
- A conditional answer only yields a populated, filtered list when the list endpoint can honour the
  condition **at list time** — i.e. a domain condition (`hasDomain()`/`matchAnyDomain()`) the backend
  turns into a query filter. For a condition it cannot evaluate without an entity (`isOwner()`,
  `matchTeam()`, `noOwner()`, …) the list call returns **403**, not an empty list.
- The pre-fetch permission answer (`conditionalAllow`/`conditionalDeny`) does not carry the condition,
  so the UI cannot tell "will filter" from "will 403" before calling. List pages therefore treat a
  403 from their own list call as "no view access" and render the permission placeholder
  (`isForbiddenError` in `PermissionsUtils`, applied in `Services`, `RolesListPage`, `PoliciesListPage`).
  Net: the page opens and then shows either the filtered list or the placeholder — never a broken or
  misleading empty/"create" page.
- Adding a write-class operation to the set would enable buttons whose action the backend may then
  reject, and some bulk endpoints use this same entity-less check as enforcement — do not widen it.
