# Java IT shard counts end the run earliest within a runner cap, from nightly-refreshed class timings

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial); v2 2026-12-20 (the plan warns about classes over 300 s); v3 2026-12-20 (the serial pool's shards are named `serial-N`); v4 2026-12-20 (a run uses at most `max_run_shards` runners, 26; the checked-in model and seeds always apply); v5 2026-12-20 (each next shard goes to the bottleneck pool; the 15-minute budget only warns); v6 2026-12-21 (no time budget at all; the cap lives alone in a file code owners protect; an `rdf` shard runs its serial classes first); v7 2026-12-21 (the run pins one timings artifact for both profiles, so the cap holds exactly)
- **Deciders:** Platform
- **Guard:** `.github/scripts/tests/test_select_java_it_shard.py`,
  `.github/scripts/tests/test_refresh_java_it_timings.py`, and
  `org.openmetadata.it.util.ShardClassOrdererTest`
- **Related:** ADR:2026-12-19-java-it-consolidates-to-two-profiles-with-measured-time-sharding,
  #39679

## Context
ADR:2026-12-19-java-it-consolidates-to-two-profiles-with-measured-time-sharding fixed each pool's
shard count (6 parallel, 4 isolated, 2 rdf, 1 multi-node) and packed classes by their summed
seconds from one run's timings, kept in a hand-edited file and shared by both profiles. Within a
day the suite had moved: classes changed pools, MySQL ran slower than PostgreSQL, and shards
planned at the same summed seconds took between roughly 50 and 100 class-minutes. The slowest
shard set the wall clock (20 to 26 minutes) while the isolated shards finished in about 10.
Summed seconds also ignore that a parallel shard can finish no sooner than its longest class:
three classes of 6 to 9 minutes landed in one shard, and one of them, started late, ran alone for
its last minutes.

The nightly of 20 Dec 2026 calibrated a model of a shard's job length. Outside the test classes a
job spends a median of 4 minutes (checkout, runtime restore, containers, server boot). A parallel
shard completes a median 5.6 class-seconds per wall-clock second. With actual class times, the
model `startup + serial classes + max(concurrent classes / overlap, longest concurrent class)`
predicted every shard's job within about 2 minutes.

## Decision
- **Counts end the run as early as the runners allow.** A run finishes when its slowest shard
  does, so `select_java_it_shard.py` (`allocate_shards`) treats each (profile, pool) pair as a
  group, starts every group at one shard, and gives each next shard to the group whose slowest
  shard is the run's slowest. It stops at the run cap, at a pool's cap in `MAX_SHARDS` (parallel
  12, serial 8, rdf 4, multi-node 1), or when no number of the runners left would end that
  slowest shard `MIN_SHARD_GAIN_SECONDS` (30 s) per added shard sooner. It looks past the next
  shard because whole classes can leave n+1 shards no faster than n, yet n+2 faster.
  For a min-max goal where more shards never slow a group down, feeding the bottleneck is
  optimal; packing inside a pool stays the longest-first heuristic below. A fixed time target
  was rejected: it leaves runners idle that could end a small suite sooner, and says nothing
  useful once a growing suite cannot meet it. No time budget remains, not as a target, a warning
  or a test: the runner cap below is the only limit, and a slow class is reported by name
  (`SLOW_CLASS_SECONDS`).
- **A run never uses more than `max_run_shards` runners.** It is a hard cap on both CI profiles
  together, the one value in `.github/java-tests/it-run-cap.json` (26, what the fixed plan of
  19 Dec used: 13 per profile). No flag or other file overrides it, and `.github/CODEOWNERS`
  protects that file, so raising the cap takes a code owner's approval; the allocation above
  spreads whatever it allows by load. A cap below the shards the run needs at least (one per
  non-empty pool, 8 today) fails the plan rather than exceeding it. Each profile's plan job
  computes the same split from the same timings: the caller's `integration-test-build` job pins
  one timings artifact for the run and passes its id to both profiles, and a plan job whose
  download of that artifact fails fails, rather than plan from other data and break the cap.
- **Packing minimises the estimate.** Serial classes, then concurrent ones longest first, each go
  to the shard whose estimate they raise least, which keeps long concurrent classes apart.
- **An `rdf` shard runs its serial classes first.** An RDF class that must run alone
  (`TestLane.RDF` and `TestLane.SERIAL`) is a serial class of the `rdf` pool: the `rdf` Maven lane
  runs it in its isolated fork, one class at a time, before its parallel fork runs the other RDF
  classes. A pool of its own was rejected: those classes total about 5 minutes, and a runner of
  their own would spend 4 more starting up, a runner the cap then takes from the parallel pool.
- **Each profile packs against its own timings.** `.github/java-tests/it-timings.json` holds, per
  CI profile label, each class's median over its last 5 nightly samples, keyed by FQCN; `classes`
  is the slowest profile's value for a profile with none; `model` holds the calibration above.
  The planner always takes `model` from the checked-in file, and its classes fill any class the
  refreshed copy has not measured, so a recalibration or a seed for a new class takes effect on
  merge. A class the refreshed copy has measured keeps that value until new samples replace it.
- **The nightly refreshes them.** On main, `ci-nightly.yml` job `refresh-it-timings` reads the
  failsafe reports with `refresh_java_it_timings.py`, starting from the newest copy, and uploads
  the file as the run's `java-it-timings` artifact, kept 90 days; one refresh runs at a time.
  `.github/scripts/java_it_timings_artifact.sh` finds the newest such artifact from a run of
  main's own code, never a pull request's or a fork's. An artifact rather than a data branch (as
  Playwright keeps `ci/playwright-timing`), so no workflow token writes to the repository; rather
  than the Actions cache, which CodeQL keeps over its 10 GB limit, evicting an entry within an hour
  of its last read. A profile whose reports cover under 90% of its known classes is left
  unchanged; a class absent from its profile's last 5 accepted runs is dropped. The checked-in
  file is the fallback and is re-seeded by hand when the format or model changes; the run plans
  from it only when no artifact is found (none uploaded yet, or the last expired) or its file is
  malformed, which both profiles see alike.
- **One plan per profile and run.** `reusable-java-integration-lanes.yml` job `plan-shards` plans
  once; its `lanes` output is the shard matrix and each shard takes its class list from the `plan`
  output. Callers pass no lane list, and a shard never re-plans, so a rerun of one shard runs the
  same classes even if the timings were refreshed in between.
- **Longest classes start first.** The shard's class list is longest first and
  `ShardClassOrderer` (set in `junit-platform.properties`) starts classes in that order when
  `-DintegrationTests.classOrderFile` names the list; without it JUnit's order is unchanged.
- **A slow class is flagged, not split by the planner.** The plan warns about every measured class
  over 300 s (`SLOW_CLASS_SECONDS`), a class that alone fills half a shard's test time. Such a
  class is usually badly designed (sleeps, locks, oversized data, per-test fixtures), so the author
  fixes that first and splits it by topic only if it stays slow (`java-it.md` I23).
- Lanes are always numbered (`multi-node-1`), so none collides with a legacy unsharded lane name.
- **Shards are named after the tag their classes carry.** Classes tagged `@Tag(TestLane.SERIAL)`
  run in the `serial-N` shards, which use the pom's `isolated` lane profile; locally the same
  classes run with `-DintegrationTests.lane=global-state`.

## Consequences
- A growing suite gains shards on its own, and a slow new class is measured the night after it
  lands. No workflow edit is needed to rebalance.
- Shard check names (`Integration Test Report (<profile>, <lane>)`) vary in number from run to
  run; required checks must stay on the aggregate jobs, as they are today.
- The model is recalibrated by hand in the `model` section; the refresh updates class timings
  only. Revisit when the estimate drifts from job lengths by more than a few minutes, or if a
  pool keeps hitting its cap.
