# Playwright specs are selected by product area, and the merge queue runs the plan

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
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
