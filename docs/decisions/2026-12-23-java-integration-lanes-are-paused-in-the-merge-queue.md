# Java integration lanes are paused in the merge queue

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Sonika Shah
- **Guard:** `test_workloads_selected_for_event` and `test_changed_paths_select_expected_workloads`
  in `.github/scripts/tests/test_ci_speed_workload_plan.py` (a merge group never selects `java-it`)
- **Related:** #41519, #41553, ADR:2026-12-22-java-integration-lanes-gate-the-merge-queue-again

## Context
ADR:2026-12-22-java-integration-lanes-gate-the-merge-queue-again put the lanes back in the merge
queue. On 23 Dec integration test failures failed `backend-checks-status` for several groups in a
row, and changes queued behind them could not merge. The fixes are in progress in #41553.

## Decision
- `scripts/ci_plan.py` does not select `java-it` for a `merge_group` event. `backend-checks-status`
  then expects the lanes to be skipped.
- Checkstyle, the Java unit tests and every other merge queue check are unchanged. `ci-nightly.yml`
  and a `java` or `all` dispatch still run the lanes.
- This is temporary: the lanes go back once #41553 is merged and a `java` dispatch on `main` passes.

## Consequences
The queue moves again, but a merge that breaks an integration test reaches `main` and is seen first
in the nightly. Until the lanes are back, run the affected ones before merging a backend change:
`make java_affected_run`.
