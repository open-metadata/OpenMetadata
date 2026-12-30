# Java Sonar analysis no longer runs in CI

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** Pere Miquel Brull, Adrià Manero
- **Guard:** `test_java_sonar_no_longer_runs_in_ci` in `.github/scripts/tests/test_ci_speed_nightly.py`
- **Related:** ADR:2026-11-11-python-ci-selects-workloads-by-event; ADR:2026-11-24-backend-ci-gates-integration-lanes-behind-unit-tests-and-builds-once

## Context
The nightly's `maven-sonarcloud-ci` job built the Java reactor and published static analysis to
SonarCloud. It failed every night with `Not authorized` because its `SONAR_TOKEN` had expired, and
nobody had noticed, because nobody read its results. Keeping it working had cost more time in
configuration than it returned in use.

## Decision
- No CI workflow runs Java Sonar analysis. The `maven-sonarcloud-ci` job and the
  `.github/actions/java-sonar` composite are removed, and `nightly_summary.py` no longer lists the
  job, so the nightly gate and its Slack alerts do not wait for or report it.
- With the Java Sonar job gone, every nightly alert mentions the owning team's on-duty group. The
  per-job opt-out that existed only for this job is removed.
- The `static-code-analysis` Maven profile stays: it is how JaCoCo coverage is measured locally.
- The Python and Airflow Sonar upload (`sonar-cloud-coverage-upload`) and the UI Sonar nightly are
  not changed by this record.

## Consequences
Java coverage and static analysis are no longer tracked over time. To bring tracking back, add it
as a check that a pull request has to pass, with a coverage threshold that blocks new code below
it, rather than as a nightly report.
