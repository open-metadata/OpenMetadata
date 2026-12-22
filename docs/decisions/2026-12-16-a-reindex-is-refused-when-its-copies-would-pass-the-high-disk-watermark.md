# A reindex is refused when its copies would pass the high disk watermark, or when another is running

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-17 (only nodes that take a copy are judged;
  frozen-tier nodes are not data nodes; `50g`-style values and Elasticsearch's `max_headroom` are
  read; an OpenSearch error body is unreadable settings)
- **Deciders:** Mohit Yadav
- **Guard:** `ReindexDiskPreflightTest`,
  `ReindexDiskPreflightTest#aFullNodeThatTakesNoCopyDoesNotRefuseTheRun`,
  `ReindexDiskPreflightTest#aPercentageWatermarkNeverDemandsMoreFreeSpaceThanItsMaxHeadroom`,
  `ReindexingOrchestratorTest#aRunTriggeredWhileAnotherReindexIsActiveTouchesNothing`,
  `ReindexingOrchestratorTest#aTriggerThatCannotTakeTheReindexLockTouchesNothing`,
  `ReindexingOrchestratorTest#theReindexLockTakenBeforeThePreflightIsHandedToTheJobAndFreedAfterwards`,
  `DistributedSearchIndexExecutorTest#aJobIsCreatedUnderTheLockTakenBeforeThePreflight`,
  `ReindexingOrchestratorTest#aRunTheClusterHasNoDiskForIsRefusedBeforeAnythingIsBuilt`,
  `OrphanedIndexCleanerTest#aStagedIndexAnUnfinishedJobIsBuildingIsNotAnOrphanHoweverOld`,
  `OrphanedIndexCleanerTest#noRebuildIndexIsDeletedWhileAJobHasNotRecordedItsStagedIndexes`,
  `OrphanedIndexCleanerTest#noRebuildIndexIsDeletedWhenUnfinishedJobsCannotBeRead`,
  `ReindexDiskPreflightIT`
- **Related:** [ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes](2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes.md),
  open-metadata/OpenMetadata#40634

## Context

A reindex builds a second copy of every index it rebuilds before it drops the first. The copy's
shards are placed when the staged index is created and then grow on those nodes, so the node that
holds the largest index needs room for that index twice. Nothing checked this: a run on a cluster
without the room filled a node until the flood-stage block stopped it, which the companion ADR now
handles, but only after hours of work and with the cluster already full.

The run's preflight also ran before anything asked whether a reindex was already running. The
app scheduler only stops a second run on the same server, and scheduled and on-demand runs use
different job keys, so a second trigger from another server, or a scheduled run during a manual
one, reached the preflight. It then deleted every `_rebuild_` index older than 30 minutes with no
alias (the running job's unpromoted staged indexes among them), marked the running job's app run
as stopped, and deleted its failure records, before `createJob` refused to start it.

## Decision

**Nothing happens while another reindex is active.** The orchestrator asks
`JobRecoveryManager.checkForBlockingJob` first, the same check `createJob` makes (an orphaned job it
finds is recovered as before). If a job is initializing, ready, running, promoting or stopping, the
run fails at once with "Another reindex is already ... (job ...)" and skips the preflight, the
failure-record cleanup and the job-end index cleanup. Two triggers on different servers can both
pass that check before either creates a job, so the orchestrator then takes the reindex lock itself
before the preflight and hands it to the job it creates (`DistributedSearchIndexExecutor#useStartLock`);
a trigger that cannot take it is refused the same way ("Another reindex is starting or running").
When the lock cannot be asked for, the run goes on and `createJob` takes it, as before.

**The orphan cleaner never deletes what an unfinished job is building.** Built with the job DAO,
`OrphanedIndexCleaner` reads every unfinished job's `stagedIndexMapping` and leaves those indexes
alone. While any unfinished job has not recorded its mapping yet, or the jobs cannot be read, it
leaves every rebuild index alone. The reindex preflight, the job-end cleanup, the orphan-cleanup
API and the system status all use it. `SearchResource`'s "is a reindex running" check now counts
promoting and stopping jobs too.

**A run that would pass the high watermark is refused before it creates anything.** After the
preflight has deleted the orphans it may, `ReindexDiskPreflight` reads `/_nodes/stats/fs`,
`/_cat/shards`, `/_cat/aliases` and the cluster's high disk watermark. For each data node it adds
the store size of the shards of the indexes about to be rebuilt (each entity's canonical index and
whatever its alias points at; the column index with the table index) to the node's used disk. If
a node that takes such a copy would pass the high watermark, read as a percent, a ratio, or free
bytes to keep (`50gb` or `50g`), the run fails with the node, its current and projected use, the
watermark, and the largest indexes on it. A node that takes no copy is not judged: the run does not
make it fuller, and a node already past the watermark gets no new shards. Frozen-tier nodes
(`data_frozen`), whose snapshot cache fills 90% of their disk by design, are not data nodes here. A
percentage watermark is capped by Elasticsearch's `high.max_headroom` (150 GB by default): a node
never has to keep more free than that, so a 10 TB disk may fill to about 98.5%. OpenSearch has no
such setting.
The limit is the cluster's own watermark and not a new setting: an operator who has raised the
watermark has raised the limit, and past it the cluster itself stops allocating to the node. A cluster with disk thresholds turned off (`threshold_enabled: false`) is not checked, and neither
is one whose settings cannot be read, which includes an error body the OpenSearch client returns
for a 403 or 404 instead of throwing: the check does not guess a limit. A cluster that cannot be
asked for node or shard data is not blocked either; the check logs and the run goes ahead.

## Consequences

A reindex now fails in seconds, with a message naming the node and what to do, where it used to fail
hours in. The projection assumes the new copy is as large as the live index and lands on the same
nodes; deleted documents in the live index make it an overestimate, which errs towards refusing.
An operator who cannot add disk can reindex fewer entities at a time, which the message says.

A crashed run's job stays unfinished until the orphan sweep fails it, at most about ten minutes,
and new runs are refused until then, as `createJob` already did.
