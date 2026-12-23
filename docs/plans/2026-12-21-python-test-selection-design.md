# Organise ingestion tests by package and run only the tests a pull request can break

- **Status:** Implemented on the PR stack behind [#40259](https://github.com/open-metadata/OpenMetadata/pull/40259)
  (open against `main`). CI wiring in `ci-pr.yml` is not done; see [Rollout](#rollout).
- **Date:** 2026-12-21
- **Baseline:** `4e550887023`, whose content reached the stack branch through #40332. Numbers below are measured at that commit.
- **Decision record:** ADR:2026-12-10-python-tests-live-under-their-owning-package-and-prs-run-what-a-change-can-break
- **Related:** `docs/plans/2026-12-09-python-test-layers.md` (layer map, ownership rules, exceptions);
  ADR:2026-11-11-python-ci-selects-workloads-by-event;
  ADR:2026-11-25-browser-tests-are-selected-before-main-and-run-in-full-on-main; issue #40464

## Summary

Every Python pull request ran the whole ingestion unit suite, around 14,500 tests, whatever it changed.
Connector tests were split across `unit/topology/`, `unit/source/` and `unit/observability/`, so nobody,
human or script, could say which tests covered a module.

This work gives every test one owning package, taken from the layers `ingestion/.importlinter` already
enforces. It moves each test under that package (`tests/unit/ingestion/source/database/mysql/`). It adds
a selector that maps a diff to the tests it can break, and a guard that stops weak assertions from
growing. A MySQL connector change selects 95 of 902 unit test files instead of all of them. A change to
shared code still runs everything, and the merge queue always runs the full suite.

## Goals and non-goals

Goals:
- "Where does this test go?" has one mechanical answer that a script can check.
- A pull request runs the tests its change can break, and never fewer when unsure.
- Tests stop gaining assertions that verify nothing (no assert, only `assert_called*`, only `is not None`).

Non-goals:
- Python CI environments and the connector CLI E2E v2 migration (tracked separately).
- Editing `.github/workflows/**`. That needs a maintainer (see [Rollout](#rollout)).
- A runtime coverage map. Static imports are enough to start; the ADR names when to revisit.

## Design

Four pieces, each usable alone:

| Piece | Entry point | What it does |
| --- | --- | --- |
| Inventory | `ingestion/scripts/python_test_inventory.py` | Gives each test file an owner, an expected directory, a placement status and assertion-smell counts |
| Layout | `ingestion/tests/{unit,integration}/<owner as path>/` | The moved tests: unit in #40331, integration in #40332 |
| Selector | `ingestion/scripts/select_python_tests.py`, `make python_affected`, `make python_affected_run` | Maps changed paths to test files, or to "run everything" |
| Smell guard | `make check_assertion_smells`, `ingestion/tests/assertion-smells-baseline.json` | Fails when a file's smell counts, or the suite's totals, grow |

```mermaid
flowchart LR
  IL[ingestion/.importlinter<br/>layers + ignore_imports] --> INV[python_test_inventory.py<br/>owner per test file]
  INV --> LAYOUT[tests/&lt;suite&gt;/&lt;owner&gt;/]
  INV --> SEL[select_python_tests.py]
  IL --> SEL
  DIFF[git diff vs merge base] --> SEL
  SEL -->|paths / ALL / empty| ACT[python-unit action<br/>select-tests input]
  INV --> GUARD[--check baseline<br/>--check-total base branch]
  GUARD --> ACT
```

### Ownership

`ingestion/.importlinter` is the only source of layers. The selector and inventory read it at run time
and never copy it. From top to bottom: entrypoints (`workflow`, `cli`, `sdk`, …), connectors
(`ingestion.source`), framework (`profiler`, `sampler`, `ingestion.lineage`, …), entity resolution,
primitives (`utils`, `ingestion.ometa`, …) and generated models.

A test's owner is the most specific package in the highest layer it imports. Tests import lower
layers (generated models, utils) only as fixtures. A connector test is owned by its connector
(`ingestion.source.database.mysql`), and a shared connector module's test by its connector type
(`ingestion.source.database`). The plan lists the tie-break rules: a directory that names a connector
counts as importing it, entrypoint imports don't take a test that also names a connector, and so on.
Each rule has a test in `ingestion/tests/tooling/test_python_test_inventory.py`.

Each file gets one of four statuses: `placed`, `misplaced`, `ambiguous` (it uses two sibling packages
in one layer on purpose, like the cross-connector tag stage tests) or `unclassified`.

### Layout

A test lives at `tests/<suite>/<owner as path>/`. Its layout inside that directory is free. Fixtures,
`data/` and `resources/` move with the tests that read them. Per-directory conftests move with their
directory and never move up. A conftest reaches every test below it, so it imports only connectors
whose test directory contains it. `python_test_inventory.py --check` fails on a conftest that imports
another connector, unless `CONFTESTS_IMPORTING_OTHER_CONNECTORS` records why it cannot move. The one
entry is `integration/auto_classification/containers/conftest.py`, which reads the storage connector's
manifest template and sits in a mixed-owner suite that stays whole.

Integration suites are end to end, so they move only as whole directories. A directory moves when it
is named after a connector (`sql_server` counts as `mssql`), a connector type or a layer package, or
when all its tests share one owner. A suite whose tests have mixed owners (`auto_classification`,
`orm_profiler`, `tags`, `test_suite`) stays whole where it is.

Both moves were checked for equivalence. The unit move (#40331) gave identical pass/fail across
19,013 tests, and the integration move (#40332) gave identical collection. Repo-tooling tests (import
layer checks, ruff suppression checks, image guards) moved to `ingestion/tests/tooling`, which runs
nightly.

State at the baseline: 1,105 files, 14,529 test functions. 972 files are placed, 42 misplaced (mostly
`workflow` tests, which drive connectors), 70 ambiguous and 21 unclassified.

### Selection

The selector reads `git diff --name-only --no-renames <merge-base>` plus untracked files. With
`--no-renames`, a moved file counts at both its old and its new path. It classifies each changed path:

| Changed path | Effect |
| --- | --- |
| `openmetadata-ui/`, `openmetadata-service/`, `docs/`, other Java/UI modules, `cli_e2e*`, `tooling/`, non-source `*.md` | ignored |
| Build inputs (`pyproject.toml`, `setup.py`, `uv.lock`, `noxfile.py`, `Makefile`, `openmetadata-spec/`) | run everything |
| The selector, the inventory, `.importlinter` | run everything |
| Suite setup (`tests/conftest.py`, `tests/utils/`, `_openmetadata_testutils/`, a suite-root `conftest.py`/`__init__.py`) | run everything |
| A module in primitives or generated, an unlayered module, or a target of an `ignore_imports` upward edge | run everything |
| A connector module | that connector's tests, those of connectors importing it (transitively), and every entrypoint test |
| A framework module | every test owned by that layer or a higher one, since siblings in a layer can import each other |
| `test_*.py` | that test |
| A helper or conftest in a test directory | that directory |
| Data not inside a test directory | run everything (its readers can't be seen statically) |
| Anything else | run everything |

On top of the table, the selector builds an `ast` import graph over `metadata.*` sources and
`ingestion.tests.*` modules. It adds any test whose imports reach a changed module, at any depth. The
graph counts module names in string constants (`patch("metadata.…")`, `import_module("metadata.…")`)
as imports. A deleted module keeps its import edges, so the tests that still import it run.

pytest loads every `conftest.py` from a test's directory up to its suite root, so those conftests'
imports count as the test's own. This applies to both the import graph and the owning packages.

`unit/test_import_layers.py` runs for every Python change. `lint-imports` checks every module, so a
subset that skipped it would let a new layer violation through.

Selection only ever adds tests. If a Python change selects nothing, the selector runs everything
rather than skipping the suite.

Measured at the baseline (unit files of 902, integration of 203):

| Change | Unit | Integration |
| --- | --- | --- |
| `source/pipeline/airflow/metadata.py` | 63 | 31 |
| `source/dashboard/looker/metadata.py` | 74 | 26 |
| `source/database/mysql/metadata.py` | 95 | 44 |
| `profiler/processor/core.py` (framework) | 760 | 162 |
| `source/database/common_db_source.py` (shared type module) | 888 | 202 |
| `utils/fqn.py` (primitive) | everything | everything |
| `docs/index.md` | none | none |

A leaf connector change runs about a tenth of the unit suite. The entrypoint tests and connectors that
import the changed one take up most of what remains. Framework and shared connector changes save
little. The selector takes about 9 s on a laptop, most of it building the import graph.

### Assertion-smell guard

The inventory counts four smells for each test function, judging each assert by its expression:

- `no_assertion`: no `assert`, no `raises` and no delegated `assert_*`/`check_*`/`verify_*` call.
- `mock_only`: only `assert_called*`-style checks.
- `weak_only`: only truthiness, `is not None` and `isinstance` checks. `assertTrue(a == b)` is not weak.
- `heavy_mock`: 3 or more `patch("metadata.…")` targets.

Only functions pytest collects count. A `test_*` fixture or a helper class's method does not.

The `--check` flag fails a pull request when any file's count of any smell is above its count in the
baseline. The `--check-total` flag also compares the suite totals with the base branch's baseline, read
from `HEAD^1` of the PR merge commit. A PR can therefore not raise the totals by rewriting the baseline
file. The baseline only shrinks. Since the totals survive moving a test, a file move cannot hide a
smell either.

At plan time the suite had 107 / 242 / 310 / 87 smelly tests. After #40367 it has 39 / 109 / 80 / 44.

### CI integration

`.github/actions/python-unit/action.yml`:

- **Check assertion smells** runs on every invocation (added in #40332). It needs no extra input.
  When the checkout has no `HEAD^1`, it compares totals with the checkout's own baseline.
- **`select-tests`** (default `false`) runs the selector against `HEAD^1` with `--suite unit`. It
  writes the selection to the step summary and passes the paths to `nox -s unit-tests`. It skips the
  step only when nothing Python changed. It needs `fetch-depth: 2`.

| Event | Unit tests | Why |
| --- | --- | --- |
| Pull request | selected, once `ci-pr.yml` turns on `select-tests` | fast feedback |
| Merge queue | full (`select-tests` off) | catches misses before `main` |
| Nightly | full matrix, plus `ingestion/tests/tooling` | covers changes merged without the queue, and runtime-only paths |

The selector's and inventory's own tests (`ingestion/tests/tooling`) run nightly, not on PRs, per
ADR:2026-11-11-python-ci-selects-workloads-by-event.

### Developer workflow

```bash
make python_affected                       # list what this branch can break, with a reason per file
make python_affected ARGS="--changed ingestion/src/metadata/ingestion/source/database/mysql/metadata.py"
make python_affected_run                   # run the selected unit tests (or all, when the selector says ALL)
make check_assertion_smells                # the PR guard, locally
python ingestion/scripts/python_test_inventory.py --csv /tmp/inv.csv   # expected_dir for any test
```

`.claude/rules/python-ingestion.md` now also applies to `ingestion/tests/**`. It covers where a test
goes and the smell rule. The `connector-building`, `connector-review`, `pr-checklist`, `verification`
and `standards/testing` skills point at the new paths.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Keep running everything | 14.5k tests on every PR, mostly unrelated to a connector change |
| A hand-maintained impact map, as Java uses (`.github/java-tests/impact-map.json`) | `.importlinter` already holds the layers and is enforced, so a second map would drift |
| A runtime-recorded coverage map, as the browser tests use | Needs infrastructure to record and store it. Revisit if nightly runs keep failing on changes the selector passed |
| Selecting by directory alone, without the import graph | Missed tests that reach a module through helpers (a sampler change reaching client tests); found in review of #40333 |

## Trade-offs and risks

- **Misses are caught late, not lost.** Static analysis can't see connectors loaded by a computed name,
  or files read through computed paths. Such a miss passes the PR and fails the merge queue's full run,
  or the nightly run for a direct merge.
- **The gain depends on the PR mix.** Leaf connector changes gain a lot. Framework, shared connector
  and primitive changes gain little or nothing.
- **Conservative fallbacks cost time, not correctness.** Each "run everything" rule trades speed for a
  guaranteed full run.
- **Downstream distributions** that overlay the `metadata` namespace can break on a lower-layer
  change even when every OpenMetadata test passes. They keep running their own full suites. The
  inventory takes `--tests` and `--source` flags for an overlay tree.

## Rollout

| Step | State |
| --- | --- |
| Layer map and inventory (`docs/plans/2026-12-09-python-test-layers.md`) | Done; named reviewer still pending |
| Move unit tests | Done, #40331 |
| Move integration tests as directories | Tests moved, #40332. **The merge-queue shard paths in `reusable-py-integration.yml` are not updated** (see below) |
| Selector, smell guard, `select-tests` input, ADR | Done, #40333 |
| Fix assertion smells | First pass done, #40367; continues layer by layer |
| Smell check on every PR, tooling tests nightly | Done, #40332 |
| Conftest imports count for every test in scope; layer check on every Python change; conftest connector-import check | Done, #40259 (review follow-up) |
| `ci-pr.yml`: `fetch-depth: 2` and `select-tests: 'true'` for pull requests | **Not done.** Needs a maintainer to edit the workflow and approve the run-everything fallback |

The stack (#40331 → #40332 → #40333 → #40367) merges into `main` through
[#40259](https://github.com/open-metadata/OpenMetadata/pull/40259).

**Blocker before #40259 merges.** Shards 1 and 2 in `reusable-py-integration.yml` still name the old
directories: `tests/integration/{mysql,postgres,powerbi,sas,superset,alationsink,datalake,sources,sql_server,ssrs}`.
Those directories no longer exist, so shards 1 and 2 fail with "file or directory not found". Shard 3
`--ignore`s only the old paths, so it collects the moved suites (1,140 tests). The moved suites still
run once, but in the wrong shard. The shard lists need their new paths, and shard 3's `--ignore`s must
name the same new paths. With the lists below, the shards collect 103, 216 and 984 tests: 1,303, the
whole integration suite, with none run twice:

| Old path | New path(s) |
| --- | --- |
| `tests/integration/mysql` | `tests/integration/ingestion/source/database/mysql` |
| `tests/integration/postgres` | `tests/integration/ingestion/source/database/postgres` |
| `tests/integration/sas` | `tests/integration/ingestion/source/database/sas` |
| `tests/integration/datalake` | `tests/integration/ingestion/source/database/datalake` |
| `tests/integration/sql_server` | `tests/integration/ingestion/source/database/mssql` |
| `tests/integration/powerbi` | `tests/integration/ingestion/source/dashboard/powerbi` |
| `tests/integration/superset` | `tests/integration/ingestion/source/dashboard/superset` |
| `tests/integration/ssrs` | `tests/integration/ingestion/source/dashboard/ssrs` |
| `tests/integration/alationsink` | `tests/integration/ingestion/source/metadata/alationsink` |
| `tests/integration/sources` | `tests/integration/ingestion/source/database/exasol` and `tests/integration/ingestion/source/mlmodel/mlflow` |

`automations`, `data_quality`, `auto_classification` and `profiler` did not move. That edit is to a
workflow file, so a maintainer has to make or authorise it.

## Open questions

1. Who reviews and signs off the layer map (step 1 of the plan)?
2. The 42 misplaced, 70 ambiguous and 21 unclassified files: move them, accept them, or add ownership
   rules for them?
3. When do we revisit a runtime map? The ADR's trigger is "nightly regularly fails on changes selection
   passed". Should someone track that rate once `select-tests` is on?
