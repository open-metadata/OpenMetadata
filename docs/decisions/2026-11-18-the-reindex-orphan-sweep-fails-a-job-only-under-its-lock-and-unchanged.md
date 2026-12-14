# The reindex orphan sweep fails a job only under the reindex lock, and only if the job is unchanged

- **Status:** Accepted
- **Revisions:** v1 2026-11-18 (initial); v2 2026-12-14 (a job running on this server is never
  failed by this server's sweep; the coordinator keeps its lock through promotion)
- **Deciders:** Mohit Yadav
- **Guard:** `DistributedSearchIndexExecutorTest#createJobRenewsTheJobsOwnLockWhileItsPartitionsAreBuilt`,
  `JobRecoveryManagerTest#testStartupRecovery_LeavesOrphanForALaterSweepWhileTheReindexLockIsHeld`,
  `JobRecoveryManagerTest#testStartupRecovery_DoesNotFailJobWrittenAfterTheSweepReadIt`,
  `JobRecoveryManagerTest#testStartupRecovery_SparesJobThisServerIsRunningWhileItsHeartbeatIsStalled`,
  `JobRecoveryManagerTest#testStartupRecovery_FailsJobRegisteredHereThatStoppedMakingProgress`,
  `DistributedSearchIndexExecutorTest#executeRunsMinimalHappyPathAndCleansUpResources`,
  `DistributedIndexingStrategyTest#executeReturnsCompletedResultForSuccessfulSinglePassDistributedRun`,
  `DistributedSearchIndexExecutorTest#lockRefreshRenewsThroughTheControlPlaneWhileTheRequestPoolIsStuck`,
  `SearchReindexOrphanSweepIT#sweepSparesAJobThisServerIsStillRunningDespiteItsStaleHeartbeat`,
  `SearchReindexOrphanSweepIT#theControlPlanePoolRenewsTheLockAndHeartbeatsTheJob`,
  `SearchReindexOrphanSweepIT`
- **Related:** open-metadata/OpenMetadata#38016, open-metadata/OpenMetadata#29547

## Context
`OrphanJobMonitor` runs `JobRecoveryManager` on every server every two minutes. The sweep treats a
distributed reindex job as alive while its `updatedAt` is under ten minutes old, or while the
reindex lock is held, unexpired, under the job's own id. A coordinator building a job's partitions
held the lock under a placeholder id and renewed neither signal until it finished. On a large
catalog the sweep therefore failed the live job as "abandoned". Its write took no lock and checked
nothing, so it also cancelled partitions and ended the app run of a job that kept running.

## Decision
- A coordinator moves the reindex lock onto the job's own id as soon as the job row exists. It
  renews the lock and the job's `updatedAt` while it builds partitions
  (`DistributedSearchIndexExecutor#createJob`) and while it runs the job (`execute()`). If the
  partitions fail to build, it marks the job FAILED with the cause instead of leaving it
  INITIALIZING.
- The sweep fails an orphaned job only while holding the reindex lock, as it does to recover or
  terminalize one, so it never acts alongside another server's sweep or a running reindex. The
  FAILED write is a compare-and-swap on the status and `updatedAt` the sweep read. Partitions are
  cancelled and the app run is ended only when that write lands, and only runs that started before
  the job was created are ended.
- Force-completing a job stuck in STOPPING (`checkForBlockingJob`) uses the same compare-and-swap
  but not the lock, which its stuck coordinator may still hold.
- A coordinator marks a job READY only while it is still INITIALIZING.
- (v2) Both signals live in the database, and the lock refresh and `touchJob` share the main
  connection pool with the reindex's own reads. On a saturated database those writes stalled while
  the job kept indexing, and the sweep on the same server failed it at 99.8% done. So a server
  never treats a job it is running as orphaned: the coordinator (from `createJob` until promotion
  is complete) and each participant register the job in `LocalReindexRegistry`, and the sweep
  skips a registered job whose owning thread is alive and which made progress (a processed batch
  or a promoted entity) in the last 30 minutes. It logs the stall, with the stacks of the job's
  lock-refresh and heartbeat threads, instead. A registered job with no progress for 30 minutes
  falls back to the database signals, so a wedged run cannot block new runs forever.
- (v2) The coordinator keeps the reindex lock, and keeps renewing it and `updatedAt`, until the
  strategy has finished promoting the staged indexes (`DistributedSearchIndexExecutor#finishRun`,
  called from the strategy's `finally`). Before v2, `execute()` released the lock before promotion,
  so a slow promotion left a PROMOTING job with neither signal, and any server's sweep could
  terminalize it while it was still swapping aliases.
- (v2) The lock renewal, the job touch and the partition heartbeats run on their own three-connection
  pool with a 10-second query timeout (`ReindexControlPlane`), not on the request pool the reindex
  reads from. A write that cannot finish fails, is logged with its duration, and is retried on the
  next loop; a write slower than 5 seconds is logged as a sign the database is saturated.

## Consequences
A sweep acting on an old read never overwrites a live coordinator or another server's sweep. A job
orphaned while a different job holds the lock waits until that lock is released. Any new long step
in creating or running a job must keep one of the two signals fresh, or the sweep fails the job
after ten minutes. Moving the lock handoff after partition building brings #38016 back. The
staged-index creation between `createJob()` and `execute()` is not renewed. Nothing stops the
executor if the run fails there, so a renewal spanning that gap would keep the lock alive forever.
(v2) The renewal now spans promotion, which is safe because `finishRun()` runs in the strategy's
`finally`. The local check only protects a job from the sweep of the server running it; another
server still judges it by the database signals, so a database stall on a multi-server deployment
can still fail a live job from a peer's sweep.
