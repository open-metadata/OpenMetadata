# Exclusive integration tests run in the serial lane

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial); v2 2026-12-15 (search-it selected by `TestTags.SEARCH_CLUSTER`, not by folder); v3 2026-12-20 (the constants class `TestTags` is renamed `TestLane`); v4 2026-12-20 (lanes are split into shards sized by a time budget; the no-shards rule is withdrawn); v5 2026-12-21 (an RDF class that needs exclusive access is tagged `serial` too and runs first, one at a time, in its `rdf` shard; no class keeps `@Isolated`); v6 2026-12-25 (every test tagged `scale` runs nightly, selected by the tag, and in no other lane)
- **Deciders:** OpenMetadata maintainers
- **Guard:** reviewer (`REVIEW.md`, "Flaky by construction"); the tag filters in the IT pom: `integrationTests.parallelExcludedGroups` on every `parallel-tests` execution, `integrationTests.isolatedGroups` on every `isolated-tests` execution and `groups` on the `search-it` and `scale-it` executions
- **Related:** #39679, ADR:2026-11-24-backend-ci-gates-integration-lanes-behind-unit-tests-and-builds-once, ADR:2026-12-19-java-it-consolidates-to-two-profiles-with-measured-time-sharding, ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings

## Context
JUnit runs every `@Isolated` or GLOBAL-locked class last and alone, and a GLOBAL lock on one
method locks its whole class. In the concurrent `parallel` lane that serial tail reached 25 minutes
for over a hundred classes while three workers sat idle, and the lane ran past its 65-minute
timeout on every database profile (#39679). Lane membership was kept by hand in name lists
repeated in 8 Maven profiles, and two classes had drifted into two lanes.

## Decision
- **The merge queue runs every integration test,** on every database profile. A test never leaves
  the merge queue because of what it costs; why it is slow is found and fixed.
- **One named, temporary exception:** the `search-it` suite resets or pauses the shared search
  cluster and stays in its existing nightly workflow until those tests can share a server; they
  then move into the merge queue class by class. Its classes carry `@Tag(TestTags.SEARCH_CLUSTER)`
  (today every `*IT` directly under `tests/search`): the `search-it` profile selects that tag, still
  leaving out `scale`, `seed` and `purge`, and every merge-queue lane excludes it. A class leaves
  the exception by losing the tag, not by moving package. They run one class at a time, so they
  carry no `@Isolated`.
- **Benchmarks are not integration tests.** Benchmark, scale and load tests measure; they never
  gate a merge. They move to their own module, `openmetadata-benchmarks`. Until that module and its
  workflow exist they carry `TestLane.BENCHMARK`, `SCALE` or `LOAD` on the class. The nightly runs
  every test tagged `scale`: the `scale-it` profile selects by the tag, never by a class list, so a
  new scale test needs no workflow change. Every other lane leaves the `scale` tag out, whatever
  other tags the class carries, and no lane looks at the folder. Benchmark and load tests run on demand, by their tag.
- **A lane is chosen by a class-level JUnit tag** from `org.openmetadata.it.util.TestTags`, never
  a method-level one and never a class list. A class that needs exclusive access is tagged
  `@Tag(TestTags.SERIAL)`, and its Javadoc names the shared state it touches and why it cannot be
  scoped to its own data. The `global-state` lane runs only the `serial` tag, one class at a time;
  the concurrent lanes leave out `serial`, `multi-node`, `search-cluster`, `scale`, `benchmark`
  and `load`. The
  multi-node and retry-queue lanes keep their class lists until their classes carry a lane tag of
  their own. The `rdf` lane is the one place a class may keep `@Isolated`: the serial lane has no
  RDF store, so an RDF class that needs exclusive access stays `@Isolated` in the `rdf` lane, with
  the same Javadoc reason.
- **No lane growth.** No new lanes, shards or workers, and no longer timeout. A lane over its
  budget (45 minutes in 3 of 5 consecutive runs) is a cause to find and fix: slow, duplicate or
  oversized tests, waits, fixture cost, isolation that is not needed.

## Consequences
- No new runner: the serial tail moves to a lane that was already serial.
- Classes retagged from `@Isolated` by this decision kept their verdict; many carry no written
  reason yet. That is debt: each gets its reason, or loses the tag, when its context is reworked.
- Adding an exclusive class is a visible tag with its reason, and review asks why the test cannot
  create and filter its own data, or share a named `SharedResourceLocks` lock with the few classes
  that touch the same resource.
- Revisit if the serial lane itself passes 45 minutes and removing isolation that is not needed
  cannot bring it back under.

## Amendment
2026-12-20: `org.openmetadata.it.util.TestTags` is renamed `org.openmetadata.it.util.TestLane`, so a
class reads `@Tag(TestLane.SERIAL)`. The constants, their values and every rule above are unchanged;
the text above keeps the old name as it was decided.

2026-12-20: Each profile is split into `parallel`, `isolated-N` and `rdf-N` shards (on 20 Dec,
`isolated-1` to `isolated-4`, `rdf-1` and `rdf-2`), as many as a 15-minute budget needs from
measured class times (ADR:2026-12-19-java-it-consolidates-to-two-profiles-with-measured-time-sharding,
ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings). The "No lane
growth" decision above no longer applies: shards are added as the budget needs them. In CI, the
`serial` tag runs in the `isolated-N` shards, one class at a time; the local test planner still
names that lane `global-state`. Later on 20 Dec the shards were renamed `serial-N`, after the tag
(ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings).

2026-12-20: The merge queue runs none of these lanes while
ADR:2026-12-10-java-integration-lanes-are-out-of-the-merge-queue-until-they-fit-their-limit holds; until it is lifted, every integration test runs nightly and on a `java` dispatch.

2026-12-20: Shard counts no longer follow the 15-minute budget: each next shard goes to the
bottleneck pool, within a cap of 26 runners per run
(ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings).

2026-12-21: The `rdf` lane no longer keeps `@Isolated`. An RDF class that needs exclusive access
carries `@Tag(TestLane.RDF)` and `@Tag(TestLane.SERIAL)`. The `rdf` Maven lane runs those classes
first, in its isolated fork with RDF on, one class at a time, selecting `rdf & serial`; its parallel
fork then runs the other RDF classes and leaves them out through its `serial` exclusion. The default
isolated fork selects `serial & !rdf`, so the serial lane never runs a class without the RDF store
it needs. Both tags keep one meaning everywhere: `serial` means no other class runs on the server
at the same time, `rdf` means the class needs the RDF store. The benchmark, scale and retry-queue classes that kept
`@Isolated` drop it: their lanes already run one class at a time, and the retry-queue class carries
`serial` so a run with no lane keeps it out of the concurrent fork. A class now says "run me alone"
in one way only, its `serial` tag. They share their `rdf-N` shard rather than taking a runner of
their own, so the run stays within its cap of 26
(ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings).

2026-12-22: The merge queue runs these lanes again
(ADR:2026-12-22-java-integration-lanes-gate-the-merge-queue-again).
