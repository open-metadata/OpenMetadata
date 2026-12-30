# Java integration lanes are out of the merge queue until they fit their time limit

- **Status:** Superseded by ADR:2026-12-22-java-integration-lanes-gate-the-merge-queue-again
- **Revisions:** v1 2026-12-10 (initial) · v2 2026-12-22 (superseded)
- **Deciders:** Adrià Manero
- **Guard:** `test_workloads_selected_for_event` and `test_changed_paths_select_expected_workloads`
  in `.github/scripts/tests/test_ci_speed_workload_plan.py` (a merge group never selects `java-it`
  or `java-it-redis`; a `java` or `all` dispatch still does)
- **Related:** #39679; suspends the merge-queue half of
  ADR:2026-11-24-backend-ci-gates-integration-lanes-behind-unit-tests-and-builds-once and
  ADR:2026-10-19-the-redis-cache-lane-gates-the-merge-queue while it is in force

## Context
Each integration lane runs its tests under a 65-minute limit
(`reusable-java-integration-lanes.yml`). The `parallel` lane now runs past it: about 40 minutes of
concurrent classes, then a tail of `@Isolated` and GLOBAL-lock classes that run one at a time.
When the limit is hit the lane is killed, the run reports no test results, and
`backend-checks-status` fails. Every merge group that selects the Java integration lanes is then
ejected, whatever it changed, so ingestion and UI changes queued behind it cannot merge either.

## Decision
- `scripts/ci_plan.py` never selects `java-it` or `java-it-redis` for a `merge_group` event. The
  `integration-test-build` and `it-*` jobs of `ci-merge-queue.yml` are skipped, and
  `backend-checks-status` expects them skipped. It still requires checkstyle, the service unit
  tests, the Kubernetes operator tests and the image smoke test when they are selected.
- `ci-nightly.yml` keeps running every lane on every setup, unchanged.
- A manual dispatch of `ci-merge-queue.yml` with `workload: java` or `all` still runs the lanes,
  so a branch can be checked against them before it merges.
- The workflows, the `java-integration` path filter and the lanes stay as they are. The previous
  `java_it` condition, the merge-group test expectations and the `REVIEW.md` paragraph are kept
  commented out next to their replacements, so the gate comes back by uncommenting them.

## Consequences
A merge can break an integration test and the first signal is the next nightly run. Authors and
reviewers of backend changes run the affected integration tests locally or through a `java`
dispatch before merging. Turn the gate back on once every lane finishes within its limit with
margin on the nightly runs; #39679 tracks that work. To do it:
- `scripts/ci_plan.py`: uncomment the previous `java_it` line and delete the current one;
- `test_ci_speed_workload_plan.py`: uncomment every `# "java-it"`, `# "java-it-redis"` and
  `# {...}` line, and delete the line that follows each commented set;
- `REVIEW.md`: uncomment the paragraph and delete the one after it;
- `.github/pull_request_template.md`: delete the three-line note that cites this record;
- set this record's Status to the record that turns the gate back on.
