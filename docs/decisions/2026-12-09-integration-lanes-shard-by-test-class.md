# Java integration lanes are sharded across runners by recorded test-class duration

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `TestClassShardFilterTest` (every class runs in exactly one shard; the recorded lanes split into shards of about the same time; a malformed shard fails the run)
- **Related:** `.github/workflows/reusable-java-integration-lanes.yml`, `TestClassShardFilter`, `scripts/it_lane_durations.py`

## Context
One runner per lane ran the parallel lane in 58–66 minutes against a 65-minute step timeout, so
the lane was killed before finishing on most runs; MySQL took 1.85× Postgres per class and never
finished. The global-state lane ran serially in 44–58 minutes. Two costs dominate and neither
shrinks with test fixes: JUnit runs every `@Isolated` class one at a time after all concurrent
classes (an 11–18 minute serial tail), and a 4-vCPU runner caps how much concurrent work one
server can take. Raising the worker count on one runner adds contention, not throughput.

A first cut split classes by a hash of their name. It put 66% of the parallel lane's time on one
of two shards (49 minutes against 29) and, with a better-mixed hash, both of the global-state
lane's 10- and 14-minute classes on the same shard: a lane's time sits in a few large classes, so
a split by count is a split by luck.

## Decision
- A lane named `<lane>-<index>-of-<count>` runs shard `index` of `<lane>`: the lane runner passes
  `-DintegrationTests.lane=<lane> -DintegrationTests.shard=<index>/<count>`, and the
  `TestClassShardFilter` JUnit post-discovery filter keeps the classes of that shard. Without a
  shard every class runs, so local runs are unchanged.
- `it-lane-durations/<lane>.properties` records each class's CI duration. The filter packs the
  recorded classes longest first onto the least-loaded shard; a class with no record goes to the
  shard its MurmurHash3-mixed name hash picks. The assignment depends only on the file and the
  class names, so every shard computes the same one and each class runs exactly once, however
  stale the file. Nested classes go with their outermost class.
- `scripts/it_lane_durations.py` regenerates a lane's file from the failsafe reports of one CI
  run. Refresh it when a shard drifts well above its siblings; nothing else depends on it.
- Every shard is a separate runner with its own server, database and search engine, so classes
  in different shards never share state, and `@Isolated` and global-state classes can be sharded.
- Counts per profile live in each caller's `lanes_json`: the parallel lane runs in 3 shards on
  Postgres (2 balanced shards still took 42–43 minutes) and 4 on MySQL (1.85× Postgres per
  class); the global-state lane in 2 everywhere.

## Consequences
Each shard pays the lane's fixed setup (about 5 minutes) again, so a CI run uses 10 more runner
jobs. A lane's slowest shard is bounded below by its longest class, so a class that alone nears
the step timeout has to get faster or be split; raise a lane's shard count when its shards near
the step timeout.
