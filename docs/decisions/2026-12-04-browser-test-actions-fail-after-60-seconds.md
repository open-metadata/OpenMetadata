# Browser-test actions fail after 60 seconds

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Chirag Madlani
- **Guard:** `vitest.browser.config.ts` (`actionTimeout`); reviewer for the wait-before-act rule
- **Related:** open-metadata/OpenMetadata#39726, #39727,
  ADR:2026-10-28-page-behaviour-is-tested-in-vitest-browser-mode-and-e2e-tests-leave-by-marking

## Context
Vitest's Playwright provider sets no limit on user actions. A `userEvent.click` whose element never
becomes actionable (detached, covered, never stable) therefore waits for the test's own limit, 300 s for
a suite under `--coverage`. It then reports only "Test timed out", with no locator and no reason. A
`CustomizeDetailPage` run on PR #39715 hung exactly like that, and the report could not say which click
had stalled.

## Decision
- Browser-test user actions fail after 60 s, doubled under `--coverage` like `scaled()`. A stuck action
  then fails with Playwright's call log, which names the locator and what it was waiting for.
- A test waits for a cold page load with `expect.element` before it acts. It never relies on an action's
  own wait for a page or module to load. The 60 s limit is safe only because tests follow this.
- After closing a dialog, a test waits for `getByRole('dialog')` to be gone before using the page behind
  it, and checks that a modal opened right after clicking its trigger.

## Consequences
- A test that clicked an element still loading after 60 s now fails, where it used to pass slowly. Fix it
  by awaiting the element with `expect.element` (and `scaled()` for a cold load) before acting, not by
  raising the limit.
- The limit is per action, so it never shortens a test that is merely long.
