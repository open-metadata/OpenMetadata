# Glossary, Data Quality and Incident Manager leave row access to their list APIs and show the empty state on a 403

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Rohit0301
- **Guard:** `AuthenticatedAppRouter.test.tsx` ("renders %s without a resource-level view grant"), `GlossaryRouter.test.tsx`, `GlossaryPage.test.tsx` ("GlossaryPage without a resource-level glossary view grant"), `TestSuites.test.tsx`, `TestCases.test.tsx`, `IncidentManager.test.tsx` (the "refuses the caller" cases)
- **Related:** #33834; #31783; #39936; ADR:2026-12-04-services-settings-list-leaves-row-access-to-the-list-api

## Context
The Glossary pages, the Data Quality page and the Incident Manager gated their routes, their list
fetches and their bodies on the resource-level `/permissions` answer. A `hasDomain()` view rule
answers `conditionalAllow` there, which `resourceLevelConditionalAllow = 'strict'` reads as
denied, so a domain-scoped user saw "Access Denied" and no list request was sent, although the
backend serves exactly that user's rows.

## Decision
- These pages do not check `/permissions` before reading. Routes render, list and summary requests
  always go out, and the API decides which rows come back. This is the Services rule
  (ADR:2026-12-04-services-settings-list-leaves-row-access-to-the-list-api) applied to these pages.
- A 403 from a list API renders the page's normal empty state, not `PermissionPlaceholder`, and no
  toast (GET 403 toasts are suppressed in `ToastUtils`).
- A detail page (a glossary, a term, a test case, a test case version) relies on its entity: the
  entity GET or the entity-level `/permissions/{type}/name/{fqn}` answer, which the backend
  evaluates against that entity. A refused entity shows the forbidden page or `PermissionPlaceholder`;
  its data is never shown.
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
  (`retainReadableRows`), so a page can come back short. Incident rows and the Data Quality summary
  counts (`dataQualityReport`) are filtered only by the policy clause added to the search query,
  which happens only when "Enable Roles & Policies in Search" is on (off by default). With it off,
  a caller who passes the type-level check sees every incident and unfiltered counts, the exposure
  tracked in #39936.
- A caller with no view grant costs one list request answered with 403.
- A caller who may create but not view sees the first-run empty state with its create action.
