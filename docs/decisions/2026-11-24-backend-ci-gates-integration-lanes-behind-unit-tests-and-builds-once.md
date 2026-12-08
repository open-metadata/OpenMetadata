# Backend CI gates integration-test lanes behind unit tests and builds once

- **Status:** Accepted
- **Revisions:** v1 2026-11-24 (initial) · v2 2026-11-25 (check names and stage reporting) · v3 2026-11-26 (merge-queue triggers) · v4 2026-11-26 (smoke image and dispatch) · v5 2026-11-27 (nightly runs every setup) · v6 2026-11-30 (the PR smoke test builds its own image) · v7 2026-12-02 (Java Sonar removed) · v8 2026-12-03 (lanes run offline) · v9 2026-12-08 (lane membership is a tag)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `test_unified_backend_workflow_builds_it_runtime_once_and_gates_on_unit_tests` in `.github/scripts/tests/test_ci_speed_java_and_cache.py`; `test_one_nightly_schedule_runs_java_without_waiting_for_python` in `.github/scripts/tests/test_ci_speed_workload_plan.py`
- **Related:** PR #38624, ADR:2026-10-19-the-redis-cache-lane-gates-the-merge-queue, ADR:2026-11-24-ci-caches-live-in-ghcr-with-actions-cache-fallback

## Context
Previously, backend CI was split across five separate workflows (`java-checkstyle.yml`, `openmetadata-service-unit-tests.yml`, `maven-sonar-build.yml`, and three standalone Java integration-test workflows). Every backend merge-queue entry compiled the identical `:openmetadata-integration-tests` reactor three separate times and immediately launched all 14 integration-test lanes (~355 runner-minutes) even when formatting or unit tests failed.

## Decision
All Java/Maven backend checks run inside the single `Backend CI` workflow (`.github/workflows/openmetadata-service-unit-tests.yml`) in two stages:

1. **Stage 1 (parallel):** fail-fast Java Checkstyle → `openmetadata-service` unit tests (`openmetadata-service-unit-tests`), `k8s_operator-unit-tests`, `docker-image-smoke-test`, `maven-sonarcloud-ci` (main/nightly/dispatch only), and a single `integration-test-build` job (merge queue/main/dispatch only) that builds and uploads `java-it-build-<run_id>` once.
2. **Stage 2 (parallel, merge queue/main/dispatch only):** all three DB/search profiles (`it-mysql-elasticsearch`, `it-postgres-opensearch`, `it-postgres-elasticsearch-redis` via `.github/workflows/reusable-java-integration-lanes.yml`) reuse that one `java-it-build-<run_id>` artifact and run only when `openmetadata-service-unit-tests` has succeeded or was legitimately skipped (using `!cancelled()` so GitHub's implicit `success()` does not skip Stage 2 on IT-only path changes such as `docker/rdf-store/**`).
3. **Required checks:** the top-level rollup jobs keep the existing required check names (`openmetadata-service-unit-tests`, `integration-tests-mysql-elasticsearch`, `integration-tests-postgres-opensearch`, `integration-tests-postgres-elasticsearch-redis`) so `merge-rules` and `merge_queue_dequeue.py` stay compatible.

## Consequences
Broken merge-queue entries fail fast in Stage 1 without burning ~355 runner-minutes of integration-test lanes, and passing entries avoid two duplicate Maven reactor builds and three duplicate path-filter runners. Passing backend merge-queue entries trade ~20–25 minutes of extra wall-clock latency (Stage 2 waits for Stage 1 unit tests) for that fail-fast compute savings. Any new Stage 2 IT job added to `Backend CI` must include `!cancelled() && needs.changes.result == 'success'` and check `needs.openmetadata-service-unit-tests.result` for both `success` and `skipped`.

## Amendment: check names and stage reporting (2026-11-25)

ADR:2026-11-25-backend-checks-reports-native-stage-failures renames the combined Java job to
`backend-checks`, removes the compatibility placeholder, and makes stage failures visible directly.
References above to the service unit-test job now mean `backend-checks`; the integration-test gates
still accept only success or a legitimate skip. The new record defines the required-check cutover.

## Amendment: merge-queue triggers (2026-11-26)

`ci-merge-queue.yml` runs on `merge_group` and `workflow_dispatch`. The merge-group run already
validates the merge candidate, so a push to `main` does not repeat those checks. Java jobs restore
the Maven cache. `ci-builder-images.yml` refreshes the GHCR Maven cache on relevant pushes and its
daily schedule under ADR:2026-11-24-ci-caches-live-in-ghcr-with-actions-cache-fallback.

## Amendment: smoke image and dispatch (2026-11-26)

Docker smoke tests use the run's revision-checked `ci-backend-image` artifact. When Python or
Airflow tests also need the server image, they share the same build. The Fuseki Kubernetes example
receives YAML validation. Java RDF integration tests use their own pinned image and run when the
Java integration paths change.

Manual merge-queue runs default to `all` and can select an individual workload. The manual
data access request suite runs only on `main`.

## Amendment: nightly runs every setup (2026-11-27)

`ci-nightly.yml` runs all three integration-test setups from its single integration-test build:
MySQL + Elasticsearch on the oldest supported MySQL, and PostgreSQL + OpenSearch and PostgreSQL +
Elasticsearch + Redis with the same inputs as the merge queue. Pushes to `main` no longer run
integration tests, and the merge queue runs them only when Java paths change, so the nightly is
the daily run of every setup on `main`. It also covers a merge that bypasses the queue. A failed
setup fails the nightly status and its alert.

## Amendment: the PR smoke test builds its own image (2026-11-30)

On pull requests the Docker smoke test is a step of `backend-checks-status`. It tests the image that
the same job builds from its own checkout with the `build-backend-image` composite, so it needs no
artifact and no separate build job. The rule in the smoke image and dispatch amendment, that smoke
tests use the run's shared `ci-backend-image` artifact, now applies to the merge queue and the
nightly. Integration-test gating in the merge queue does not change.

## Amendment: Java Sonar removed (2026-12-02)

`maven-sonarcloud-ci` is no longer part of Stage 1 or of any workflow
(ADR:2026-12-02-java-sonar-analysis-no-longer-runs-in-ci).

## Amendment: lanes run offline (2026-12-03)

The build job's artifact now carries the whole Maven repository the lanes need, checked offline
for every database profile before upload, and the lanes no longer restore the Maven cache: they
run Maven `--offline` from the artifact alone
(ADR:2026-12-03-integration-test-lanes-run-offline-from-a-verified-bundle). The build job is the
only integration-test job that reaches a Maven repository.

## Amendment: lane membership is a tag (2026-12-08)

Which lane an integration test runs in is read from its class-level JUnit tag, not from class lists
in the IT pom (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane). The
`global-state` lane runs the classes tagged `serial`; the concurrent lanes exclude that tag and the
benchmark, scale and load tags. The merge queue runs every lane; no lane runs those tags, because
benchmarks never gate a merge and run on demand. The lane names and jobs do not change.
