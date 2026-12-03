# A resource-level conditional answer permits View operations and denies everything else

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** anuj-kumary
- **Guard:** `utils/permissionPolicy.test.ts`, `utils/PermissionsUtils.test.ts`, `PermissionProvider.test.tsx`, `TableDetailsPageV1.test.tsx` ("Queries tab count")
- **Related:** #33833, #33834, #31783, #33356; supersedes ADR:2026-11-09-table-queries-tab-follows-query-resource-view-access

## Context
Lists, route guards and the sidebar ask the backend for permissions on a resource with no entity,
so it cannot evaluate `hasDomain()` / `isOwner()` and answers `conditionalAllow` or
`conditionalDeny` (the built-in DomainOnlyAccessPolicy, whose deny rule is `!hasDomain()`, yields
`conditionalDeny`). The UI read both as denied, so domain-scoped users were blocked from Glossary,
Data Quality and Services pages whose entity-level checks and listings would have granted them
access. Some bulk-write endpoints use the same entity-less check as real enforcement, so a blanket
"conditional means allowed" would hand out cross-domain writes.

## Decision
- At resource level, `conditionalAllow` and `conditionalDeny` count as permitted for the operations
  in `PERMISSION_POLICY.resourceLevelConditionalOperations` — `ViewBasic` and `ViewAll` only — and
  as denied for every other operation.
- Entity-level reads stay strict: there the backend has already evaluated the conditions.
- The table Queries tab uses the same rule; its separate `tableQueriesTabConditionalAllow` switch is
  removed, so a `conditionalDeny` on the `query` resource now keeps the tab as well.

## Consequences
- Domain-scoped users reach the list pages; what they see is filtered by the backend per entity.
- Create/Edit/Delete/Trigger buttons stay hidden for a conditional answer at resource level.
- Adding a non-View operation to the set needs its endpoints checked for entity-less enforcement first.
