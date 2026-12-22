# Browser tests do not run in the merge queue

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** Chirag Madlani
- **Guard:** `ui-ci.yml` (the `browser` job is skipped on `merge_group`); reviewer
- **Related:** #40429, #40430; supersedes the merge-queue parts of
  ADR:2026-11-25-browser-tests-are-selected-before-main-and-run-in-full-on-main,
  ADR:2026-11-26-ui-ci-runs-from-the-event-entrypoints-behind-one-required-check and
  ADR:2026-12-10-pull-request-browser-tests-run-without-coverage

## Context
A merge-queue entry selected browser tests the same way its pull request had: the same impact map
and the same diff. So the queue reran the tests the pull request had just passed, on up to 5
shards. A browser-test flake unrelated to the change then ejected the entry, as it did for #40346
and #39792. The queue's own value was catching a clash between pull requests merged together. The
full run on main every 6 hours catches that too, and alerts #pw-health.

## Decision
- The merge queue does not run the browser tests: `ui-ci.yml` skips its `browser` job on
  `merge_group`. Lint and Jest still run there, and `ui-tests-status` still reports.
- The impact map comes only from passing scheduled or manual full runs on main, and each one
  writes the map afresh. Queue runs neither publish a map nor update one.
- A selection miss, or a clash between pull requests merged together, is caught by the next
  6-hourly full run on main.

## Consequences
- Queue entries are faster, and browser-test flakes no longer eject them. Merge-queue time goes to
  Playwright, which pull requests do not run in full.
- Browser tests no longer block a merge. A regression they would catch reaches main and surfaces
  within about 6 hours, in #pw-health.
- The map can be up to 6 hours behind main, so a pull request opened in that window may select a
  little less than a fresher map would.
- Revisit if the full run on main starts failing often from clashes the queue would have caught.
