# UI write flows and shipped-role checks stay in Playwright

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial) · v2 2026-12-18 (repeated write flows keep one real-server test per code path)
- **Deciders:** karanh37
- **Guard:** reviewer — a `migratedTo.*` tag on a Playwright test that changes data through the UI
  and checks the result, or that checks a shipped role, is a review finding
- **Related:** ADR:2026-10-28-page-behaviour-is-tested-in-vitest-browser-mode-and-e2e-tests-leave-by-marking,
  open-metadata/OpenMetadata#40763

## Context
ADR:2026-10-28-page-behaviour-is-tested-in-vitest-browser-mode-and-e2e-tests-leave-by-marking moves
page behaviour to browser tests and keeps cross-feature journeys in Playwright. It does not say
where a single-page flow that writes data belongs. A browser test proves the request the page
sends; a Java IT proves what the server stores; neither proves that the page, the server and the
seeded policies agree end to end. Moving these flows out of Playwright left the UI write paths and
the roles we ship covered only by mocks.

## Decision
- A Playwright test that changes data through the UI (create, edit, save, rename, delete, move,
  restore, upload, link) and then checks the result — by reload, re-open, another user's view, a
  list or card refresh, or the response — stays in Playwright and is not tagged `migratedTo.*`.
- A Playwright test that checks a role the product ships (Data Consumer, Data Steward, and the
  other seeded roles and policies) stays in Playwright and is not tagged.
- Only checks that make no change move to browser tests: control visibility per permission,
  navigation and URL state, history, clipboard, unsaved-changes guards, search routing,
  client-side state. A browser test may still cover the page side of a write flow; the Playwright
  test stays alongside it.

## Consequences
The migration moves fewer tests, and the Playwright suite keeps a real-server test for every UI
write path and every shipped role. A browser-test permission matrix uses personas built from the
rules under test, not the shipped roles. Revisit if a cheaper layer gains a real server and the
seeded policies (for example, browser tests against a live backend).

## Amendment
v2 2026-12-18. **Repeated write flows keep one real-server test per code path.** When the same
write flow runs in a loop (entity types, operators or other variants), keep one real-server
Playwright test per distinct code path, untagged. The other variants may move, but only when both
of these hold:
- a browser test checks, for each variant, the exact request the page sends;
- a Java IT checks, for each variant, what the server does with that request.

If the browser test and the IT build the request separately and nothing ties them to the same
payload, every variant stays in Playwright. A shipped-role check keeps one real-server test per
role, not one per variant.

- Doesn't fit yet: `Entity.spec.ts` — 16 types call the same `EntityClass` methods and each has
  its `EntityDataSteward.<Type>` / `EntityAdmin.<Type>` browser test, but those assert the saved
  state and the number of patches, not the request, and
  `EntityPageSearchIT#tierTagGlossaryTermAndCertificationEditsMoveTheAssetBetweenQuickFilters`
  builds its own combined PATCH. Every type's tier, certification, tag, glossary term, follow and
  delete flow stays until one fixture ties the two to the same payload. The Data Consumer and Data
  Steward follow and `EntityVersionPages.spec.ts` are the same.
- Doesn't fit: `DataContractsSemanticRules.spec.ts` — the JsonLogic is per operator and the IT
  builds its own rules with Java helpers, so a shared fixture has to exist first.
  `DataAssetRulesEnabled.spec.ts` — `DataAssetRulesIT` covers only table, topic and a service.
  `NestedChildrenUpdates.spec.ts` — two write paths (entity PATCH and
  `PUT /columns/name/{fqn}`) with per-type JSON paths.
