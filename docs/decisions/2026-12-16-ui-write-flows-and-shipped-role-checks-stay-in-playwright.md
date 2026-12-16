# UI write flows and shipped-role checks stay in Playwright

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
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
