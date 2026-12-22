# Page behaviour is tested in Vitest browser mode, and E2E tests leave by marking

- **Status:** Proposed
- **Revisions:** v1 2026-10-28 (initial) · v2 2026-12-11 (defines when a replacement is validated) · v3 2026-12-15 (a test an existing test already covers is deleted directly)
- **Deciders:** Chirag Madlani
- **Guard:** `src/test/browser/setup.ts` fails any browser test that makes an unmocked `/api/*`
  call; `playwright/constant/migration.ts` tags (`@migrated-browser`, `@migrated-java-it`) list
  what moved; reviewer for the layer a new test lands in
- **Related:** open-metadata/OpenMetadata#35623, open-metadata/OpenMetadata#36198,
  open-metadata/OpenMetadata#36327

## Context
Most Playwright time goes to checks of one page's behaviour (paging, URL state, pickers,
permission-driven controls) that need a full server stack only because Playwright has no other
way to render the page. They are slow, need seeded data, and fail for reasons unrelated to the
page. Rendering the real page in a real Chromium with only the network mocked gives the same UI
confidence at a fraction of the cost.

## Decision
- A page or feature working with its real children is tested in Vitest browser mode with MSW
  (`*.browser.test.tsx`), never with `vi.mock` of our own components. Every `/api/*` call must
  have a handler, and handlers mirror the server's real response shape.
- What the API does (CRUD, PATCH semantics, permissions, cursors, search results) is tested in a
  Java integration test.
- Playwright keeps journeys that cross features against a real server, and anything that needs
  the real search index or cross-page state.
- A Playwright test whose coverage moved to a new test is not deleted in the same change. It is
  tagged with `migratedTo.browser(file)`, `migratedTo.javaIT('Class#method')` or
  `migratedTo.split(...)` and keeps running until the replacement is validated; then it is
  deleted. Before a test that exercised a real-server contract is deleted, a Java IT must cover
  that contract.
- A tagged test counts as validated, and may be deleted, once every browser-test file it names has
  been on `main` for at least 3 days and has passed at least 10 consecutive full scheduled
  `UI Browser Tests` runs since it landed or since it last failed, and every Java IT method it
  names exists on `main`. The deletion PR shows that evidence per spec.
- A Playwright test whose assertion an existing Jest, browser or Java IT test on `main` already
  makes is deleted without a tagging period. The deletion PR names, per deleted test, the test that
  covers it, and a test that exercised a real-server contract is deleted only when a Java IT on
  `main` covers that contract. A test that is only partly covered is tagged and moves as above.

## Consequences
Playwright shrinks to genuine flows and the browser suite runs without a backend on UI changes.
Browser tests can only check that the UI agrees with handlers the author wrote, so the handlers
must copy the server's shape, and the server half of any deleted E2E check must live in a Java
IT. Revisit if the mocked shapes drift from the server often enough that browser tests pass
against behaviour the server no longer has.

## Amendment: when a replacement is validated (2026-12-11)

v1 said a tagged test is deleted once its replacement "is validated" without saying what that
means. The Governance deletion PRs (#40156–#40159 and those under #39985) all used the same bar,
now written into the Decision above: 3 days on `main`, 10 consecutive green full scheduled runs
since landing or the last failure, and every named IT present. Three days lets the 6-hourly
schedule run the file a dozen times; ten consecutive runs is enough to catch the flakes the
browser-test waves have shown so far, which recurred within a day or two.

## Amendment: a test an existing test already covers is deleted directly (2026-12-15)

The tagging period exists to prove a *new* replacement before the old test goes. When the
replacement is a Jest, browser or Java IT test that was already on `main` before the move, it has
been through its scheduled runs already, so waiting adds nothing; and a Jest test has no
`migratedTo` tag to point at. The per-team classification issues (open-metadata/openmetadata-
collate#9194 and its siblings under open-metadata/openmetadata-collate#8315) already list "covered
elsewhere already, say where in the PR" as a delete verdict; this writes it down. open-
metadata/OpenMetadata#40660 is the first PR under it: each deleted test is listed with the test
that covers it, and tests covered only on the classic page (not the AI-mode page they ran on) were
kept.
