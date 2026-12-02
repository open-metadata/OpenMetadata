# Key UI routes carry a byte budget beyond startup, and heavy libraries a static-reach allowlist

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** chirag-madlani
- **Guard:** `openmetadata-ui/src/main/resources/ui/scripts/check-bundle-chunks.mjs`
  (`ROUTE_BEYOND_BOOT_BYTES`, `BANNED_STATIC_REACH`), logic and tests in `scripts/bundle-route-budget*.mjs`
- **Related:** open-metadata/openmetadata-collate#9133, open-metadata/openmetadata-collate#9131, #39418,
  ADR:2026-11-02-ui-bundle-groups-the-entry-graph-and-isolates-silent-callback

## Context
`bundle:check` capped the bootstrap and the first view of two routes, but nothing noticed a page
growing. One static import of a lazy-worthy component pulls its whole subtree into the route: the
user profile route was fetching 34–52 files in one burst (Sentry COLLATE-FRONTEND-2P), and the cause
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
pure functions over the graph JSON, so Collate can run it on its own build with its own tables.
Costs are minified, not Brotli, bytes: they are cheap to compute for every route, and the first-view
Brotli budgets still cover what goes over the wire.
