# A reindex stops on the first cluster write block, and keeps its live indexes

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-17 (live documents are read from one stats
  call; a failed name lookup or stats read is unknown, never absent)
- **Deciders:** Mohit Yadav
- **Guard:** `BulkRetryPolicyTest#aDiskOrManualWriteBlockIsNeitherACapacityRejectionNorRetried`,
  `BulkRetryPolicyTest#aBlockTheClusterLiftsByItselfIsStillRetried`,
  `BulkRetryPolicyTest#aBlockReportedInANestedCauseIsFoundAndNamedByItsReason`,
  `aFloodStageBlockFailsItsItemsAtOnceAndNoFurtherBulkIsSent`,
  `aSinkNobodyArmedDoesNotReSendABlockedItemAndSendsAgainOnceTheBlockLifts` and
  `aBulkRefusedByAReadOnlyClusterStopsTheSink` in `OpenSearchBulkProcessorConnectionPoolTest` and
  `ElasticSearchBulkProcessorConnectionPoolTest`,
  `DistributedSearchIndexExecutorTest#aWriteBlockFailsTheJobWithItsCauseAndStopsTheRun`,
  `DistributedIndexingStrategyTest#aRunStoppedByAWriteBlockFailsWithTheBlockAndKeepsLiveIndexes`,
  `DefaultRecreateHandlerTest#aRunStoppedByAWriteBlockKeepsTheLiveIndexAndDropsTheStagedOne`,
  `DefaultRecreateHandlerTest#aStagedIndexThatNeverGetsItsPrimariesStopsTheSetupAndDropsTheOthers`,
  `aBlockedItemIsCountedOnlyOnceTheSinkKnowsOfTheBlock` in both bulk processor tests,
  `PartitionWorkerTest#aPartitionWhoseWritesWereRefusedFailsTheJobInsteadOfCompleting`,
  `DefaultRecreateHandlerTest#aRunStoppedByAWriteBlockKeepsALiveIndexItCannotCount`,
  `DefaultRecreateHandlerTest#aRunStoppedByAWriteBlockKeepsTheLiveIndexWhenItsLookupsFail`,
  `DefaultRecreateHandlerTest#aStagedIndexThatWasNeverCreatedStopsTheSetup`,
  `DistributedIndexingStrategyTest#aRunThatFailsBeforeItsWorkersStartDiscardsItsStagedIndexes`,
  `DistributedIndexingStrategyTest#aSetupInterruptedAfterTheStagedIndexesExistDiscardsThem`,
  `DistributedIndexingStrategyTest#aRunThatFailsAfterItsWorkersStartedKeepsItsStagedIndexes`,
  `PrimaryShardReadinessTest`, `ReindexClusterBlockIT`
- **Related:** [ADR:2026-11-24-bulk-items-rejected-for-capacity-are-re-sent](2026-11-24-bulk-items-rejected-for-capacity-are-re-sent.md),
  [ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged](2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.md),
  open-metadata/OpenMetadata#40634

## Context

A reindex writes a second copy of every index it rebuilds, so it is the moment a search cluster is
most likely to run out of disk. When a node passes the flood-stage watermark the cluster puts a
`read_only_allow_delete` block on every index with a shard on it and answers each write with:

```
429 cluster_block_exception: index [...] blocked by: [TOO_MANY_REQUESTS/12/disk usage exceeded
flood-stage watermark, index has read-only-allow-delete block];
```

The 429 made it look like indexing pressure, so ADR:2026-11-24-bulk-items-rejected-for-capacity-are-re-sent re-sent it, and every bulk of the
run spent its two-minute lifetime on writes that could not succeed. The run then ended
"completed with errors", and because its staged index had received some documents, promotion
applied "partial data > no data": the incomplete staged index replaced the complete live one and
the live one was deleted. The same happens with a block set by hand (`index.blocks.write`, a
read-only cluster), which comes back as a 403.

New staged indexes on a full cluster fail a second way: a node past the low watermark gets no new
shards, so the staged index's primaries are never allocated and each bulk fails a minute later
with "primary shard is not active".

## Decision

**A write block is not capacity.** `BulkRetryPolicy.isClusterWriteBlock` recognises a
`cluster_block_exception`, or a reason naming flood-stage, read-only-allow-delete, an index
read-only or write block, or a read-only cluster. Such an item or request is never re-sent. A
`SERVICE_UNAVAILABLE` block (no master, state not recovered) is not one: the cluster lifts it by
itself, so it is still retried. The OpenSearch transport hides the error body two causes down, so
the request-level check walks the cause chain.

**The first block stops the run.** A reindex sink arms a `ClusterWriteBlockLatch` shared by its
bulk processors. The first refused write trips it: every later bulk of that sink fails without
being sent, and the listener runs once. The coordinator's executor and each participant then fail
the job through `DistributedSearchIndexCoordinator.failJob` with
"Search cluster refused writes on server ..." and the block's reason, cancel its unfinished
partitions, and stop. Live indexing never arms its latch, so it does not stop sending once the
block is lifted. The latch trips before the refused items are counted, and a worker about to
complete a partition checks its sink first: if the sink was blocked it fails the job itself and
leaves the partition uncompleted. No entity can therefore be promoted from an incomplete staged
index before the block is on the job record, whichever thread records it first.

**A run stopped by a write block keeps its live indexes.** Any server can hit the block first, so
the coordinator reads the cause from the job record (`ReindexWriteBlock.isWriteBlockFailure`), not
from its own memory, and marks each entity's promotion context `stoppedByWriteBlock`. For such an
entity, a staged index that did not finish is dropped whenever the entity's original or canonical
name serves documents from another index, or that cannot be known; only an entity with no live
documents still gets the partial index. The names and their documents come from one index-stats
call (`IndexManagementClient.servedDocumentCount`), which lists each index with its aliases: alias
and exists lookups answer "nothing" when they fail, so a failed lookup used to read as an absent
live index and let the partial copy replace it. A stats call that fails, including the HTTP errors
the clients raise as runtime exceptions, is unknown, and the staged index is still dropped and
unregistered. Dropping the staged copy is also the fastest way to give the full cluster its disk
back. The run reports FAILED with the block as its failure, which the app run shows.

**A staged index is written to only once its primaries are allocated.** After creating a staged index the handler checks that it exists and waits up to 30 seconds for
it to be yellow (`IndexManagementClient.waitForPrimaryShards`, one decision for both engines in
`PrimaryShardReadiness`). Only a definite answer stops the run: an index that does not exist, a
wait that timed out, or a red index. A cluster that will not answer the health call (no
`monitor` privilege) is not a reason to refuse a reindex. When setup stops, it stops before any
document is written, and every staged index already created for the run is deleted and unregistered, so live
writes stop being routed to indexes nothing will promote. The same holds for any failure after the staged
indexes exist and before workers start (recording them in the job, the routing wait, the start of
`execute()`): the strategy discards them (`RecreateIndexHandler#discardStagedIndexes`). Once workers ran,
entities may already be live from their staged indexes, and the finalizer decides.

## Consequences

A reindex against a full cluster now fails within seconds, names the cause and the fix, and leaves
search serving what it served before. The "partial data > no data" rule still holds for every
other failure, where the staged index is the best data there is.

On the coordinator, live writes during a run go to the staged index alone, so dropping it after a
block also drops edits made during the run until they are next indexed. That is the same loss as
any failed run today; routing live writes to both indexes is the fix, and is separate.

A block that clears while the latch is tripped does not resume the run: the job has failed, and
the next run starts from scratch. The staged-index wait adds one cluster-health call per entity at
setup, which returns at once on a healthy cluster.
