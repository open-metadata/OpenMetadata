# The Settings Services list leaves row access to the list API and shows the empty state on a 403

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Rohit0301
- **Guard:** `ServicesPage.test.tsx` ("renders the services list without a resource-level view grant"), `Services.test.tsx` ("shows the empty state when the list API refuses the caller")
- **Related:** #31783; ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies; ADR:2026-11-09-table-queries-tab-follows-query-resource-view-access

## Context
Settings → Services gated the whole page on the resource-level `/permissions` answer. For a
`hasDomain()` or `isOwner()` rule that answer is `conditionalAllow`, which the app-wide
`PERMISSION_POLICY.resourceLevelConditionalAllow = 'strict'` reads as denied, so a domain-scoped
user saw "Access Denied" and the list API was never called, although the backend lists exactly
the rows that user may read. Flipping the app-wide switch would change every resource-level gate
(create buttons, route guards, AutoPilot) at once.

## Decision
- The Services settings page does not check `/permissions` before rendering. It always calls the
  list API (or the search API when filtered), and the backend decides which rows the caller sees.
- A 403 from the list API renders the page's normal empty state, not `PermissionPlaceholder`, and
  no toast (GET 403 toasts are already suppressed). A caller without view access sees no data
  rather than a permission screen.
- `resourceLevelConditionalAllow` stays `'strict'`; this page simply no longer consults it. The
  Settings menu cards and the Add Service button keep their existing permission checks.

## Consequences
- A caller with no view grant costs one list request answered with 403.
- A caller who may `Create` but not view services sees the first-run empty state with the Add
  button, since a refused read and an empty catalog render the same.
- Other resource list pages that gate on `/permissions` keep doing so until changed the same way.
