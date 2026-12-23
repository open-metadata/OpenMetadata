# Python tests live under their owning package and pull requests run what a change can break

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial) · v2 2026-12-23 (conftest imports count for the tests in their scope; the layer check runs on every Python change; a conftest imports only its own connectors)
- **Deciders:** Mayur Singal
- **Guard:** `ingestion/tests/tooling/test_python_test_inventory.py` (ownership rules),
  `ingestion/tests/tooling/test_select_python_tests.py` (selection rules)
- **Related:** `docs/plans/2026-12-09-python-test-layers.md`;
  ADR:2026-11-11-python-ci-selects-workloads-by-event;
  ADR:2026-11-25-browser-tests-are-selected-before-main-and-run-in-full-on-main

## Context
Every Python pull request ran all 14,000+ unit tests, whatever it changed. Connector tests were spread
across `unit/topology/`, `unit/source/` and `unit/observability/`, so neither a contributor nor a script
could tell which tests covered a module. `ingestion/.importlinter` already defines the layers the code
respects.

## Decision
- **Ownership.** A test belongs to the most specific package in the highest `.importlinter` layer it
  imports. A connector test belongs to its connector, and a shared connector module's test belongs to its
  connector type. `ingestion/scripts/python_test_inventory.py` applies the rules and reports where each
  test belongs.
- **Layout.** A test lives at `tests/<suite>/<owner as path>/`, for example
  `tests/unit/ingestion/source/database/mysql/`. Its layout below that directory is free. Tests that
  exercise several packages of one layer on purpose stay where they are and are listed as ambiguous.
  Integration suites move only as whole directories, by connector, connector type or layer name, or by a
  single shared owner; a suite with mixed owners stays whole. A `conftest.py` reaches every test below it,
  so it imports only connectors whose test directory contains it; `python_test_inventory.py --check` fails
  otherwise, unless `CONFTESTS_IMPORTING_OTHER_CONNECTORS` records why it cannot move.
- **Selection.** `ingestion/scripts/select_python_tests.py` (`make python_affected`) selects tests for a
  diff, and only ever adds tests:
  - a connector change runs that connector's tests, the tests of connectors that import it, and the
    entrypoint tests;
  - a framework change runs every test owned by its layer or a higher one, because siblings in a layer may
    import each other;
  - a changed test runs that test, and a changed test helper or conftest runs its directory;
  - any test whose imports reach a changed module, through `metadata.*` sources or other test modules,
    runs too; the import graph is read statically on every run. The imports of every `conftest.py` from a
    test's directory up to its suite root count as that test's imports;
  - `unit/test_import_layers.py` runs for every Python change, because `lint-imports` checks every module.
- **Assertion smells only shrink.** `ingestion/tests/assertion-smells-baseline.json` records each file's tests
  with no assertion, only mock-call checks, only existence checks, or 3+ internal patches;
  `python_test_inventory.py --check` fails a PR whose file exceeds it.
- **Fallback.** A change to primitives, generated models, any target of an `ignore_imports` edge, suite
  setup, shared test data, build inputs, the selector or an unrecognised path runs everything. So does a
  Python change that selects no test: an empty selection never skips the suite. A moved file counts at
  both its old and its new path.
- **Backstop.** Only pull requests select. The merge queue runs every unit test (`select-tests` stays off there),
  so a miss is caught before main; the nightly run covers what reaches main without the queue, and what
  static selection cannot see, such as connectors loaded by name at runtime.

## Consequences
- **Faster PRs.** A connector change runs that connector's tests instead of the whole suite. Changes to
  shared code still run everything, so the gain depends on how often PRs touch only one connector.
- **Misses are caught late, not lost.** A selection miss passes the pull request and fails the merge queue's
  full run, or the nightly run for a change merged without the queue.
- **Revisit when** the nightly run regularly fails on changes that selection passed. A runtime-recorded
  map, as the browser tests use, would then be worth its infrastructure.
- **Downstream distributions** that overlay the `metadata` namespace keep running their own full suites.
