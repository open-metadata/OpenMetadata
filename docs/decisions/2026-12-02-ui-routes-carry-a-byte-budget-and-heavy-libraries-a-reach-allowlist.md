# Key UI routes carry a byte budget beyond startup, and heavy libraries a static-reach allowlist

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial) · v2 2026-12-04 (another build runs the report; lazy edges and the import-cycle metric) · v3 2026-12-04 (budgets run nightly, not on pull requests)
- **Deciders:** chirag-madlani
- **Guard:** `.github/workflows/ui-bundle-budget-nightly.yml` running
  `openmetadata-ui/src/main/resources/ui/scripts/check-bundle-chunks.mjs`
  (`ROUTE_BEYOND_BOOT_BYTES`, `BANNED_STATIC_REACH`), logic and tests in `scripts/bundle-route-budget*.mjs`
- **Related:** #39564, #39559, #39418, #39560,
  ADR:2026-11-02-ui-bundle-groups-the-entry-graph-and-isolates-silent-callback

## Context
`bundle:check` capped the bootstrap and the first view of two routes, but nothing noticed a page
growing. One static import of a lazy-worthy component pulls its whole subtree into the route: the
user profile route was fetching 34–52 files in one burst (a production Sentry trace), and the cause
was found only by dumping the Rolldown graph by hand. #39418 then moved the editor, query builder,
charts and log viewer behind `import()` from the pages that do not need them up front. Without a
check, the next static import puts them back.

## Decision
- The `bundle-graph-report` build plugin also writes the chunk graph (each JS chunk's static chunk
  imports, minified bytes and modules) and the module graph (each module's static imports) to
  `node_modules/.cache/bundle-graph.json`. It runs in `writeBundle`, so the chunks and byte counts
  are those of the files in `dist` (in `generateBundle`, Vite has not yet dropped CSS-only chunks
  or injected preload lists). It runs on every production build; it costs under a second.
- A route chunk is a lazy page chunk under `src/pages/`, or a lazy chunk that an AI-mode
  `*.module.tsx` file or the ai-shell (`components/platform/ai-shell/`) imports: AI mode mounts its
  routes from those, and most of its route components live under `src/components/`.
- A route's cost is the minified bytes of its route chunk's static chunk closure minus the
  bootstrap's. MyData, Explore, Table, Database and Service details, Glossary and the user profile,
  and in AI mode the personal space, Connections, connection service details and entity detail,
  each carry a budget about 7 % above the measured cost, rounded up to 10 KiB. A route over budget
  fails `bundle:check` with its five largest chunks and the shortest static import chain from the
  route module to each.
- tiptap, katex, `@react-awesome-query-builder`, echarts, `@melloware/react-logviewer` and
  `emojibase-data` may be statically reached only from the route chunks listed for each; any other
  route chunk fails with the chain to the library. Other lazy components are not checked: many are
  the lazy boundary around the library itself, and listing them would make the allowlist about 50
  entries of noise. The lists are measured, and an entry that stops reaching its library fails
  too, so they only shrink. An eagerly imported secondary tab that is on a list today says which
  change makes it lazy, and that change removes the entry.

## Consequences
A PR that makes a key route heavier, or pulls a heavy library into a page eagerly, is told which
import did it. Lower a budget when a route shrinks; raise it only when the growth is the feature,
and say so in the PR. A new heavy library or key route is added to the same tables. The logic is
pure functions over the graph JSON, so another build of these sources can run it with its own
tables.
Costs are minified, not Brotli, bytes: they are cheap to compute for every route, and the first-view
Brotli budgets still cover what goes over the wire.

## Amendment v2 — 2026-12-04

- `bundleGraphReport({ root, output })` takes the directory module ids are relative to and the
  report path, so a build that compiles these sources from elsewhere (Collate's UI compiles a copy)
  writes its own report with its own module keys. The defaults keep this UI's behaviour.
- The report also records `lazyModules`, each module's `import()` targets, kept apart from
  `modules` so the budgets still walk static imports only.
- `largestImportCycle(graph)` returns the largest set of the app's own modules that all reach each
  other through static and lazy imports (packages and virtual modules excluded). `bundle:check`
  prints its size; it is not gated until #7947 has brought it down (1,029 modules on 2026-12-04).

## Amendment v3 — 2026-12-04

- **The budgets run nightly, not on pull requests.** `ui-bundle-budget-nightly.yml` builds `main`
  each night, runs `bundle:check` and posts any breach, with its import chain, to Slack. A release is
  not cut every night, so a regression has time to be fixed before it ships, and an unrelated pull
  request is never blocked by a budget. `ui-checkstyle` still builds the UI on pull requests for the
  bundle runtime check, which is about correctness, not size.
