# Incident lists return each row's test case permissions when asked

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IncidentListPermissionsIT`; `useIncidentList.test.ts`, `useIncidentGroupIncidents.test.tsx`
- **Related:** #40962, #40965, #30586, #31024, #37743

## Context
The Incident Manager gates each row's status, severity and assignee actions on the caller's
permissions on that row's test case. It asked `GET /v1/permissions/testCase/name/{fqn}` once per
row, so a 15-row page cost 15 permission requests. `EntityResource` lists already return
per-row permissions inline when asked (`includePermissions=true`, `entityPermissions` keyed by row
id), but the incident listings are a time-series resource, and their rows are incidents while the
permissions that gate them belong to the test cases those incidents reference.

## Decision
- `GET /v1/dataQuality/testCases/testCaseIncidentStatus` and its `/search/list` take
  `includePermissions` (default `false`).
- When it is `true`, the response's `entityPermissions` maps the **test case id** of each listed
  incident to the caller's `ResourcePermission` on that test case. It has one entry per distinct
  test case, not per incident. It is evaluated for the caller only, in one batch, through
  `PagePermissionsResolver.resolveByIds`, and each entry equals what
  `GET /v1/permissions/testCase/{id}` answers the same caller.
- Without the flag, the responses are unchanged.
- Incident views read their row permissions from this map rather than requesting them per row,
  and publish each entry under `permissionQueryKeys.entity` so a page opened from the list reuses
  it. A response that lands after its page was left, or after sign-out cleared the cache,
  publishes nothing.

## Consequences
- A list page costs no permission request; rows and permissions arrive together, so permissions
  cannot be paired with another page's rows.
- The map's keys are test case ids, not the ids of the listed rows. A client must look a row up
  by `testCaseReference.id`.
- Another listing whose rows are gated by a referenced entity follows the same shape: pass the
  referenced ids to `PagePermissionsResolver.resolveByIds` and document the key.
- Revisit if incident rows come to carry permissions of their own that differ from their test
  case's.
