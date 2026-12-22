# CI components share one status gate that always runs

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial) · v2 2026-11-30 (the PR backend status runs its checks as steps) ·
  v3 2026-12-01 (the `ui-checkstyle` and `ui-coverage` aliases are removed)
- **Deciders:** Adrià Manero
- **Guard:** `.github/scripts/tests/test_ci_speed_status_gates.py`
- **Related:** PR #38801, ADR:2026-11-26-ui-ci-runs-from-the-event-entrypoints-behind-one-required-check,
  ADR:2026-11-11-python-ci-selects-workloads-by-event, ADR:2026-11-25-backend-checks-reports-native-stage-failures

## Context

`ci-pr.yml` and `ci-merge-queue.yml` report one required status per component: Python, UI and
backend. Each checked its results in its own way: Python with inline `jq` in both files, UI with
the `ci-status-gate` action, and backend with a bash `check()` copied into both files. The bash
version ignored a job that ran without being selected, and any dependency it had no line for. The
PR backend status also skipped itself when no backend work was selected, and a job skipped by `if`
reports success, even as a required check. The `backend-checks` job was copied word for word, and
tests ran once against each copy.

## Decision

- `.github/actions/ci-status-gate` is the only status gate. `py-tests-status`, `ui-tests-status`
  and `backend-checks-status`, in both entrypoints, call it with `toJSON(needs)` and an `expected`
  map that gives every dependency `success` or `skipped`, from the same planner output as that
  dependency's own `if`. The PR Python job runs its suites as steps, so it passes their outcomes
  in the same shape (`{"<id>": {"result": "<step outcome>"}}`).
- A status gate runs with `always()` and is filtered only by event, manual workload and draft
  state, never by planner output. On a non-draft PR all three report.
- No workflow writes its own result check.
- `.github/ci/required-checks.txt` lists the required names that both entrypoints report as
  top-level jobs. Renaming one changes that file, both workflows and the `merge-rules` ruleset
  together.
- A job that both entrypoints run is identical in both, apart from the keys each entrypoint owns,
  which the guard lists. Shared work lives in composite actions and is tested once.

## Consequences

One rule decides every component's status, and a failing gate names the job that broke it. A new
dependency of a gate fails until it has an expected result. The PR backend status costs one small
job on PRs with no backend change. `ui-checkstyle` and `ui-coverage` stay until the ruleset
requires `ui-tests-status`.

## Amendment: the PR backend status runs its checks as steps (2026-11-30)

On pull requests `backend-checks-status` runs the backend checks as steps of its own job, like
`py-tests-status` (ADR:2026-11-25-backend-checks-reports-native-stage-failures). Both pass their
step outcomes to the gate in the shape of `needs`. Each one checks out the whole repository only
when a planner output that covers all of its steps is true, `static` for Python and `java` for the
backend, and only the gate action otherwise.

`backend-checks` is no longer a required name. `.github/ci/required-checks.txt` lists
`backend-checks-status`, `py-tests-status`, `ui-checkstyle`, `ui-coverage` and `ui-tests-status`.
The PR backend job and the merge-queue backend jobs no longer share a job definition. They share
the composite actions instead, and the guard checks that both run the same ones.

`validate-config` runs the JSON/YAML check, the CI rule checks and the quickstart compose check as
steps of one job in both entrypoints. It stays outside every status gate. It is not a Python, UI or
backend check, the ruleset does not require it, and feeding it into `backend-checks-status` would
make a JSON-only change fail the backend status. Making it required would be a new decision with
its own status name.

## Amendment: the UI aliases are removed (2026-12-01)

The `merge-rules` ruleset requires `ui-tests-status`, so the `ui-checkstyle` and `ui-coverage`
aliases are deleted from both entrypoints. `.github/ci/required-checks.txt` lists
`backend-checks-status`, `py-tests-status` and `ui-tests-status`. See
ADR:2026-11-26-ui-ci-runs-from-the-event-entrypoints-behind-one-required-check.
