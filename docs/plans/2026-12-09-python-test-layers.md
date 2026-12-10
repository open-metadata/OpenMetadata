# Python test layers and affected-test selection

- **Status:** Draft, awaiting review (reviewer: _to be named_)
- **Tracks:** Collate issue #8875 (test reorganization and selection). CI rollout is #8046; connector CLI E2E is #5961
- **Evidence revisions:** OpenMetadata `d37f1415276` (plus this change), Collate `c4c3becae9`
- **Reproduce:** `env/bin/python ingestion/scripts/python_test_inventory.py --csv inventory.csv`; for Collate
  add `--tests <collate>/ingestion-extension/tests --source <collate>/ingestion-extension/src/metadata`

This is the cross-connector assessment that #8875 requires before any change to shared fixtures or test
selection. It records the layer map, which tests and consumers each layer affects in both editions,
the shared mechanisms the work reuses, and the exceptions.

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
- Two sibling packages in one layer make a test **ambiguous**, unless it already sits in one sibling's directory.
  In that case the others are recorded in `also`.

## Target layout

A test's directory mirrors its owner under the suite root: `tests/unit/<owner as path>/` and
`tests/integration/<owner as path>/`. Examples: `tests/unit/ingestion/source/database/mysql/`,
`tests/unit/profiler/`, `tests/integration/ingestion/ometa/`. Below the owner directory, the layout is free.
"Where does this test go" then has one mechanical answer, and selection can map a changed source file to its
tests by path.

## Inventory

Files per layer group, then test functions with each assertion smell. `no_assertion`: no assert, `raises`
or delegated check. `mock_only`: only `assert_called*`-style checks. `weak_only`: only truthiness,
`is not None` and `isinstance`, judged on the asserted expression, so `assert not flag` and `assertTrue(flag)` are
weak while `assertTrue(a == b)` is not. `heavy_mock`: 3+ `patch("metadata.…")` targets.
The smells are a review queue, not a verdict.

### OpenMetadata (1,096 files, 14,476 tests)

| Layer | Files | Placed | Misplaced | Tests | no_assertion | mock_only | weak_only | heavy_mock |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Entrypoints | 91 | 53 | 38 | 847 | 15 | 39 | 15 | 1 |
| Connectors | 597 | 0 | 597 | 8,575 | 41 | 172 | 146 | 57 |
| Framework | 156 | 64 | 92 | 2,127 | 10 | 15 | 54 | 20 |
| Entity resolution | 1 | 0 | 1 | 15 | 0 | 0 | 1 | 0 |
| Primitives | 132 | 30 | 102 | 1,404 | 26 | 8 | 39 | 1 |
| Generated | 10 | 0 | 10 | 106 | 11 | 0 | 34 | 0 |
| Ambiguous | 85 | — | — | 1,247 | 4 | 8 | 15 | 8 |
| Unclassified | 24 | — | — | 155 | 0 | 0 | 6 | 0 |

Most of the misplacement is connector tests split across `unit/topology/` (241 files) and `unit/source/` (175),
plus connector integration directories at the suite root (`integration/mysql`, `integration/trino`, …). These
are moves only.

### Collate ingestion-extension (188 files, 2,763 tests)

| Layer | Files | Placed | Misplaced | Tests | no_assertion | mock_only | weak_only | heavy_mock |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Entrypoints | 57 | 50 | 7 | 851 | 4 | 18 | 46 | 7 |
| Connectors | 89 | 18 | 71 | 1,487 | 9 | 36 | 28 | 16 |
| Framework | 20 | 19 | 1 | 156 | 1 | 4 | 5 | 0 |
| Primitives | 6 | 0 | 6 | 41 | 0 | 2 | 2 | 0 |
| Generated | 4 | 0 | 4 | 131 | 1 | 7 | 0 | 0 |
| Ambiguous | 7 | — | — | 71 | 0 | 0 | 1 | 0 |
| Unclassified | 5 | — | — | 26 | 0 | 0 | 1 | 0 |

## Consumers affected

| Edition | Consumer | How a layer change reaches it |
| --- | --- | --- |
| OpenMetadata | `ci-pr.yml` → `.github/actions/python-unit` (unit suite, highest Python) | runs `nox -s unit-tests` over `tests/unit/`; selection would pass paths in place of the full testpath |
| OpenMetadata | `ci-merge-queue.yml`, `reusable-py-integration.yml` (integration suite) | same, over `tests/integration/` |
| OpenMetadata | `ci-nightly.yml` (full matrix) | unchanged: always full, the backstop for selection misses |
| OpenMetadata | `.github/actions/python-unit` tooling step | runs `ingestion/tests/tooling` (this inventory's tests), only from `ci-nightly.yml`; `ci-pr.yml` does not set `run-tooling-tests` |
| Collate | `py-tests.yaml`, `py-tests-shared.yaml`, `py-tests-openmetadata.yaml`, `py-tests-postgres.yaml` | paths-filter today. Collate overlays the `metadata` namespace, so **any OpenMetadata layer change can reach Collate tests**: an OpenMetadata submodule bump has to be treated as a change to the OpenMetadata files it moves |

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
| Generated-owned tests (10 OpenMetadata, 4 Collate) | They test model behavior, or get everything from fixtures | Placed by review; a `generated` change runs everything anyway |
| Cross-connector tests (ambiguous: `integration/tags/test_*_stages.py`, `unit/entity_resolution/test_resolver.py`, …) | They exercise several connectors on purpose | Stay where they are, listed as ambiguous; selection will run them for any of their connectors |
| Repo-tooling tests in `tests/unit` (`test_check_ruff_suppressions.py`, `test_import_layers.py`, image guards, …) | They test the repository, not a layer | Move to `ingestion/tests/tooling` |
| `integration/sql_server` | The connector package is `mssql` | Moves under `ingestion/source/database/mssql` |
| Collate-only packages (`collate`, `policy_agent`, `reverse_ingestion`, and others) | Not in the OpenMetadata layer contract, so their tests are attributed to whatever OpenMetadata layer they import | Collate adds these packages to its own layers contract before Collate selection, an edition-specific gap |

## Order of work

1. Review and approve this map (named reviewer above).
2. Move OpenMetadata unit tests one layer per PR (primitives, framework, connectors, entrypoints). Each PR shows the
   collected test count is unchanged (`pytest --collect-only -q`).
3. The same for integration tests.
4. Fix the assertion smells layer by layer, guarded so the fixed classes stay at zero.
5. Selector and the Collate adapter, then the CI wiring. CI wiring needs separate approval of fallback and
   required-check behavior with #8046.
