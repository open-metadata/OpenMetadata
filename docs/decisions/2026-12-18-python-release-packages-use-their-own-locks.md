# Python release packages use the SDK lock for builds

- **Status:** Proposed
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata release maintainers
- **Guard:** `make release_python_packages` and `ingestion/tests/tooling/test_python_release.py`
- **Related:** ADR:2026-11-02-python-artifact-stamping-preserves-locked-selections, https://github.com/open-metadata/OpenMetadata/pull/40978

## Context

An isolated PEP 517 build can select its own build dependencies even when the development
environment is locked. The SDK and managed Airflow APIs have independent dependency inputs.

## Decision

- Build both packages with the repository-pinned uv frontend and hash-checked PEP 517 isolation.
  Export build constraints from the `release-build` group in `ingestion/uv.lock`.
- Build the SDK wheel once and validate it with `[all]` on each supported Python minor. Validate
  the two release wheels together through the SDK-owned Airflow runtime composition described
  in ADR:2026-12-18-airflow-runtime-pins-follow-the-sdk-lock. Airflow validation uses
  `ingestion/uv.lock` and `openmetadata-airflow-apis/runtime-constraints.txt`. The source-install
  check installs the SDK sdist separately and uses the release SDK wheel alongside the managed
  API sdist.
- Use Twine from the SDK lock to check both wheels and both source distributions before either
  upload.

## Consequences

Build and validation inputs are pinned while the published runtime requirements, extras, and
version stamping keep their existing contracts. The release runs a fresh SDK install for each
supported Python minor and a separate managed API install.
