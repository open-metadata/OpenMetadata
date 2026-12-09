# Java integration lanes are sharded across runners by a hash of the test class name

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `TestClassShardFilterTest` (every class runs in exactly one shard; a malformed shard fails the run)
- **Related:** `.github/workflows/reusable-java-integration-lanes.yml`, `TestClassShardFilter`

## Context
One runner per lane ran the parallel lane in 58–66 minutes against a 65-minute step timeout, so
the lane was killed before finishing on most runs; MySQL took 1.85× Postgres per class and never
finished. The global-state lane ran serially in 44–58 minutes. Two costs dominate and neither
shrinks with test fixes: JUnit runs every `@Isolated` class one at a time after all concurrent
classes (an 11–18 minute serial tail), and a 4-vCPU runner caps how much concurrent work one
server can take. Raising the worker count on one runner adds contention, not throughput.

## Decision
- A lane named `<lane>-<index>-of-<count>` runs shard `index` of `<lane>`: the lane runner passes
  `-DintegrationTests.lane=<lane> -DintegrationTests.shard=<index>/<count>`, and the
  `TestClassShardFilter` JUnit post-discovery filter keeps a test class when
  `floorMod(className.hashCode(), count) == index - 1`. Nested classes go with their outermost
  class. Without the property every class runs, so local runs are unchanged.
- Membership comes from the class name alone: no lists, no annotations, and a class stays in the
  same shard from run to run. `@Isolated` classes are spread over the shards like any other, so
  each shard's serial tail is a fraction of the old one.
- Every shard is a separate runner with its own server, database and search engine, so classes
  in different shards never share state; global-state classes can be sharded for the same reason.
- Counts per profile live in each caller's `lanes_json`: the parallel lane runs in 2 shards on
  Postgres and 4 on MySQL (1.85× Postgres per class; 3 shards left the largest near 42 minutes of
  tests); the global-state lane in 2 everywhere.

## Consequences
Each shard pays the lane's fixed setup (about 5 minutes) again, so a CI run uses 8 more runner
jobs. A hash does not balance by duration: a shard holding two of the slowest classes runs longer
than its siblings, which matters most in the global-state lane. Raise a lane's count when its
slowest shard nears the step timeout; switch to duration-weighted assignment only if hash
imbalance, not total work, becomes the limit.
