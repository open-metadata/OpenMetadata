/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.service.apps.AppRunInterruption;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.JobSnapshot;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.RecordCounts;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchReindexLockDAO;

/**
 * Manages recovery of distributed indexing jobs after server crashes or restarts.
 *
 * <p>This manager handles:
 * <ul>
 *   <li>Detection of orphaned jobs (RUNNING but lock expired or owned by crashed server)</li>
 *   <li>Cleanup of stale locks left by crashed servers</li>
 *   <li>Recovery decision: resume job or mark as FAILED</li>
 *   <li>Validation that no concurrent jobs can run</li>
 * </ul>
 *
 * <p>Should be invoked during server startup before accepting new indexing requests.
 */
@Slf4j
public class JobRecoveryManager {

  /**
   * Grace period before a job's stale {@code updatedAt} marks it abandoned. Deliberately larger
   * than the coordinator's lock TTL ({@code LOCK_TIMEOUT_MS} = 5 min) so orphan detection can trust
   * a still-unexpired lock as proof of a live coordinator: a crashed coordinator's lock always
   * expires before {@code updatedAt} can reach this threshold. See {@link #isJobOrphaned}.
   */
  private static final long ABANDONED_LOCK_THRESHOLD_MS = TimeUnit.MINUTES.toMillis(10);

  /**
   * How long a job running on this server may go without processing a batch or promoting an entity
   * before this server's sweep stops vouching for it and judges it by its database signals alone.
   * Bounds how long a wedged run can block new ones.
   */
  private static final long LOCAL_PROGRESS_STALL_MS = TimeUnit.MINUTES.toMillis(30);

  /** Minimum gap between two stall warnings for the same job. */
  private static final long STALL_WARNING_INTERVAL_MS = TimeUnit.MINUTES.toMillis(10);

  private static final int STALL_WARNING_MAX_FRAMES = 12;

  /** Maximum time a job can stay in STOPPING state before being force-completed */
  private static final long STOPPING_GRACE_PERIOD_MS = TimeUnit.SECONDS.toMillis(30);

  /** Maximum age for a job to be considered for recovery vs marking as failed */
  private static final long RECOVERY_WINDOW_MS = TimeUnit.HOURS.toMillis(1);

  /** Key of the exclusive reindex lock held and refreshed by the coordinator. */
  private static final String REINDEX_LOCK_KEY = "SEARCH_REINDEX_LOCK";

  private static final String SEARCH_INDEX_APP_NAME = "SearchIndexingApplication";

  /**
   * Start of the error written on a job the sweep fails for lack of a heartbeat. The rest of the
   * message records what the sweep saw, because the lock row it describes is replaced once the
   * sweep takes the lock.
   */
  static final String ABANDONED_JOB_PREFIX = "Job abandoned: no heartbeat";

  private final CollectionDAO collectionDAO;
  private final DistributedSearchIndexCoordinator coordinator;
  private final String serverId;

  public JobRecoveryManager(CollectionDAO collectionDAO) {
    this(collectionDAO, 10000); // Default partition size
  }

  public JobRecoveryManager(CollectionDAO collectionDAO, int partitionSize) {
    this.collectionDAO = collectionDAO;
    PartitionCalculator calculator = new PartitionCalculator(partitionSize);
    this.coordinator = new DistributedSearchIndexCoordinator(collectionDAO, calculator);
    this.serverId = ServerIdentityResolver.getInstance().getServerId();
  }

  /**
   * Perform startup recovery checks.
   *
   * <p>This should be called during server initialization to:
   * <ul>
   *   <li>Clean up any stale locks from crashed servers</li>
   *   <li>Detect orphaned jobs and decide whether to recover or fail them</li>
   *   <li>Ensure system is in a consistent state before accepting new jobs</li>
   * </ul>
   *
   * @return Recovery result with details of what was done
   */
  public RecoveryResult performStartupRecovery() {
    LOG.info("Performing startup recovery for distributed indexing jobs...");

    RecoveryResult.Builder resultBuilder = RecoveryResult.builder();

    try {
      // Step 1: Clean up expired locks
      int cleanedLocks = cleanupExpiredLocks();
      resultBuilder.expiredLocksCleanedUp(cleanedLocks);

      // Step 2: Find orphaned RUNNING/INITIALIZING jobs
      List<SearchIndexJob> orphanedJobs = findOrphanedJobs();
      resultBuilder.orphanedJobsFound(orphanedJobs.size());

      // Step 3: Process each orphaned job
      for (SearchIndexJob job : orphanedJobs) {
        processOrphanedJob(job, resultBuilder);
      }

      RecoveryResult result = resultBuilder.build();
      LOG.info(
          "Startup recovery completed: {} locks cleaned, {} orphaned jobs processed "
              + "({} recovered, {} marked failed)",
          result.expiredLocksCleanedUp(),
          result.orphanedJobsFound(),
          result.jobsRecovered(),
          result.jobsMarkedFailed());

      return result;

    } catch (Exception e) {
      LOG.error("Error during startup recovery", e);
      return resultBuilder.error(e.getMessage()).build();
    }
  }

  /**
   * Check if a new job can be started.
   *
   * <p>Validates that:
   * <ul>
   *   <li>No other job is currently running</li>
   *   <li>No active lock exists (or lock is stale and can be cleaned)</li>
   * </ul>
   *
   * @return Optional containing the blocking job if one exists, empty if can proceed
   */
  public Optional<SearchIndexJob> checkForBlockingJob() {
    List<SearchIndexJob> activeJobs =
        coordinator.getRecentJobs(
            List.of(
                IndexJobStatus.INITIALIZING,
                IndexJobStatus.READY,
                IndexJobStatus.RUNNING,
                IndexJobStatus.PROMOTING,
                IndexJobStatus.STOPPING),
            1);

    if (!activeJobs.isEmpty()) {
      SearchIndexJob blockingJob = activeJobs.getFirst();

      // STOPPING jobs get a grace period, then are force-completed
      if (blockingJob.getStatus() == IndexJobStatus.STOPPING) {
        if (forceCompleteStaleStoppingJob(blockingJob)) {
          return Optional.empty();
        }
      }

      // Check if the blocking job is actually orphaned
      if (isJobOrphaned(blockingJob, System.currentTimeMillis())) {
        LOG.warn(
            "Found orphaned blocking job {}, attempting recovery before allowing new job",
            blockingJob.getId());

        RecoveryResult.Builder builder = RecoveryResult.builder();
        processOrphanedJob(blockingJob, builder);

        // Re-check if there's still a blocking job
        activeJobs =
            coordinator.getRecentJobs(
                List.of(
                    IndexJobStatus.INITIALIZING,
                    IndexJobStatus.READY,
                    IndexJobStatus.RUNNING,
                    IndexJobStatus.PROMOTING,
                    IndexJobStatus.STOPPING),
                1);

        if (activeJobs.isEmpty()) {
          return Optional.empty();
        }
      }

      return Optional.of(activeJobs.getFirst());
    }

    return Optional.empty();
  }

  private boolean forceCompleteStaleStoppingJob(SearchIndexJob job) {
    long stoppingDuration = System.currentTimeMillis() - job.getUpdatedAt();
    if (stoppingDuration > STOPPING_GRACE_PERIOD_MS) {
      LOG.warn(
          "Job {} has been in STOPPING state for {} ms (grace period: {} ms), force-completing",
          job.getId(),
          stoppingDuration,
          STOPPING_GRACE_PERIOD_MS);
      if (failJob(job, "Force-completed: stuck in STOPPING state")) {
        collectionDAO.searchReindexLockDAO().releaseLock(REINDEX_LOCK_KEY, job.getId().toString());
      }
      return true;
    }
    LOG.info(
        "Job {} is in STOPPING state for {} ms, waiting for grace period ({} ms)",
        job.getId(),
        stoppingDuration,
        STOPPING_GRACE_PERIOD_MS);
    return false;
  }

  /**
   * Clean up expired locks from the lock table.
   *
   * @return Number of locks cleaned up
   */
  private int cleanupExpiredLocks() {
    SearchReindexLockDAO lockDAO = collectionDAO.searchReindexLockDAO();
    long expirationThreshold = System.currentTimeMillis() - ABANDONED_LOCK_THRESHOLD_MS;

    int cleaned = lockDAO.cleanupExpiredLocks(expirationThreshold);
    if (cleaned > 0) {
      LOG.info("Cleaned up {} expired reindex locks", cleaned);
    }

    return cleaned;
  }

  /**
   * Find jobs that are in a running state but appear to be orphaned.
   *
   * @return List of orphaned jobs
   */
  private List<SearchIndexJob> findOrphanedJobs() {
    List<SearchIndexJob> runningJobs =
        coordinator.getRecentJobs(
            List.of(
                IndexJobStatus.INITIALIZING,
                IndexJobStatus.READY,
                IndexJobStatus.RUNNING,
                IndexJobStatus.PROMOTING,
                IndexJobStatus.STOPPING),
            10);

    long now = System.currentTimeMillis();
    return runningJobs.stream().filter(job -> isJobOrphaned(job, now)).toList();
  }

  /**
   * Check if a job is orphaned (no active lock holder or lock expired).
   *
   * @param job The job to check
   * @param now The current time in epoch milliseconds
   * @return true if the job is orphaned
   */
  private boolean isJobOrphaned(SearchIndexJob job, long now) {
    if (isRunningOnThisServer(job, now)) {
      return false;
    }

    boolean orphaned;

    // Primary check: is job.updatedAt recent? Partition workers touch this every 2 min
    // via completePartition → touchJobThrottled. If it's fresh, the job is alive
    // regardless of lock state (covers the recovery case where lock was released).
    long lastUpdateThreshold = now - ABANDONED_LOCK_THRESHOLD_MS;
    if (job.getUpdatedAt() >= lastUpdateThreshold) {
      orphaned = false;
    } else if (hasLiveCoordinatorLock(job, now)) {
      // updatedAt is stale, but a still-unexpired lock proves a coordinator is alive and refreshing
      // it. Because the lock TTL (5 min) is shorter than ABANDONED_LOCK_THRESHOLD_MS (10 min), a
      // crashed coordinator's lock would already have expired by the time updatedAt is this stale —
      // so a valid lock here means the coordinator is live but its updatedAt write lagged (e.g.
      // touchJob failing while refreshReindexLock succeeds, or a long single-partition batch).
      // Failing the job here would wrongly abandon a healthy reindex with "Job abandoned...".
      LOG.debug(
          "Job {} has a live (unexpired) lock despite updatedAt being {} ms stale; "
              + "treating coordinator as alive, not orphaned",
          job.getId(),
          now - job.getUpdatedAt());
      orphaned = false;
    } else {
      orphaned = true;
    }

    return orphaned;
  }

  /** Whether {@code errorMessage} is the one this sweep writes on a job it found abandoned. */
  public static boolean isAbandonment(String errorMessage) {
    return errorMessage != null && errorMessage.startsWith(ABANDONED_JOB_PREFIX);
  }

  /**
   * The error for a job failed for lack of a heartbeat, with what the sweep saw: who last renewed
   * the lock and how far the partitions got. Read before the sweep takes the lock over, which
   * replaces the row naming the server that held it.
   */
  private String describeAbandonment(SearchIndexJob job, long now) {
    final String abandoned =
        String.format(
            "%s for %d min (a server restart, crash, out-of-memory error or stalled database "
                + "can stop it)",
            ABANDONED_JOB_PREFIX, TimeUnit.MILLISECONDS.toMinutes(now - job.getUpdatedAt()));
    String details = "";
    try {
      details = lockDetails(job, now) + partitionDetails(job);
    } catch (JdbiException e) {
      LOG.debug("Could not read the lock and partitions of abandoned job {}", job.getId(), e);
    }
    return abandoned + details;
  }

  /** Who last renewed the job's lock, and when; empty when the lock is not the job's. */
  private String lockDetails(SearchIndexJob job, long now) {
    final SearchReindexLockDAO.LockInfo lock =
        collectionDAO.searchReindexLockDAO().getLockInfo(REINDEX_LOCK_KEY);
    return lock != null && job.getId().toString().equals(lock.jobId())
        ? String.format(
            "; reindex lock last renewed by %s %d min ago",
            lock.serverId(), TimeUnit.MILLISECONDS.toMinutes(now - lock.lastHeartbeat()))
        : "";
  }

  /** How far the partitions got, and which servers still held some. */
  private String partitionDetails(SearchIndexJob job) {
    final List<SearchIndexPartition> partitions = coordinator.getPartitions(job.getId(), null);
    final long completed =
        partitions.stream().filter(p -> p.getStatus() == PartitionStatus.COMPLETED).count();
    return partitions.isEmpty()
        ? ""
        : String.format("; partitions %d/%d completed", completed, partitions.size())
            + stillProcessingOn(partitions);
  }

  private static String stillProcessingOn(List<SearchIndexPartition> partitions) {
    final Set<String> servers =
        partitions.stream()
            .filter(p -> p.getStatus() == PartitionStatus.PROCESSING)
            .map(SearchIndexPartition::getAssignedServer)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(TreeSet::new));
    return servers.isEmpty() ? "" : ", still processing on " + String.join(", ", servers);
  }

  /**
   * Whether this server is running the job and it is still making progress here. Its database
   * signals can stall behind a saturated connection pool while its workers keep indexing, so the
   * sweep on this server must not read a stale {@code updatedAt} or an expired lock as a crash.
   * See ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.
   */
  private boolean isRunningOnThisServer(SearchIndexJob job, long now) {
    final Optional<LocalReindexRegistry.Activity> progressing =
        LocalReindexRegistry.activity(job.getId())
            .filter(LocalReindexRegistry.Activity::ownerAlive)
            .filter(activity -> isProgressing(job, activity, now));
    progressing.ifPresent(activity -> warnIfHeartbeatStale(job, activity, now));
    return progressing.isPresent();
  }

  private static boolean isProgressing(
      SearchIndexJob job, LocalReindexRegistry.Activity activity, long now) {
    final long sinceProgress = now - activity.lastProgressAt();
    final boolean progressing = sinceProgress <= LOCAL_PROGRESS_STALL_MS;
    if (!progressing) {
      LOG.warn(
          "Job {} is registered on this server as {} but has made no progress for {} ms; "
              + "judging it by its database heartbeat",
          job.getId(),
          activity.role(),
          sinceProgress);
    }
    return progressing;
  }

  private static void warnIfHeartbeatStale(
      SearchIndexJob job, LocalReindexRegistry.Activity activity, long now) {
    final boolean heartbeatStale = job.getUpdatedAt() < now - ABANDONED_LOCK_THRESHOLD_MS;
    if (heartbeatStale
        && LocalReindexRegistry.claimStallWarning(job.getId(), now, STALL_WARNING_INTERVAL_MS)) {
      LOG.warn(
          "Job {} is running on this server as {} (last progress {} ms ago) but its database "
              + "heartbeat is {} ms old; not treating it as orphaned. Its lock-refresh and "
              + "heartbeat threads are probably waiting on the database:\n{}",
          job.getId(),
          activity.role(),
          now - activity.lastProgressAt(),
          now - job.getUpdatedAt(),
          LocalReindexRegistry.describeHeartbeatThreads(job.getId(), STALL_WARNING_MAX_FRAMES));
    }
  }

  /**
   * Whether an unexpired reindex lock for this job exists — proof that a coordinator is alive and
   * actively refreshing it (the lock is renewed well within its TTL).
   */
  private boolean hasLiveCoordinatorLock(SearchIndexJob job, long now) {
    SearchReindexLockDAO lockDAO = collectionDAO.searchReindexLockDAO();
    SearchReindexLockDAO.LockInfo lockInfo = lockDAO.getLockInfo(REINDEX_LOCK_KEY);
    return lockInfo != null
        && lockInfo.jobId().equals(job.getId().toString())
        && lockInfo.expiresAt() >= now;
  }

  /**
   * Process an orphaned job, either recovering it or marking it as failed.
   *
   * @param job The orphaned job
   * @param resultBuilder Builder to record the action taken
   */
  private void processOrphanedJob(SearchIndexJob job, RecoveryResult.Builder resultBuilder) {
    LOG.info("Processing orphaned job {} (status: {})", job.getId(), job.getStatus());

    long now = System.currentTimeMillis();
    long jobAge = now - (job.getStartedAt() != null ? job.getStartedAt() : job.getCreatedAt());

    if (shouldRecoverJob(job, jobAge)) {
      if (recoverJob(job)) {
        resultBuilder.incrementRecovered();
        LOG.info("Job {} has been marked for recovery (will resume processing)", job.getId());
      }
    } else if (hasFinishedProcessing(job)) {
      terminalizeUnpromotedJob(job, resultBuilder);
    } else {
      failAbandonedJob(job, resultBuilder);
    }
  }

  /**
   * Fail an orphaned job while holding the reindex lock, as {@link #recoverJob} and {@link
   * #terminalizeUnpromotedJob} do. The sweep runs on every server; the lock keeps it from acting on
   * a job at the same time as another server's sweep, or while a running reindex holds the lock. A
   * job it cannot lock now is checked again on the next sweep. See
   * ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.
   */
  private void failAbandonedJob(SearchIndexJob job, RecoveryResult.Builder resultBuilder) {
    String reason = describeAbandonment(job, System.currentTimeMillis());
    if (coordinator.tryAcquireReindexLock(job.getId())) {
      try {
        if (failJob(job, reason)) {
          resultBuilder.incrementFailed();
        }
      } finally {
        coordinator.releaseReindexLock(job.getId());
      }
    } else {
      LOG.info(
          "Not failing orphaned job {} yet: another server's sweep or a running reindex holds the "
              + "reindex lock; the next sweep checks it again",
          job.getId());
    }
  }

  /**
   * True when an orphaned job finished processing every partition but is not yet terminal — either
   * left RUNNING (the coordinator exited between the last partition completing and the completion
   * check) or stuck PROMOTING (the coordinator died during the promotion sweep). Such a job did its
   * work and must be terminalized, not failed as an abandoned crash. A RUNNING job must have at least
   * one partition, so one that never created any is not mistaken for finished.
   */
  private boolean hasFinishedProcessing(SearchIndexJob job) {
    boolean finished = job.getStatus() == IndexJobStatus.PROMOTING;
    if (job.getStatus() == IndexJobStatus.RUNNING) {
      List<SearchIndexPartition> partitions = coordinator.getPartitions(job.getId(), null);
      finished =
          !partitions.isEmpty() && partitions.stream().noneMatch(this::isPartitionOutstanding);
    }
    return finished;
  }

  private boolean isPartitionOutstanding(SearchIndexPartition partition) {
    PartitionStatus status = partition.getStatus();
    return status == PartitionStatus.PENDING || status == PartitionStatus.PROCESSING;
  }

  /**
   * Terminalize an orphaned job that finished processing but whose coordinator died before promotion
   * was confirmed. Takes the reindex lock, drives the job through the completion check (RUNNING ->
   * PROMOTING) and then marks it COMPLETED_WITH_ERRORS: promotion could not be verified from cold
   * recovery, so the staged indexes may not have been swapped onto their aliases and the run is not a
   * clean rebuild. This never marks a fully-processed job FAILED and it unblocks future reindexes.
   *
   * <p>It does not itself re-run promotion; recovering the staged indexes is a follow-up (rebuild the
   * context from {@code job.getStagedIndexMapping()} and run the finalizer).
   */
  private void terminalizeUnpromotedJob(SearchIndexJob job, RecoveryResult.Builder resultBuilder) {
    if (coordinator.tryAcquireReindexLock(job.getId())) {
      try {
        coordinator.markOrphanedJobCompletedWithErrors(job.getId());
        resultBuilder.incrementRecovered();
        LOG.info(
            "Job {} finished processing but its coordinator died before promotion completed; "
                + "terminalized as COMPLETED_WITH_ERRORS (staged indexes may be stale - re-run "
                + "reindex to refresh) instead of failing it as abandoned",
            job.getId());
      } finally {
        coordinator.releaseReindexLock(job.getId());
      }
    } else {
      LOG.warn(
          "Could not acquire lock to finalize orphaned job {}; another server may hold it",
          job.getId());
    }
  }

  /**
   * Determine if a job should be recovered or marked as failed.
   *
   * @param job The job to evaluate
   * @param jobAge Age of the job in milliseconds
   * @return true if job should be recovered
   */
  private boolean shouldRecoverJob(SearchIndexJob job, long jobAge) {
    // Don't recover very old jobs
    if (jobAge > RECOVERY_WINDOW_MS) {
      LOG.debug("Job {} is too old for recovery ({} ms)", job.getId(), jobAge);
      return false;
    }

    // Jobs in INITIALIZING state haven't started - just fail them
    if (job.getStatus() == IndexJobStatus.INITIALIZING) {
      LOG.debug("Job {} in INITIALIZING state - will be failed", job.getId());
      return false;
    }

    // Jobs in READY state can be recovered (haven't done any work yet)
    if (job.getStatus() == IndexJobStatus.READY) {
      return true;
    }

    if (job.getStatus() == IndexJobStatus.RUNNING) {
      List<SearchIndexPartition> pending =
          coordinator.getPartitions(job.getId(), PartitionStatus.PENDING);
      List<SearchIndexPartition> processing =
          coordinator.getPartitions(job.getId(), PartitionStatus.PROCESSING);

      return !pending.isEmpty() || !processing.isEmpty();
    }

    return false;
  }

  /**
   * Recover a job by making it available for processing.
   *
   * @param job The job to recover
   */
  private boolean recoverJob(SearchIndexJob job) {
    boolean lockAcquired = coordinator.tryAcquireReindexLock(job.getId());
    if (!lockAcquired) {
      LOG.warn(
          "Could not acquire lock for job {} during recovery - another server may have claimed it",
          job.getId());
      return false;
    }

    try {
      List<SearchIndexPartition> processing =
          coordinator.getPartitions(job.getId(), PartitionStatus.PROCESSING);

      for (SearchIndexPartition partition : processing) {
        resetPartitionForRetry(partition);
      }

      // Touch job.updatedAt so OrphanJobMonitor doesn't immediately re-detect it as orphaned.
      // Without this, the 10-min staleness check in isJobOrphaned() triggers on the next cycle
      // because neither participants nor partition workers update job.updatedAt.
      collectionDAO
          .searchIndexJobDAO()
          .touchJob(job.getId().toString(), System.currentTimeMillis());

      LOG.info(
          "Recovered job {}: reset {} processing partitions to pending, refreshed updatedAt",
          job.getId(),
          processing.size());
      return true;
    } finally {
      coordinator.releaseReindexLock(job.getId());
    }
  }

  /**
   * Reset a partition for retry by clearing its assignment.
   *
   * @param partition The partition to reset
   */
  private void resetPartitionForRetry(SearchIndexPartition partition) {
    resetPartition(partition, "Reset for recovery after server crash", true);
  }

  private void resetPartition(
      SearchIndexPartition partition, String reason, boolean countsAsRetry) {
    CollectionDAO.SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    partitionDAO.update(
        partition.getId().toString(),
        PartitionStatus.PENDING.name(),
        partition.getCursor(), // Keep cursor for resume
        partition.getProcessedCount(),
        partition.getSuccessCount(),
        partition.getFailedCount(),
        null, // Clear assigned server
        null, // Clear claimed at
        null, // Clear started at
        null, // Clear completed at
        System.currentTimeMillis(),
        reason,
        countsAsRetry ? partition.getRetryCount() + 1 : partition.getRetryCount());

    LOG.debug("Reset partition {} to PENDING: {}", partition.getId(), reason);
  }

  /**
   * Fails a job this server coordinates because the server is shutting down, with that as the
   * reason, instead of leaving the sweep to report it as abandoned ten minutes later. Frees the
   * lock so a new run can start at once.
   */
  public boolean failInterruptedJob(UUID jobId, String reason) {
    final boolean failed =
        coordinator
            .getJob(jobId)
            .filter(job -> !job.isTerminal())
            .map(job -> failJob(job, reason))
            .orElse(false);
    if (failed) {
      collectionDAO.searchReindexLockDAO().releaseLock(REINDEX_LOCK_KEY, jobId.toString());
    }
    return failed;
  }

  /**
   * Hands the partitions this server is processing for a job back to PENDING, keeping their
   * cursors, so a server still running the job claims them instead of waiting for them to go
   * stale. A graceful release does not count against the partition's retries.
   */
  public int releasePartitionsOf(UUID jobId, String releasingServerId) {
    final CollectionDAO.SearchIndexPartitionDAO partitionDAO =
        collectionDAO.searchIndexPartitionDAO();
    final long now = System.currentTimeMillis();
    final String reason = "Released by server " + releasingServerId + " on shutdown";
    int released = 0;
    for (SearchIndexPartition partition :
        coordinator.getPartitions(jobId, PartitionStatus.PROCESSING)) {
      if (releasingServerId.equals(partition.getAssignedServer())) {
        released +=
            partitionDAO.releaseIfProcessingBy(
                partition.getId().toString(), releasingServerId, now, reason);
      }
    }
    return released;
  }

  /**
   * Mark a job as failed, but only if nothing has written it since this sweep read it. The sweep
   * runs on every server, so a coordinator, a worker or another server's sweep may have moved the job
   * on in between; the write compares the status and updatedAt that were read, and the cleanup runs
   * only when it lands.
   *
   * @param job The job as this sweep read it
   * @param errorMessage Error message explaining the failure
   * @return true if the job was marked FAILED
   */
  private boolean failJob(SearchIndexJob job, String errorMessage) {
    long now = System.currentTimeMillis();
    boolean failed = markFailedIfUnchanged(job, errorMessage, now);
    if (failed) {
      collectionDAO.searchIndexPartitionDAO().cancelPendingPartitions(job.getId().toString());
      endInterruptedAppRuns(job, errorMessage, now);
      LOG.info("Marked job {} as FAILED: {}", job.getId(), errorMessage);
    } else {
      LOG.info(
          "Job {} changed after this sweep read it as {}; not failing it",
          job.getId(),
          job.getStatus());
    }
    return failed;
  }

  private boolean markFailedIfUnchanged(SearchIndexJob job, String errorMessage, long now) {
    JobSnapshot read =
        new JobSnapshot(job.getId().toString(), job.getStatus().name(), job.getUpdatedAt());
    int updated =
        collectionDAO
            .searchIndexJobDAO()
            .failIfUnchanged(read, finalCounts(job), now, errorMessage);
    return updated > 0;
  }

  private RecordCounts finalCounts(SearchIndexJob job) {
    CollectionDAO.SearchIndexPartitionDAO.AggregatedStatsRecord stats =
        collectionDAO.searchIndexPartitionDAO().getAggregatedStats(job.getId().toString());
    return stats != null
        ? new RecordCounts(stats.processedRecords(), stats.successRecords(), stats.failedRecords())
        : new RecordCounts(
            job.getProcessedRecords(), job.getSuccessRecords(), job.getFailedRecords());
  }

  /**
   * Ends the app run that owned the failed job so the UI shows FAILED instead of RUNNING;
   * OmAppJobListener.jobWasExecuted() is bypassed during recovery (no Quartz context). Only runs
   * that started before the job was created can own it. A later run, such as the one whose start
   * triggered this sweep, keeps running.
   */
  private void endInterruptedAppRuns(SearchIndexJob job, String errorMessage, long now) {
    try {
      collectionDAO
          .appExtensionTimeSeriesDao()
          .markRunningEntriesInterrupted(
              List.of(SEARCH_INDEX_APP_NAME),
              AppRunInterruption.failure(errorMessage),
              now,
              job.getCreatedAt());
    } catch (Exception e) {
      LOG.warn("Failed to update app_extension_time_series for failed job {}", job.getId(), e);
    }
  }

  /**
   * Result of the recovery process.
   */
  public record RecoveryResult(
      int expiredLocksCleanedUp,
      int orphanedJobsFound,
      int jobsRecovered,
      int jobsMarkedFailed,
      String error) {

    public boolean hasError() {
      return error != null && !error.isEmpty();
    }

    public static Builder builder() {
      return new Builder();
    }

    public static class Builder {
      private int expiredLocksCleanedUp;
      private int orphanedJobsFound;
      private int jobsRecovered;
      private int jobsMarkedFailed;
      private String error;

      public Builder expiredLocksCleanedUp(int count) {
        this.expiredLocksCleanedUp = count;
        return this;
      }

      public Builder orphanedJobsFound(int count) {
        this.orphanedJobsFound = count;
        return this;
      }

      public Builder incrementRecovered() {
        this.jobsRecovered++;
        return this;
      }

      public Builder incrementFailed() {
        this.jobsMarkedFailed++;
        return this;
      }

      public Builder error(String error) {
        this.error = error;
        return this;
      }

      public RecoveryResult build() {
        return new RecoveryResult(
            expiredLocksCleanedUp, orphanedJobsFound, jobsRecovered, jobsMarkedFailed, error);
      }
    }
  }
}
