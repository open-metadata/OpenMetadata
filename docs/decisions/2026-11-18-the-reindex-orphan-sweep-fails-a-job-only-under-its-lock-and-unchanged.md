# The reindex orphan sweep fails a job only under the reindex lock, and only if the job is unchanged

- **Status:** Accepted
- **Revisions:** v1 2026-11-18 (initial); v2 2026-12-15 (a job running on this server is never
  failed by this server's sweep; the coordinator keeps its lock through promotion; heartbeats on
  their own pool; abandonment and shutdown say what happened; promotion steps are retried);
  v3 2026-12-17 (registered from job creation; workers retry database failures instead of
  leaving partitions to nobody; job status writes are conditional on the status read; a shutdown
  hands back only partitions its stopped worker still holds); v4 2026-12-17 (a run that moves on
  no server for 30 minutes stops renewing its lock; a setup failure after `execute()` takes the
  lock, or every worker failing, fails the job)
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
  `JobRecoveryManagerTest#testStartupRecovery_AbandonErrorSaysWhoLastRenewedTheLockAndHowFarPartitionsGot`,
  `DistributedSearchIndexCoordinatorTest#markPromotionCompleteRecordsTheRealOutcomeOverAWrongAbandonment`,
  `DistributedJobParticipantTest#onShutdownAJobThisServerCoordinatesIsFailedWithTheShutdownAsItsReason`,
  `DistributedSearchIndexExecutorTest#aWorkerKilledByAnErrorFailsTheJobWithItsCause`,
  `DefaultRecreateHandlerTest.PromotionRetryTests`,
  `DistributedSearchIndexExecutorTest#aRunThatStopsMovingStopsRenewingItsLockUntilItMovesAgain`,
  `DistributedSearchIndexExecutorTest#aSetupFailureAfterTheRunOwnsTheLockFailsTheJobAndStopsWhatItStarted`,
  `DistributedSearchIndexExecutorTest#aJobWhoseWorkersAllFailIsFailedWithTheCauseInsteadOfLeftRunning`,
  `RunProgressWatchTest`,
  `DistributedSearchIndexExecutorTest#anEntityIsNotPromotedOnceAnotherRunHoldsTheLock`,
  `DistributedIndexingStrategyTest#aRunThatLostItsLockToAnotherRunLeavesTheIndexesAlone`,
  `DistributedIndexingStrategyTest#aJobItsWorkersFailedIsReportedFailedWithTheirCause`,
  `DistributedSearchIndexExecutorTest#aRunThatNeverTookTheLockOverLeavesTheFreeLockAlone`,
  `JobRecoveryManagerTest#aJobThisServerCoordinatesIsFailedWithTheShutdownAsItsReasonAndKeepsItsLock`,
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
- (v2) The sweep's error says what it saw, because the lock row it describes is replaced when the
  sweep takes the lock: "Job abandoned: no heartbeat for N min …", who last renewed the lock and
  when, and how many partitions completed and which servers were still processing.
  `markPromotionComplete` records the coordinator's real outcome over a FAILED status that carries
  this abandonment error, and names the entities whose staged index could not be promoted.
- (v2) A server shutting down gracefully says what happened instead of leaving the sweep to report
  an abandonment: a job it coordinates is failed with the shutdown as the reason and its lock is
  freed, and partitions it was processing for another server's job go back to PENDING without
  spending a retry. A partition worker killed by an `Error` fails the job with that error instead
  of disappearing into an unread `Future`.
- (v2) Promotion retries each step against the search cluster (restoring live settings, listing
  the entity's indexes, swapping the aliases) up to six times with backoff, and moves no alias on
  a step that did not complete: a listing that lacks the staged index is not trusted, and an index
  whose live settings could not be restored is not put into service.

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

## Amendment (v3, 2026-12-17)

- The coordinator registers the job with this server's sweep as soon as the job row exists, so a
  long partition build is protected too; `finishRun()` ends the registration.
- Keeping the lock through promotion means a run whose workers all left with partitions pending
  would wait for ever, its lock renewed. A worker therefore retries a failed database call with
  backoff (1 to 30 seconds) rather than exiting, and leaves only when the job ends or every
  partition is done.
- Status writes made from an earlier read (the completion check, `failJob`,
  `markPromotionComplete`) land only while the job still has the status read
  (`SearchIndexJobDAO.updateIfStatus`), so a concurrent failure is never overwritten.
- On shutdown a participant's partitions go back to PENDING only if its worker thread stopped, and
  only rows that server still processes (`releaseIfProcessingBy`); otherwise the stale-partition
  reclaim takes them.

## Amendment (v4, 2026-12-17)

- Retrying database calls does not cover every way a run stops moving: all workers can leave on
  another error, or stay wedged. The coordinator's renewal therefore stops vouching for a run that
  has moved on no server for 30 minutes (`LocalReindexRegistry.PROGRESS_STALL_MS`): no batch on
  this server, and no change in the processed count of the job's partitions, which every server's
  workers write. It skips the lock renewal and the job touch until the run moves again, so the
  sweep fails a stuck run about 40 minutes after it stopped, and a new run can start. Promotion
  counts as progress per entity. A count that cannot be read counts as progress, so a slow
  database alone never stops the renewal.
- A worker that leaves on an exception still stops alone; when every worker has, the job fails at
  once with the last cause ("Every reindex worker on server … stopped on an error").
- A run whose lock lapsed may find another run holding it when it resumes. Promotion moves aliases
  and deletes indexes by name, so it then promotes nothing, mid-run or at the end: it renews its
  lock, or takes it back if nothing holds it, and otherwise fails its job ("Another reindex took
  the reindex lock …") and leaves every index alone (`lostReindexLock`). It does unregister its
  staged indexes from this server's routing, without deleting them: promotion was the only step
  that did, and this server's own routing outranks the cluster-wide one, so its live writes would
  have kept going to indexes nothing promotes instead of the new run's. A lock that cannot be read
  is not taken as lost.
- A run whose job was failed (every worker failing, a write block) reports FAILED with the job's
  reason even when it recorded no failed records; an abandonment the run outlived still yields to
  the promotion outcome.
- A run that never took the lock over (stopped before it started) leaves a free lock alone when
  it checks ownership before promotion; `finishRun()` would not release a lock taken then.
- On shutdown, a job this server coordinates is failed but keeps its lock: its coordinator may still
  be promoting until the JVM exits, so the lock is freed by the run's own `finishRun()` or by
  expiry, not by the hand-over.
- `execute()` takes the lock over before the rest of its setup. If that setup throws (reading the
  partitions on a saturated database), `execute()` fails the job, stops what it had started and
  drops the job from this server's coordinated set; `failIfNotStarted` covers only failures before
  that point.
