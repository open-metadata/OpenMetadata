---
name: writing-browser-tests
description: Use when writing or moving a Vitest browser test (`*.browser.test.tsx`) in openmetadata-ui, or when a Playwright check is about one page's behaviour and should move to one. What to do and what not to do, learned from the browser-test migration waves.
user-invocable: true
---

# Writing browser tests

Which layer a check belongs in, and the short version of the rules, are in
`.claude/rules/frontend-browser-tests.md`; commands are in
`openmetadata-ui/src/main/resources/ui/src/test/browser/README.md`. This skill is the practice:
what made tests pass once and stay green. Paths below are relative to
`openmetadata-ui/src/main/resources/ui/`.

## Do

- **Mount the real app.** `renderApp(url)` for a page, `renderWithApp(<Component />, { url, path })`
  for one component, both from `src/test/browser/renderWithApp.tsx`. A list page uses
  `describePaginatedList` from `src/test/browser/paginationContract.ts`.
- **Reuse the fixtures** in `src/test/browser/fixtures/` before writing a handler: `personas.ts`
  (`ADMIN`, `DATA_STEWARD`, `DATA_CONSUMER`, `servePersona`), `entityPage.ts` (`serveEntity`; PATCH
  applies the JSON patch and records it), `search.ts` / `paging.ts` (`serveSearch`, `serveList`),
  `lineage.ts` (`serveLineage`), and the table, hierarchy, glossary and domain factories.
- **Mock every `/api` call the page makes**, with `worker.use(...)` from `src/test/browser/msw.ts`.
  `src/test/browser/setup.ts` fails the test on any unmocked `/api/*` request. Shape each response
  like the server's (paging, `hits.total`, `href`), typed against the generated model.
- **Assert both sides:** what the user sees, and what the page sent (`server.patches`, query params,
  request bodies, request count; `networkIdle` from `src/test/browser/network.ts` before counting).
- **Give cold loads room.** A `beforeEach` / `beforeAll` that mounts a page takes
  `scaled(90_000)` as its timeout (`src/test/browser/timeouts.ts`): loading the lazy chunks cold can
  pass the 30 s default, and coverage runs are about 2× slower.
- **Wait out debounced searches.** After typing into a search, wait until the list shows only the
  filtered result, then click. The core `TreeSelect` searches 300 ms after typing and replaces the
  tree; a click before that lands on a node about to be replaced. See `toggleDomain` in
  `src/test/browser/entity-matrix/entityMatrix.ts`.
- **Unique, valid UUIDs.** Build ids with `uid(prefix, i)` / `many(count, make)` from
  `src/test/browser/fixtures/entities.ts` and pass an explicit index rather than deriving one,
  so no two fixtures in a test share an id.
- **Reset permissions when the persona changes.** Entity permissions are cached on the app's
  `queryClient` (`src/queryClient.ts`) across a file's tests; call `queryClient.clear()` before
  serving a different persona, or the previous test's answer is reused.
- **Let a scrolling grid settle** before opening a react-aria select in it: react-aria closes a
  popover when its trigger's container scrolls, and the browser reports the grid's scroll a frame
  late. Wait until the scroll position stops changing, then open.
- **Confirm a fragile click from the DOM.** A click a re-render can drop (pickers, panel tabs) goes
  through `openPicker(trigger, ready)`; confirm a pick with `setSelected` (both in `entityMatrix.ts`).

## Don't

- **No sleeps.** Wait on a condition: `expect.element`, `expect.poll`.
- **No retries.** Neither `retry` options nor loops that repeat a step until it passes. Where no
  event marks a widget ready, redo only an action the DOM shows did not stick, with the reason in a
  comment.
- **No `vi.mock` of our own components.** A test that needs it belongs in Jest.
- **No borrowed `node_modules`.** Install from this checkout's lockfile (`yarn install`) and run the
  format chain in CI's order on the changed files: `yarn organize-imports:cli`, `yarn lint:base --fix`,
  `yarn pretty:base --write`, `yarn license-header-fix` (the `ui-checkstyle` skill runs exactly
  this). A symlinked `node_modules` from another worktree formats with other versions and CI
  disagrees.

## Moving a Playwright test

Write the browser test, then tag the Playwright test with it and leave it running until the
replacement is validated. Do not delete it in the same change:

```ts
import { migratedTo } from '../../constant/migration';

test('…', migratedTo.browser('src/…/X.browser.test.tsx'), async ({ page }) => { … });
```

`migratedTo.javaIT('Class#method')` and `migratedTo.split(file, 'Class#method')` cover API checks
(`playwright/constant/migration.ts`).

## Before you finish

- `yarn test:ui:run <file>` passes; `yarn test:ui:coverage <file>` too when the test mounts a page.
- Run the format chain above, then `yarn tsc:check`.
- In the PR, say which layer each new check uses and why.
