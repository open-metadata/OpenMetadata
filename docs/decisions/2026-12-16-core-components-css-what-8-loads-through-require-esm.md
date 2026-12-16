# svgo and css-select load the css-what 8.1.0 pin through require(esm), so core-components' Node stays at 22.12 or later

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Harsh Vador
- **Guard:** `engines.node` in `openmetadata-ui-core-components/src/main/resources/ui/package.json`;
  no CI job runs `icons:generate`, so otherwise `reviewer`
- **Related:** #40727 (main), #40729 (2.1); GHSA-4x64-245j-54h4

## Context

GHSA-4x64-245j-54h4 affects css-what from 3.0.0 up to 8.1.0. In core-components the only copy is
the one `svgo` 3.3.5 requests, directly and through its `css-select` 5.2.2, both as `^6.1.0`. svgo
is a devDependency used only by `scripts/generate-icons.mjs`. No svgo release declares a fixed
css-what: 4.1.0, the latest, still asks for `css-what ^7` and `css-select ^6`. There is no fixed
6.x or 7.x.

css-what 8 is ESM-only (`"type": "module"`, no `require` export condition). svgo's `lib/style.js`
and css-select's `lib/compile.js` load it with `require("css-what")`. That works only on a Node
that supports `require(esm)` without a flag, which is 22.12 and later. On Node 18, `require('svgo')`
fails with `ERR_REQUIRE_ESM`. `package.json` cannot carry a comment saying so.

## Decision

In core-components' `resolutions`, css-what is pinned to 8.1.0 under svgo and css-select only
(`svgo/css-what` and `css-select/css-what`; `**/svgo/css-what` and `**/css-select/css-what` on
Yarn 1 branches). The pin stays scoped. A bare `css-what` pin would also move any future requester
that cannot load an ESM-only package.

core-components' `engines.node` stays at 22.12 or later while the pin exists.

## Consequences

The icon output is unchanged: `icons:generate` produces byte-identical components, and svgo
3.3.5's 328 plugin test fixtures produce identical output under css-what 6.2.2 and 8.1.0. The
`parse`, `isTraversal`, `SelectorType` and `AttributeAction` exports that svgo and css-select use
are the same in 8.x.

Remove both pins when svgo releases a version whose css-what and css-select both resolve to
css-what 8.1.0 or later, and move svgo to it in the same change.
