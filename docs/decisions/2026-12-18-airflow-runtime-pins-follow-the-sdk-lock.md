# The OSS Airflow runtime uses SDK-owned shared dependency pins

- **Status:** Proposed
- **Revisions:** v1 2026-12-18 (initial) · v2 2026-12-21 (shared test inputs)
- **Deciders:** OpenMetadata Python maintainers
- **Guard:** `make validate_apis` and `ingestion/tests/tooling/test_airflow_runtime.py`
- **Related:** ADR:openmetadata-collate/2026-12-14-collate-runtime-pins-follow-the-sdk-lock, https://github.com/open-metadata/OpenMetadata/pull/40978

## Context

The managed APIs import the SDK at runtime. The dependency scan inventories a
shared environment with the SDK's `all` extra and the managed APIs. The Airflow API
test environment selects a different set of SDK extras and test tools.

## Decision

- Use applicable versions and archive hashes from the full SDK lock for shared
  dependencies. Record the remaining pins in
  `openmetadata-airflow-apis/runtime-constraints.txt`.
- Use pinned uv to resolve the SDK wheel with `[all]` and the managed API wheel
  together. Validate the selected versions and archive hashes against their
  owners before installing the pair with hash checks in one environment.
- Restrict pin changes to an explicit `make refresh_apis_pins` followed by
  review. This runtime uses the SDK's setuptools pin for isolated builds. The SDK
  and managed APIs retain their published requirements and separate test locks.

## Consequences

Compatible SDK pin changes flow into the runtime automatically. A new
Airflow-only dependency needs a pin refresh. An incompatible SDK pin or an
archive outside the approved hash set stops installation. The existing
shared-environment caller can install additional packages afterward.

## Amendment (v2, 2026-12-21)

Airflow API tests now use the same pin sources with the managed API test group.
`make refresh_apis_pins` covers both selections. The separate Airflow test lock is removed.
