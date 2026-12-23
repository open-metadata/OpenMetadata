# Java integration lanes gate the merge queue again

- **Status:** Superseded by ADR:2026-12-23-java-integration-lanes-are-paused-in-the-merge-queue
- **Revisions:** v1 2026-12-22 (initial) · v2 2026-12-23 (superseded while the lanes are paused)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `test_workloads_selected_for_event` and `test_changed_paths_select_expected_workloads`
  in `.github/scripts/tests/test_ci_speed_workload_plan.py` (a merge group that touches the
  `java-integration` paths selects `java-it`)
- **Related:** #39679, ADR:2026-12-10-java-integration-lanes-are-out-of-the-merge-queue-until-they-fit-their-limit,
  ADR:2026-11-24-backend-ci-gates-integration-lanes-behind-unit-tests-and-builds-once,
  ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings

## Context
ADR:2026-12-10-java-integration-lanes-are-out-of-the-merge-queue-until-they-fit-their-limit
took the lanes out of the merge queue because the `parallel` lane ran past its 65-minute limit. The
planned shards fixed that: in the nightly of 23 Dec 2026 the slowest of 26 lanes took 24 minutes.

While the lanes were out, `backend-checks-status` expected them to be skipped and reported success.
The nightly was the first run of the integration tests on a merged change. On 22 Dec, merges that
followed the last green Java run broke tests in 8 of the 26 lanes, in classes their authors had not
run.

## Decision
- `scripts/ci_plan.py` selects `java-it` for a `merge_group` event when the `java-integration` paths
  match, and for a `java` or `all` dispatch as before. `backend-checks-status` then requires both
  integration profiles to succeed.
- PR checks still run no integration tests. `ci-nightly.yml` still runs every lane.

## Consequences
A merge that breaks an integration test is ejected instead of reaching `main`. The cost is up to 26
runners for each merge group that touches the Java paths, and the queue builds up to 5 groups at
once. A flaky integration test now ejects unrelated changes, so it is fixed or disabled with an
issue (`.claude/rules/java-tests.md`, I18) when it is found, not left for the nightly. If the lanes
stop fitting their limit, rebalance the shards or raise the runner cap before taking them out again.
