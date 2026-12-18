# Bulk entity permissions are fetched by name in one POST

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `PermissionsResourceIT#permissionsByName_*` (each entry equals the per-name answer), `useBulkEntityPermissions.test.tsx`, `IncidentList.test.tsx`
- **Related:** #30586, #31024

## Context
List views gate per-row actions on each row's own permissions, and `useBulkEntityPermissions` fetched
them with one `GET /v1/permissions/{resource}/name/{fqn}` per row: 15 requests for a 15-row page of
the Incident Manager. #31024 inlined permissions into `EntityResource` list endpoints
(`?includePermissions=true`), which does not reach lists whose rows are not the listed entity: an
incident row needs the permissions of the test case it references. A type-level permission cannot
stand in for the row's: an unconditional allow ranks above a conditional deny, so a row can be denied
while the type-level answer is allow.

## Decision
`POST /v1/permissions/{resource}/names` takes `ResourcePermissionsByNameRequest` (`names`, at most 100)
and answers `ResourcePermissionsByName`: one entry per distinct name, each carrying either the
`permission` `GET /v1/permissions/{resource}/name/{name}` gives the caller, or an `error` where that
endpoint would fail (a task that does not exist, for example). It does no existence check of its
own: the per-name endpoint answers for a name no entity carries, and a batch that reported missing
names instead would let any caller test 100 names a request for existence. It always evaluates for
the caller; there is no `user` parameter. 100 is the
largest page size the UI lists with; a longer list is split into several calls by the client.

`useBulkEntityPermissions` sends one request for the rows whose single-entity cache entry
(`permissionQueryKeys.entity`) is missing or stale, and seeds each answer into that entry, so list
and detail views share one cache.

## Consequences
A list page costs one permission request instead of one per row, and rows already cached cost none.
Each name is still evaluated on its own server-side, so results match the per-name endpoint exactly;
the batch saves round trips, not policy evaluation. Raising the cap means raising `maxItems` in the
schema and `PERMISSIONS_BY_NAME_BATCH_SIZE` in the UI together.
