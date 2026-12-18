# AutoTune keeps bulks inside indexing pressure, gives small pods a floor, and leaves half the database pool

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-17 (the database-pool cap changes large pods
  too)
- **Deciders:** Mohit Yadav
- **Guard:** `SearchClusterMetricsTest#bulksInFlightStayInsideHalfTheSmallestNodesIndexingPressureLimit`,
  `SearchClusterMetricsTest#aClusterThatHidesItsIndexingPressureIsBoundedByTenPercentOfHeapOrNotAtAll`,
  `SearchClusterMetricsTest#aTwoCorePodGetsFourWorkersAndEightBuildThreads`,
  `SearchClusterMetricsTest#workersAndBuildThreadsTogetherTakeAtMostHalfTheDatabasePool`,
  `SearchClusterMetricsTest#theSameInputsAlwaysGiveTheSameRecommendations`
- **Related:** [ADR:2026-11-24-bulk-items-rejected-for-capacity-are-re-sent](2026-11-24-bulk-items-rejected-for-capacity-are-re-sent.md),
  open-metadata/OpenMetadata#40634

## Context

AutoTune sized a reindex's bulks from the cluster's heap and the pod's cores. Three runs showed what
that misses:

- A data node rejects writes once the bulk bytes it is coordinating, indexing and replicating pass
  `indexing_pressure.memory.limit`, 10% of its heap by default, and replica bytes count against the
  same limit. One cluster's node reached 499 MB against a 429 MB limit, so every bulk was turned
  away for capacity, re-sent, and turned away again.
- A 2-core pod got 3 workers and 2 field-fetch and 2 document-build threads, because the pools were
  sized as if they computed. They wait on the database and the search cluster, and the run indexed
  about 25 records a second for eight hours.
- Workers, field fetches and document builds each hold a database connection while they read, and
  could reach 10 + 50 + 50 against a 100-connection pool shared with requests and the reindex's own
  heartbeats. A saturated database is what stalled the run behind v2 of
  ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.

## Decision

**In-flight bulk bytes stay inside half the smallest data node's indexing-pressure limit.** AutoTune
reads `_nodes/stats/jvm,indexing_pressure`. A node without a reported limit is taken at 10% of its
heap; master-only nodes are skipped. The budget is `0.5 × minLimit × N/(N+1)` for N data nodes: half
the limit, because the coordinating node holds every in-flight byte and live indexing needs room
too, shrinking on a small cluster where each node also carries a bigger share of the replicas. The
payload drops first, to no less than 1 MB and no more than a quarter of the budget, then the number
of concurrent bulks to what the budget holds. A cluster that cannot be asked is not bounded.

**A small pod gets a floor.** At least 4 workers, and 8 field-fetch and 8 document-build threads
(4 per core below two cores). Larger pods keep the existing formula.

**Those three pools together get at most half the database pool**, scaled down in proportion when
they would exceed it.

The inputs from the pod (cores, heap, off-heap headroom) are passed in rather than read inside the
calculation, so the result is a function of its inputs and the guard tests pin real cluster shapes.

## Consequences

Clusters with small heaps get fewer or smaller bulks, which costs some throughput and removes the
rejection storms. Large pods change too, through the database-pool cap: a 16-core pod with a
100-connection pool goes from 30 workers, 30 field fetches and 22 document builds to 18, 18 and 13,
since together they must fit in 50 connections. Compare reindex throughput before and after with
that in mind; a deployment that wants more raises the database pool, which raises the cap with
it. The budget is per run, not per server: a
participant reuses the job's settings, so a run on several servers can still exceed it, and the
capacity re-sends of ADR:2026-11-24-bulk-items-rejected-for-capacity-are-re-sent absorb the excess.
