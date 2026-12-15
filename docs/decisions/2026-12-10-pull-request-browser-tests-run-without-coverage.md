# Pull-request browser tests run without coverage

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial), v2 2026-12-12 (merge-queue entries no longer run browser tests)
- **Deciders:** Chirag Madlani
- **Guard:** reviewer
- **Related:** `.github/workflows/ui-browser-tests.yml`, `src/test/browser/impact.ts`

## Context

Every browser-test run collected istanbul coverage. Two things read it:

- **The impact map.** `impact.ts` records, from the coverage counters, which source files each test
  file executed. Test selection reads that map. Only passing runs on code that reaches main write
  it: the full run on main every 6 hours, a manual run, and merge-queue entries.
- **The pull-request job summary.** It showed how many of the PR's changed lines the tests that ran
  executed.

Coverage makes a run about 30% slower: three test files took 45 s without it and 60 s with it,
measured twice. Pull requests paid that on every shard, for one summary line.

## Decision

A pull-request run uses `yarn test:ui:run`, with no coverage. The full run on main, manual runs and
merge-queue entries keep `yarn test:ui:coverage`, because the impact map is built from their
counters. The report no longer shows changed-line coverage; `browser-tests-report.mjs` reports what
ran and the results.

## Consequences

- Pull-request browser tests finish faster.
- A pull request no longer shows how much of its changed code the browser tests executed. The
  selection summary still lists changed code that no browser test executes.
- Turning coverage off on the merge queue too would leave the map refreshed only by the run every
  6 hours, so selection would go stale between full runs. Revisit only if the queue's coverage cost
  outweighs that.

## Amendment — 2026-12-12: merge-queue entries no longer run browser tests

Merge-queue entries no longer run the browser tests
(ADR:2026-12-11-browser-tests-do-not-run-in-the-merge-queue), so they no longer use `yarn
test:ui:coverage` or write the impact map. Coverage runs only in the full run on main and in manual
runs, and only those write the map. The trade-off named under Consequences was taken: the map is
refreshed every 6 hours.
