# Glossary, Data Quality and Incident Manager leave row access to their list APIs and show the empty state on a 403

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial); v2 2026-12-18 (per-row authorization on the
  incident, result and history listings)
- **Deciders:** Rohit0301
- **Guard:** `AuthenticatedAppRouter.test.tsx` ("renders %s without a resource-level view grant"), `GlossaryRouter.test.tsx`, `GlossaryPage.test.tsx` ("GlossaryPage without a resource-level glossary view grant", "GlossaryPage refused entity"), `GlossaryHeaderActions.browser.test.tsx` ("a %s the reader may not see shows the empty state…"), `DataQualityPage.test.tsx` ("without a resource-level test suite view grant"), `TestSuites.test.tsx`, `TestCases.test.tsx`, `IncidentManager.test.tsx` (the "refuses the caller" cases)
- **Related:** #33834; #31783; #39936; ADR:2026-12-04-services-settings-list-leaves-row-access-to-the-list-api

## Context
The Glossary pages, the Data Quality page and the Incident Manager gated their routes, their list
fetches and their bodies on the resource-level `/permissions` answer. A `hasDomain()` view rule
answers `conditionalAllow` there, which `resourceLevelConditionalAllow = 'strict'` reads as
denied, so a domain-scoped user saw "Access Denied" and no list request was sent, although the
backend serves exactly that user's rows.

## Decision
- Only list reads drop the `/permissions` pre-check: the glossary list and glossary/term pages, the
  Data Quality Test Cases and Test Suites lists, and the Incident Manager list. Their routes render,
  the list requests always go out, and the API decides which rows come back. This is the Services
  rule (ADR:2026-12-04-services-settings-list-leaves-row-access-to-the-list-api) applied to these
  lists.
- A 403 from a list API renders the page's normal empty state, not `PermissionPlaceholder`, and no
  toast (GET 403 toasts are suppressed in `ToastUtils`).
- A glossary or term whose GET is refused stays on its URL and shows the page's empty state
  (`NoDataPlaceholder`), not the forbidden page. Refused data is never shown.
- The test case detail and version routes drop the type-wide route check too, so a row opened from
  a list is not refused before the page asks about it. The page reads the entity-level
  `/permissions/testCase/name/{fqn}` answer and shows `PermissionPlaceholder` when that test case is
  refused; its data is never fetched.
- The Data Quality Dashboard tab and summary cards keep their resource-level view check: they show
  aggregates, not a list the API filters per row.
- Scope: the pages routed by `GlossaryRouter` and `AuthenticatedAppRouter`. The Data Quality and
  Incident Manager pages under `components/observability/**` (the `/observability/*` routes) are not
  covered by this record and still gate on `/permissions`.
- `resourceLevelConditionalAllow` stays `'strict'`. Create, edit and delete affordances and the
  Settings menu cards keep their permission checks.

## Consequences
- **Glossary** lists go through the generic listing authorization, so the server filters the rows by
  the caller's policies.
- **Test suites, test cases and incidents** are listed from search behind a type-level
  `authorizeRequests(..., ANY)`. A `hasDomain()` rule passes it, but a caller whose only view grant
  is `isOwner()` or `matchAnyTag()` still gets 403 and sees the empty state, until the backend
  authorizes these list endpoints per row.
- Test suite and test case pages are then filtered on the server row by row
  (`retainReadableRows`), so a page can come back short. Incident rows are filtered only by the
  policy clause added to the search query, which happens only when "Enable Roles & Policies in
  Search" is on (off by default). With it off, a caller who passes the type-level check sees every
  incident, the exposure tracked in #39936.
- A caller with no view grant costs one list request answered with 403.
- A caller who may create but not view sees the first-run empty state with its create action.

## Amendment (v2, 2026-12-18)

The flat incident listing (`/testCaseIncidentStatus`), the result search listings
(`/testCaseResults/search/list` and `/search/latest`) and the incident history endpoint
(`/testCaseIncidentStatus/stateId/{stateId}`) now check each row the way its item
endpoint does, so a caller who passes the type-level check no longer sees another
domain's incidents or test case results — whether or not "Enable Roles & Policies in
Search" is on. See
ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies (v4)
and ADR:2026-10-28-incident-history-uses-bounded-keyset-pages (v2).
