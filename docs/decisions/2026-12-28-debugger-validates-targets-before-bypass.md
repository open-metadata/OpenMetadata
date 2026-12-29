# The debugger validates targets before applying the admin bypass

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Access Control maintainers
- **Guard:** PermissionDebuggerIT
- **Related:** #41911, #41910

## Context

The picker sends schema operations such as ViewBasic. Existing clients send enum names such as VIEW_BASIC.

## Decision

GET /v1/permissions/debug/evaluate accepts both spellings. Reject unknown operations and resources with 400. Resolve a supplied ID or FQN before authorization and return 404 for a missing asset, including for admins. With no asset, retain type-level evaluation.

## Consequences

Admin, explicit deny, reviewer, allow and default deny reasons are translation keys in AccessControl.constants.ts keyed by the exact server text. Change both sides together until stable reason codes replace that lookup.
