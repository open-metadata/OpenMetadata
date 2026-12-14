---
description: Python ingestion — pytest style, connector-specific-file rule, model_str(), formatting
paths: "ingestion/{src,tests}/**/*.py"
---

# Python ingestion conventions

Applies to `ingestion/src/**/*.py` and `ingestion/tests/**/*.py`. For building/reviewing a connector, load the `connector-standards`
skill and use `connector-building` / `connector-review`. Compliant reference:
`ingestion/src/metadata/ingestion/source/database/redshift/connection.py`.

## Test style

- **Use pytest, not unittest** — plain `assert` statements, pytest fixtures for setup (not
  `setUp`/`tearDown`). Use `unittest.mock` (MagicMock, patch) for mocking. Test classes do **not**
  inherit `TestCase`; use plain classes prefixed `Test`.
  - `assert x == y` (not `self.assertEqual`), `assert x is None` (not `assertIsNone`),
    `assert "text" in string` (not `assertIn`).

## Where a test goes

A test lives under the package it tests: `tests/<unit|integration>/<package as path>/`. Examples:
`tests/unit/ingestion/source/database/mysql/` for the MySQL connector and `tests/unit/profiler/` for the
profiler (ADR:2026-12-10-python-tests-live-under-their-owning-package-and-prs-run-what-a-change-can-break).
Find a file's place with `python ingestion/scripts/python_test_inventory.py --csv /tmp/inv.csv` and read
its `expected_dir`. Keep fixtures and data next to the tests that read them. Use `make python_affected`
to list the tests your change can break and the command that runs them.

Assert observable outcomes. `make check_assertion_smells` (run by the `python-unit` CI step on every PR) fails when a test file gains a
test with no assertion, only `assert_called*` checks, only existence checks (`is not None`, truthiness,
`isinstance`), or 3+ `patch("metadata.…")` targets, against `ingestion/tests/assertion-smells-baseline.json`.

## Connector guidelines

- **Keep connector-specific logic in connector-specific files**, not in generic/shared files like
  `builders.py`. E.g. Redshift IAM auth belongs in
  `ingestion/src/metadata/ingestion/source/database/redshift/connection.py`, not in
  `ingestion/src/metadata/ingestion/connections/builders.py`. This keeps generic utilities from
  accreting connector edge cases.
- **Use `model_str()` for Pydantic RootModel → string** — schema types like `ColumnName`, `EntityName`,
  `FullyQualifiedEntityName`, `UUID` are `RootModel[str]` subclasses where `str()` yields
  `"root='value'"`, not the raw value. Use `model_str()` from `metadata.ingestion.ometa.utils` instead
  of manual `hasattr(x, "root")` / `str(x.root)`.

## Formatting & checks (from `ingestion/`, venv active)

```bash
make py_format          # ruff lint-fix + format (this is ruff, not black/isort/pycln)
make py_format_check    # verify lint + format (matches CI)
make static-checks      # basedpyright type checking
make unit_ingestion_dev_env   # unit tests
```
