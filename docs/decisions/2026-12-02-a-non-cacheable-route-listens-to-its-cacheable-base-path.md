# A non-cacheable route listens to the cacheable base path the invalidation registry marks dirty

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** anuj-kumary
- **Guard:** `observability.module.test.tsx` (each Data Quality URL reloads when the base path is
  marked dirty); `LiveRefreshBoundary.test.tsx` (non-cacheable route cases)
- **Related:** #39514; open-metadata/openmetadata-collate#8743

## Context
`KeepAliveRoutes` keeps only routes without a dynamic segment. A route such as
`/observability/data-quality/:tab?` renders through the fallback `<Routes>`, so the route-activation
store has no active path while it is mounted. `useRouteActivation` read that undefined path, never
subscribed, and `LiveRefreshBoundary` on these routes did nothing. Collate's
`aiDataInvalidationRegistry` marks only cacheable paths dirty (`testCase`/`testSuite` →
`/observability/data-quality`), so no websocket change reached the Data Quality tab pages.

## Decision
- A route with a dynamic segment that needs live refresh passes the cacheable base path its
  surface's registry entry marks dirty as `LiveRefreshBoundary`'s `path` (for Data Quality:
  `OBSERVABILITY_DATA_QUALITY_BASE`).
- `useRouteActivation` counts a page as visible while no cacheable path is active, if it mounted
  with none. A fallback-rendered page unmounts as soon as it is left, so it is only mounted while
  it is on screen. A page in the keep-alive cache always mounts with a defined active path and is
  unaffected.

## Consequences
- The registry entry and the base path are one contract across repositories: renaming or narrowing
  the Collate registry entry for `testCase`/`testSuite` silently stops the tab pages refreshing.
  Change both together.
- A new tabbed AI-mode surface gets live refresh by pointing its boundary at the base path its
  registry entry marks; it needs no registry entry per dynamic route.
- Revisit if `KeepAliveRoutes` starts caching dynamic-segment routes: such a page would then have an
  active path of its own, and the registry would need to mark it.
