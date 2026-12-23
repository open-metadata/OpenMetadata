# Playwright specs are selected by product area, and the merge queue runs the plan

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial) · v2 2026-12-09 (the merge queue is unused, so the plan
  is recorded against main pushes; test/mock/docs files, generated types and ingestion-only diffs
  stop sending commits full) · v3 2026-12-16 (the queue is in use and `enforce` is on; pushes to main
  no longer run the suite, the daily run does)
- **Deciders:** Chirag Madlani
- **Guard:** `.github/scripts/tests/test_playwright_ci_planning.py` (every area glob matches a file;
  every runnable spec belongs to exactly one area; the ladder rungs) and
  `test_playwright_merge_group_validation.py` (shadow/enforce wiring)
- **Related:** #35439, closed #35441

## Context
Every merge-queue entry ran the whole Playwright suite (~460 specs) whatever it changed. The
selector already existed, but keyed on hand-written source→spec pairs plus a generated
import/testId map that was committed, drifted, and needed its own CI job to keep honest. Specs span
the whole codebase, so a selection keyed on single files kept going full or missing coverage.

## Decision
- `.github/playwright/impact-map.json` declares **product areas**. Each owns repo-relative source
  globs (Java, ingestion, UI) and spec globs, and names one smoke spec. Every runnable spec belongs
  to exactly one area, unless listed in `allowMultiArea`.
- `select_playwright_tests.py` plans a diff as a ladder in which every rung only adds specs:
  changed specs; areas owning a changed file; the hand-written and generated mappings; the areas
  of the `src/pages/**` files that import a changed `src/**` file within 4 hops (static and lazy
  imports); one smoke spec per area unless the diff is only runnable specs.
- It plans the **full** suite when a `sharedInfrastructure` glob matches, when a `core` file is
  not bounded by the import walk to 1–5 areas whose pages are all owned, when a code file under
  `UNMAPPED_CODE_ROOTS` matches no rung, or when the selection exceeds 60% of runnable specs.
  `schedule`, `push` and `workflow_dispatch` with `full_suite` stay full.
- `merge_group` plans from `base_sha..head`. The repository variable `PLAYWRIGHT_SELECTION`
  (`shadow` when unset) decides what runs: `shadow` runs the full suite and records the plan and
  any failed spec outside it (an escape) in the summary; `enforce` runs the plan.
- The generated map is built at plan time, in CI and in `plan_local_playwright.py`, and never
  committed. Pull requests run no Playwright; `playwright-plan` reports the plan in the job summary.

## Consequences
The queue cost tracks the change instead of the suite. A wrong area map now drops coverage
instead of wasting it, which is why the default is `shadow`: flip to `enforce` only after the
shadow summaries show no escapes over a meaningful window, and run
`replay_playwright_selection.py` weekly to see which rungs send commits full. A new spec
must be placed in an area, or the guard tests fail. Unit-test files under `src/**` and
`src/test/**` still count as code and can send a commit full; exempting them is a later, separate
decision.

## Amendment — 2026-12-09: the plan is recorded against main pushes
The repository does not use the merge queue: the Actions API shows no `merge_group` run since
2026-11-03, so shadow mode recorded nothing. `playwright-postgresql-e2e.yml` now runs on `push` to
main. A push plans `github.event.before..HEAD` (falling back to `HEAD~1..HEAD` when `before` is
zero or unreachable), always runs the full suite, uploads the plan as `playwright-selection`, and
the summary records escapes from it. `enforce` is not wired to push; that waits for the push
shadow record. `merge_group` behaves as before.

A replay of 20 of the last 30 main commits planning full showed three rules that send commits
full for no reason a spec can see, so the selector now applies them:
- the map's `ignored` globs (unit/browser tests, `src/test/**`, `__mocks__`, `*Test.java`, Markdown,
  `docs/**`) skip every rung, settling the deferred unit-test question above; a changed Playwright
  spec still runs, and `openmetadata-integration-tests/` keeps its own mapping;
- a generated TypeScript type selects the area its schema path names (`generatedTypeAreas`)
  instead of walking imports as `core`; an unmatched generated file stays `core`;
- a diff whose only code is under `ingestion/` plans `services-ingestion-agents` plus smoke and
  never goes full; the hand mappings for ingestion paths still add their specs.

The replay moved from 10 targeted / 20 full to 18 targeted / 12 full. Raising the import-walk bound
from 5 to 8 areas moved no commit, so it stays 5.

## Amendment — 2026-12-16: the queue runs the plan and main runs in full once a day
The merge queue is back on, and `PLAYWRIGHT_SELECTION` is set to `enforce`. From 2026-12-09 to
2026-12-16, the failed tests that could be recovered gave 6 escapes, none caused by the PR under
test: one spec was already broken on main, and five failures were flaky tests that passed a later
full queue run of the same PR. Most shard results had expired, so those came from run annotations.

The full run on pushes to main, added on 2026-12-09 because the queue recorded nothing, is removed.
Of its 179 runs by 2026-12-16, 122 were cancelled by a later merge; about 9 a day finished, each
costing about 260 runner-minutes; and its 6 failures alerted nobody. The full suite now runs on main once
a day (`schedule`, 02:30 UTC) and on demand, as browser tests do
(ADR:2026-11-25-browser-tests-are-selected-before-main-and-run-in-full-on-main). A failure in its
tests or its setup posts to #pw-health.

A spec the plan misses therefore lands on main and fails within a day, and the merge that caused it
has to be found among that day's merges. If that takes too long, run the schedule more often before
bringing back a run per merge. Setting the variable to `shadow` restores the full suite, and the
escape record, in the queue.
