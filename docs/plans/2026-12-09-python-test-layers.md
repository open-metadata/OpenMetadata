# Python test layers and affected-test selection

- **Status:** Draft, awaiting review (reviewer: _to be named_)
- **Scope:** OpenMetadata ingestion tests. Python CI environments and the connector CLI E2E v2 migration are
  tracked separately
- **Evidence revision:** `f072d648fa5` (plus this change)
- **Reproduce:** `env/bin/python ingestion/scripts/python_test_inventory.py --csv inventory.csv`

This is the cross-connector assessment to complete before any change to shared fixtures or test selection.
It records the layer map, which tests and consumers each layer affects, the shared mechanisms the work
reuses, and the exceptions.

## Layer map

The layers are the ones `ingestion/.importlinter` already enforces (`make check_import_layers`). The
inventory gives each test file an **owner**: the most specific package in the highest layer the file
imports. Tests import lower layers (generated models, utils) only as fixtures.

| Layer | Packages | Owner granularity |
| --- | --- | --- |
| Entrypoints | `workflow`, `cli`, `automations`, `applications`, `sdk` | package |
| Connectors | `ingestion.source` | connector (`ingestion.source.database.mysql`); a shared module owns at type level (`ingestion.source.database`) |
| Framework | `profiler`, `data_quality`, `sampler`, `pii`, `readers`, `parsers`, `great_expectations`, `ingestion.{api,lineage,sink,stage,bulksink,processor,progress}` | package |
| Entity resolution | `entity_resolution` | package |
| Primitives | `ingestion.{ometa,connections,diagnostics}`, `core`, `clients`, `config`, `utils`, `antlr`, `models`, `mixins`, `timer`, `domain` | package |
| Generated | `generated` | never a sensible owner; see exceptions |

Rules that keep ownership honest (each has a test in `ingestion/tests/tooling/test_python_test_inventory.py`):

- An entrypoint import does not own a test that also names a connector. Connector integration tests drive the
  connector through `MetadataWorkflow` (`integration/mysql`), unless the test already sits in the entrypoint's
  directory (`unit/workflow`).
- A directory that names a connector counts as importing it. Connector directory names are unique across the
  109 connectors.
- A directory that names a layer owns a test whose imports are all lower. This covers tests that get their client
  from a fixture and import only models (`integration/ometa`). Only the outermost directory below the suite
  (or below the legacy `metadata/` directory) counts, so a nested `data_quality/source/` is not `ingestion.source`.
- A root module of `ingestion.source` (`sqa_types`, `models`, `connections`) is a fixture for other layers. It owns
  a test only when the test imports nothing else but generated models.
- A test already in the directory of a package it imports (from the suite root, or the legacy `metadata/`
  directory) stays with that package, even when it also imports a higher layer (`unit/bulksink` driving a workflow).
- Two sibling packages in one layer make a test **ambiguous**, unless it already sits in one sibling's directory.
  In that case the others are recorded in `also`.

## Target layout

A test's directory mirrors its owner under the suite root: `tests/unit/<owner as path>/` and
`tests/integration/<owner as path>/`. Examples: `tests/unit/ingestion/source/database/mysql/`,
`tests/unit/profiler/`, `tests/integration/ingestion/ometa/`. Below the owner directory, the layout is free.
"Where does this test go" then has one mechanical answer, and selection can map a changed source file to its
tests by path.

Integration suites are end-to-end and organised by directory, so they move only as whole directories:
- a directory named after a connector goes to that connector's path (`sql_server` counts as `mssql`);
- a top-level directory named after a connector type goes to `ingestion/source/<type>`;
- a directory named after a layer package goes to that package's path;
- a directory whose tests share one owner goes to that owner.

A suite whose tests have mixed owners (`auto_classification`, `orm_profiler`, `tags`, `test_suite`) stays
whole where it is.

## Inventory

Files per layer group, then test functions with each assertion smell. `no_assertion`: no assert, `raises`
or delegated check. `mock_only`: only `assert_called*`-style checks. `weak_only`: only truthiness,
`is not None` and `isinstance`, judged on the asserted expression, so `assert not flag` and `assertTrue(flag)` are
weak while `assertTrue(a == b)` is not. `heavy_mock`: 3+ `patch("metadata.…")` targets.
The smells are a review queue, not a verdict.

1,096 files, 14,476 tests:

| Layer | Files | Placed | Misplaced | Tests | no_assertion | mock_only | weak_only | heavy_mock |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Entrypoints | 84 | 53 | 31 | 814 | 14 | 38 | 15 | 1 |
| Connectors | 582 | 0 | 582 | 8,400 | 37 | 168 | 139 | 52 |
| Framework | 162 | 71 | 91 | 2,110 | 11 | 19 | 54 | 25 |
| Entity resolution | 2 | 1 | 1 | 82 | 0 | 0 | 1 | 0 |
| Primitives | 145 | 36 | 109 | 1,562 | 28 | 8 | 43 | 1 |
| Generated | 10 | 0 | 10 | 106 | 11 | 0 | 34 | 0 |
| Ambiguous | 87 | — | — | 1,247 | 6 | 9 | 18 | 8 |
| Unclassified | 24 | — | — | 155 | 0 | 0 | 6 | 0 |

Most of the misplacement is connector tests split across `unit/topology/` (241 files) and `unit/source/` (175),
plus connector integration directories at the suite root (`integration/mysql`, `integration/trino`, …). These
are moves only.

## Consumers affected

| Consumer | How a layer change reaches it |
| --- | --- |
| `ci-pr.yml` → `.github/actions/python-unit` (unit suite, highest Python) | runs `nox -s unit-tests` over `tests/unit/`; selection would pass paths in place of the full testpath |
| `ci-merge-queue.yml`, `reusable-py-integration.yml` (integration suite) | same, over `tests/integration/` |
| `ci-nightly.yml` (full matrix) | unchanged: always full, the backstop for selection misses |
| `.github/actions/python-unit` tooling step | runs `ingestion/tests/tooling` (this inventory's tests), only from `ci-nightly.yml`; `ci-pr.yml` does not set `run-tooling-tests` |

Downstream distributions that overlay the `metadata` namespace consume these layers too, so a change to a lower
layer can break their tests even when every OpenMetadata test passes. They keep running their own full suites.

## Shared mechanisms to reuse

- `ingestion/.importlinter` is the only source of layers. Selection reads it at runtime, never a copy.
- Connector directory names (`src/metadata/ingestion/source/<type>/<name>`), already unique.
- `ingestion/tests/unit/conftest.py`, `ingestion/tests/integration/conftest.py` and `src/_openmetadata_testutils`
  (factories, helpers, the pytest plugin) are the shared fixture homes. Per-directory conftests (47, mostly
  per connector under `integration/`) move with their directory, never up.
- Data directories (`data/`, `resources/`, `fixtures/`) move with the tests that read them.
- The Java selection precedent (`.github/java-tests/impact-map.json`: areas own sources and test patterns, a change
  only adds tests) and the browser-test precedent (a full run on main as the backstop,
  ADR:2026-11-25-browser-tests-are-selected-before-main-and-run-in-full-on-main).

## Exceptions

| Exception | Why | Handling |
| --- | --- | --- |
| `metadata.ingestion.models` is unlayered | It sits below `generated` but is framework-level (see `test_import_layers.py`) | Its tests own by their other imports; a change there runs everything |
| `ignore_imports` (58 upward edges, e.g. `utils.datalake → ingestion.source.database.column_helpers`) | Recorded design debt | Selection will treat each edge as making the importer depend on the target |
| Generated-owned tests (10) | They test model behavior, or get everything from fixtures | Placed by review; a `generated` change runs everything anyway |
| Cross-connector tests (ambiguous: `integration/tags/test_*_stages.py`, `unit/entity_resolution/test_resolver.py`, …) | They exercise several connectors on purpose | Stay where they are, listed as ambiguous; selection will run them for any of their connectors |
| Repo-tooling tests in `tests/unit` (`test_check_ruff_suppressions.py`, `test_import_layers.py`, image guards, …) | They test the repository, not a layer | Move to `ingestion/tests/tooling` |
| `integration/sql_server` | The connector package is `mssql` | Moves under `ingestion/source/database/mssql` |

## Order of work

1. Review and approve this map (named reviewer above).
2. ✅ Move unit tests (#40331): 19,013 tests, identical pass/fail before and after.
3. ✅ Move integration tests as directories (#40332): identical collection; the merge-queue shard paths in
   `reusable-py-integration.yml` need the matching update.
4. ✅ Selector (`make python_affected`), assertion-smell guard (`make check_assertion_smells`,
   `ingestion/tests/assertion-smells-baseline.json`) and the `select-tests` input of
   `.github/actions/python-unit`. Recorded in
   ADR:2026-12-10-python-tests-live-under-their-owning-package-and-prs-run-what-a-change-can-break.
5. Fix the assertion smells layer by layer; the baseline only shrinks.
6. CI wiring: `ci-pr.yml` checks out depth 2 and turns on `select-tests` for pull requests. Workflow files
   need a maintainer's change and approval of the run-everything fallback.
