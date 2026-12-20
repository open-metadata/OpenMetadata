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

import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.CompositeProgressListener;
import org.openmetadata.service.apps.bundles.searchIndex.ElasticSearchBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.EntityReindexContextMapper;
import org.openmetadata.service.apps.bundles.searchIndex.IndexingFailureRecorder;
import org.openmetadata.service.apps.bundles.searchIndex.OpenSearchBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexStopSignal;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingConfiguration;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingJobContext;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingMetrics;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingProgressListener;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.SearchIndexJobRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO.SearchIndexPartitionRecord;
import org.openmetadata.service.search.DefaultRecreateHandler;
import org.openmetadata.service.search.EntityReindexContext;
import org.openmetadata.service.search.RecreateIndexHandler;
import org.openmetadata.service.search.ReindexContext;

/**
 * Executor for distributed search index jobs.
 *
 * <p>This class orchestrates the distributed indexing process: - Creates or joins an existing job -
 * Claims and processes partitions in parallel - Coordinates with other servers via the database -
 * Reports progress via WebSocket
 *
 * <p>Includes robust handling for:
 * <ul>
 *   <li>Concurrent job prevention via distributed locking with refresh</li>
 *   <li>Server crash detection and partition reassignment</li>
 *   <li>Process crash recovery via startup checks</li>
 * </ul>
 */
@Slf4j
public class DistributedSearchIndexExecutor {

  /**
   * Set of job IDs currently being coordinated by this server. Used to prevent
   * DistributedJobParticipant from joining jobs that this server is coordinating.
   */
  private static final Set<UUID> COORDINATED_JOBS =
      java.util.Collections.synchronizedSet(new java.util.HashSet<>());

  /** Check if a job is being coordinated by this server. */
  public static boolean isCoordinatingJob(UUID jobId) {
    return COORDINATED_JOBS.contains(jobId);
  }

  /** Maximum number of concurrent partition workers per server */
  private static final int MAX_WORKER_THREADS =
      Math.min(10, Runtime.getRuntime().availableProcessors() * 2);

  /** Time to wait for workers to finish on shutdown */
  private static final long SHUTDOWN_TIMEOUT_SECONDS = 60;

  /** Interval for checking stale partitions */
  private static final long STALE_CHECK_INTERVAL_MS = 30000;

  /** Poll cadence while waiting for participant partitions to drain, so finishers reconcile promptly */
  private static final long DRAIN_WAIT_POLL_INTERVAL_MS = 2000;

  /** Interval for refreshing the distributed lock */
  private static final long LOCK_REFRESH_INTERVAL_MS = 60000;

  /** Interval for updating partition heartbeats */
  private static final long PARTITION_HEARTBEAT_INTERVAL_MS = 30000;

  /** A heartbeat write slower than this is reported: a saturated database delays it first. */
  private static final long SLOW_HEARTBEAT_MS = 5000;

  private static final long WORKER_RETRY_INITIAL_MS = 1000;
  private static final long WORKER_RETRY_MAX_MS = 30_000;
  private static final long WORKER_IDLE_WAIT_MS = 1000;

  /** Default cadence the orchestrator re-checks job state while waiting for workers to finish */
  private static final long DEFAULT_LATCH_POLL_INTERVAL_SECONDS = 15;

  private static final long DEFAULT_PARTICIPANT_DRAIN_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(30);

  // Generous backstop on how long this coordinator waits for participant-claimed partitions to
  // finish after it has drained its own, so every entity is promoted with a fully-built index
  // instead of being left on its stale pre-reindex index. The wait returns the moment the job goes
  // terminal, so a large value is free in the common case; it only bounds a wedged job (a dead
  // participant whose reclaimed partition no surviving worker re-claims), which is then left
  // in-flight for the orphan-job monitor to finalize rather than force-cancelled. Overridable in
  // tests.
  private volatile long participantDrainTimeoutMs = DEFAULT_PARTICIPANT_DRAIN_TIMEOUT_MS;

  private final CollectionDAO collectionDAO;
  private final DistributedSearchIndexCoordinator coordinator;
  private final JobRecoveryManager recoveryManager;
  // Set by a stop of the run and by this executor's own shutdown (e.g. a job that ended on another
  // server), so it is not the run's stop signal itself.
  private final AtomicBoolean stopped = new AtomicBoolean(false);
  // Makes "check stopped, then start the job" atomic against stop() setting the flag.
  private final Object startLock = new Object();
  private final String serverId;
  private final CompositeProgressListener listeners = new CompositeProgressListener();

  // Written by the reindex thread, read by stop() on the request thread that asked for the stop.
  @Getter private volatile SearchIndexJob currentJob;
  private DistributedJobStatsAggregator statsAggregator;
  private ExecutorService workerExecutor;
  private final Set<UUID> activePartitions = ConcurrentHashMap.newKeySet();
  private final List<PartitionWorker> activeWorkers = new ArrayList<>();
  private volatile Thread lockRefreshThread;
  // Set when execute() takes over the job; finishRun() releases the lock exactly once.
  private final AtomicBoolean runHoldsLock = new AtomicBoolean(false);
  // The reindex lock holder id the orchestrator took before its preflight, if any.
  private volatile UUID preflightLockHolder;
  // Set once execute() has started its workers; before that no entity can have been promoted.
  private volatile boolean indexingStarted;
  // Held from the moment the job row exists, so this server's sweep spares a job it is still
  // initializing; finishRun() ends it.
  private volatile LocalReindexRegistry.Registration coordinatorRegistration;
  // The first error that killed a worker; only it fails the job.
  private final AtomicReference<Throwable> workerDeath = new AtomicReference<>();
  private final AtomicInteger failedWorkers = new AtomicInteger();
  private volatile Thread partitionHeartbeatThread;
  private Thread staleReclaimerThread;

  /** Re-check cadence for {@link #awaitWorkers}; overridable in tests to keep them fast. */
  private long latchPollIntervalSeconds = DEFAULT_LATCH_POLL_INTERVAL_SECONDS;

  /** Cadence of {@link #runLockRefreshLoop}; overridable in tests to keep them fast. */
  private long lockRefreshIntervalMs = LOCK_REFRESH_INTERVAL_MS;

  /** How long a run may not move before its lock is left to lapse; overridable in tests. */
  private long progressStallMs = LocalReindexRegistry.PROGRESS_STALL_MS;

  // Written and read by the lock-refresh thread only, to log a stall once when it starts and ends.
  private boolean renewalPaused;

  /** Cadence of {@link #runPartitionHeartbeatLoop}; overridable in tests to keep them fast. */
  private long partitionHeartbeatIntervalMs = PARTITION_HEARTBEAT_INTERVAL_MS;

  // App context for WebSocket broadcasts
  private UUID appId;
  private Long appStartTime;

  // Notifier for alerting other servers when job starts
  private DistributedJobNotifier jobNotifier;

  // Job context for listener callbacks
  private ReindexingJobContext jobContext;

  // Failure recording
  private IndexingFailureRecorder failureRecorder;
  private BulkSink searchIndexSink;

  // Per-entity staged index promotion
  private EntityCompletionTracker entityTracker;
  private RecreateIndexHandler indexPromotionHandler;
  private ReindexContext stagedIndexContext;
  // The staged indexes the job's mapping lists, as this server last wrote it; at most one per
  // entity type.
  private final Map<String, String> publishedStagedIndexes = new HashMap<>();

  // Reader stats tracking (accumulated across all worker threads)
  private final AtomicLong coordinatorReaderSuccess = new AtomicLong(0);
  private final AtomicLong coordinatorReaderFailed = new AtomicLong(0);
  private final AtomicLong coordinatorReaderWarnings = new AtomicLong(0);
  private final AtomicInteger coordinatorPartitionsCompleted = new AtomicInteger(0);
  private final AtomicInteger coordinatorPartitionsFailed = new AtomicInteger(0);

  public DistributedSearchIndexExecutor(CollectionDAO collectionDAO) {
    this(collectionDAO, 10000, new ReindexStopSignal()); // Default partition size
  }

  public DistributedSearchIndexExecutor(
      CollectionDAO collectionDAO, int partitionSize, ReindexStopSignal stopSignal) {
    this.collectionDAO = collectionDAO;
    PartitionCalculator calculator = new PartitionCalculator(partitionSize, MAX_WORKER_THREADS);
    this.coordinator = new DistributedSearchIndexCoordinator(collectionDAO, calculator);
    this.recoveryManager = new JobRecoveryManager(collectionDAO, partitionSize);
    this.serverId = ServerIdentityResolver.getInstance().getServerId();
    // Last, once every field is set: if the run was already stopped, stop() runs right here.
    stopSignal.onStop(this::stop);
  }

  /**
   * Add a progress listener to receive callbacks during job execution.
   *
   * @param listener The progress listener to add
   * @return This executor for method chaining
   */
  public DistributedSearchIndexExecutor addListener(ReindexingProgressListener listener) {
    listeners.addListener(listener);
    return this;
  }

  /**
   * Remove a progress listener.
   *
   * @param listener The progress listener to remove
   * @return This executor for method chaining
   */
  public DistributedSearchIndexExecutor removeListener(ReindexingProgressListener listener) {
    listeners.removeListener(listener);
    return this;
  }

  /**
   * Get the number of registered listeners.
   *
   * @return The listener count
   */
  public int getListenerCount() {
    return listeners.getListenerCount();
  }

  /**
   * Set the app context for WebSocket broadcasts. This allows the stats aggregator to include the
   * correct app ID and start time so the frontend can match WebSocket updates to existing records.
   *
   * @param appId The application ID
   * @param startTime The job start time (as recorded in the app run record)
   */
  public void setAppContext(UUID appId, Long startTime) {
    this.appId = appId;
    this.appStartTime = startTime;
  }

  /**
   * Set the job notifier for alerting other servers when a job starts. Servers discover the job
   * through database polling.
   *
   * @param notifier The job notifier
   */
  public void setJobNotifier(DistributedJobNotifier notifier) {
    this.jobNotifier = notifier;
  }

  /**
   * Create and initialize a new distributed indexing job.
   *
   * @param entities Set of entity types to index
   * @param jobConfiguration The job configuration
   * @param createdBy User who initiated the job
   * @return The created job
   */
  public SearchIndexJob createJob(
      Set<String> entities,
      EventPublisherJob jobConfiguration,
      String createdBy,
      ReindexingConfiguration reindexConfig) {

    LOG.info("Creating distributed indexing job for {} entity types", entities.size());

    // First, check if there's already a blocking job (and try to recover orphaned ones)
    Optional<SearchIndexJob> blockingJob = recoveryManager.checkForBlockingJob();
    if (blockingJob.isPresent()) {
      SearchIndexJob blocker = blockingJob.get();
      throw new IllegalStateException(
          String.format(
              "Cannot start new reindexing job - another job is already %s: %s (started: %s)",
              blocker.getStatus().name().toLowerCase(),
              blocker.getId(),
              blocker.getStartedAt() != null
                  ? new java.util.Date(blocker.getStartedAt())
                  : "not started"));
    }

    UUID tempJobId = preflightLockHolder != null ? preflightLockHolder : UUID.randomUUID();
    if (!holdsStartLockOrAcquires(tempJobId)) {
      // Double-check for running jobs
      List<SearchIndexJob> runningJobs =
          coordinator.getRecentJobs(List.of(IndexJobStatus.RUNNING, IndexJobStatus.READY), 1);
      if (!runningJobs.isEmpty()) {
        throw new IllegalStateException(
            "A reindexing job is already running: " + runningJobs.getFirst().getId());
      }
      throw new IllegalStateException(
          "Failed to acquire reindex lock - another operation may be in progress");
    }

    UUID lockHolderId = tempJobId;
    try {
      // Create the job (pass reindexConfig so time-series date filtering is applied to totals)
      SearchIndexJob job =
          coordinator.createJob(entities, jobConfiguration, createdBy, reindexConfig);
      coordinatorRegistration =
          LocalReindexRegistry.register(job.getId(), LocalReindexRegistry.Role.COORDINATOR);
      claimReindexLock(tempJobId, job.getId());
      lockHolderId = job.getId();

      // Initialize partitions (with date filtering for time series entities)
      currentJob = initializePartitionsHoldingLock(job.getId(), reindexConfig);

      LOG.info(
          "Created job {} with {} total records across {} entity types",
          currentJob.getId(),
          currentJob.getTotalRecords(),
          entities.size());

      return currentJob;

    } catch (RuntimeException e) {
      coordinator.releaseReindexLock(lockHolderId);
      closeCoordinatorRegistration();
      throw e;
    }
  }

  /**
   * Moves the reindex lock from its placeholder id onto the job as soon as the job row exists. The
   * orphan sweep only counts a lock held under the job's own id as proof of a live coordinator, so a
   * job initialized under the placeholder looked abandoned and was failed mid-initialization. See
   * ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.
   */
  private void claimReindexLock(UUID tempJobId, UUID jobId) {
    if (!coordinator.transferReindexLock(tempJobId, jobId)) {
      // Lock was lost - another server may have started a job
      markJobAsFailed(jobId, "Failed to acquire lock - another job may be running");
      throw new IllegalStateException(
          "Failed to transfer reindex lock - another server may have started a conflicting job");
    }
  }

  /**
   * Builds the job's partitions while renewing the reindex lock and the job's updatedAt. Building
   * them walks every entity table and can outlast both the lock TTL and the orphan sweep's staleness
   * threshold. The renewal stops when this returns: {@link #execute} starts its own, and a run that
   * fails before reaching it must not keep the lock alive.
   */
  private SearchIndexJob initializePartitionsHoldingLock(
      UUID jobId, ReindexingConfiguration reindexConfig) {
    try {
      return initializePartitionsWithLockRenewal(jobId, reindexConfig);
    } catch (RuntimeException e) {
      failJobStillInitializing(jobId, e);
      throw e;
    }
  }

  private SearchIndexJob initializePartitionsWithLockRenewal(
      UUID jobId, ReindexingConfiguration reindexConfig) {
    Thread lockRenewal =
        Thread.ofVirtual()
            .name("reindex-init-lock-refresh-" + jobId.toString().substring(0, 8))
            .start(() -> runLockRefreshLoop(jobId));
    try {
      return coordinator.initializePartitions(jobId, reindexConfig);
    } finally {
      interruptAndJoin(lockRenewal, "init-lock-refresh");
    }
  }

  /**
   * The renewal kept the job's updatedAt fresh, so a job left INITIALIZING after its partitions
   * failed to build would look alive and block every new run for ten minutes, until the orphan sweep
   * failed it as abandoned. Record the real failure now, unless something else already ended the job.
   */
  private void failJobStillInitializing(UUID jobId, RuntimeException failure) {
    try {
      boolean stillInitializing =
          coordinator
              .getJob(jobId)
              .map(job -> job.getStatus() == IndexJobStatus.INITIALIZING)
              .orElse(false);
      if (stillInitializing) {
        String reason =
            failure.getMessage() != null
                ? failure.getMessage()
                : failure.getClass().getSimpleName();
        markJobAsFailed(jobId, "Failed to build partitions: " + reason);
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not mark job {} failed after its partitions failed to build", jobId, e);
    }
  }

  /**
   * Perform startup recovery to handle any orphaned jobs from previous crashes.
   *
   * @return Recovery result with details of what was recovered/failed
   */
  public JobRecoveryManager.RecoveryResult performStartupRecovery() {
    return recoveryManager.performStartupRecovery();
  }

  /**
   * Join an existing distributed job instead of creating a new one.
   *
   * @param jobId The job ID to join
   * @return The job, or empty if not found
   */
  public Optional<SearchIndexJob> joinJob(UUID jobId) {
    Optional<SearchIndexJob> jobOpt = coordinator.getJob(jobId);
    if (jobOpt.isPresent()) {
      currentJob = jobOpt.get();
      LOG.info("Server {} joined job {}", serverId, jobId);
    }
    return jobOpt;
  }

  /**
   * Execute the distributed indexing job.
   *
   * <p>This method: 1. Starts the job if in READY state 2. Claims and processes partitions until
   * none remain 3. Coordinates with other servers for load balancing
   *
   * @param bulkSink The sink for writing to search index
   * @param stagedIndexContext Context for staged index writes and promotion
   * @return Execution result with statistics
   */
  public ExecutionResult execute(
      BulkSink bulkSink, ReindexContext stagedIndexContext, ReindexingConfiguration reindexConfig) {

    if (currentJob == null) {
      throw new IllegalStateException("No job to execute - call createJob() or joinJob() first");
    }
    if (stagedIndexContext == null || stagedIndexContext.isEmpty()) {
      throw new IllegalArgumentException(
          "Staged index context is required for distributed reindexing");
    }

    UUID jobId = currentJob.getId();
    boolean startedJob;
    synchronized (startLock) {
      if (stopped.get()) {
        return endJobStoppedBeforeStart(jobId);
      }
      LOG.info("Server {} starting execution of job {}", serverId, jobId);
      startedJob = startJobIfReady(jobId);
    }

    if (currentJob.getStatus() != IndexJobStatus.RUNNING) {
      throw new IllegalStateException(
          "Job must be in RUNNING state to execute. Current: " + currentJob.getStatus());
    }
    runHoldsLock.set(true);

    ReindexingMetrics metrics = ReindexingMetrics.getInstance();
    Timer.Sample timerSample = null;
    if (metrics != null) {
      metrics.recordJobStarted();
      timerSample = metrics.startJobTimer();
    }

    final CountDownLatch workerLatch =
        startRunOrFailJob(jobId, startedJob, bulkSink, stagedIndexContext, reindexConfig);

    boolean drained = false;
    try {
      drained = awaitWorkers(workerLatch, jobId);
      if (drained) {
        LOG.info("All workers completed for job {}", jobId);
      } else {
        LOG.warn(
            "Workers did not all drain for job {}; orchestrator unwinding on terminal state",
            jobId);
      }

      // Ensure job completion is checked after all workers finish.
      // This handles the case where 0 partitions were created (e.g., all selected
      // entity types have 0 records), so no partition completion ever triggers the check.
      coordinator.checkAndUpdateJobCompletion(jobId);

      // Final reconciliation pass: catch ALL participant-server completions before
      // the stale-reclaimer is killed. Participant workers may have finished partitions
      // that were never reconciled by the stale-reclaimer's periodic loop.
      if (entityTracker != null && stagedIndexContext != null) {
        LOG.info("Running final DB reconciliation for job {}", jobId);
        List<SearchIndexPartition> allPartitions = coordinator.getPartitions(jobId, null);
        entityTracker.reconcileFromDatabase(allPartitions);
        LOG.info(
            "Final reconciliation complete - promoted entities: {}",
            entityTracker.getPromotedEntities());
      }

    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.warn("Execution interrupted for job {}", jobId);
    } finally {
      // Drive the job to a terminal state before the coordinator unwinds, so the strategy's
      // monitor returns and the finalizer promotes every staged index. Without this, a slow or
      // dead participant server's still-PROCESSING partition leaves the job RUNNING forever — the
      // finalizer never runs and the participant's entities silently keep serving their stale
      // pre-reindex indexes (surfacing as fielddata/nested mapping errors after an upgrade).
      try {
        driveJobToTerminalState(jobId, drained);
      } catch (Exception e) {
        LOG.warn("Error during job cleanup for job {}", jobId, e);
      }

      interruptAndJoin(staleReclaimerThread, "stale-reclaimer");
      // The lock-refresh thread keeps renewing the lock and updatedAt while the strategy promotes
      // the staged indexes; finishRun() stops it and releases the lock.
      interruptAndJoin(partitionHeartbeatThread, "partition-heartbeat");

      // Shutdown executor
      workerExecutor.shutdown();
      try {
        if (!workerExecutor.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
          workerExecutor.shutdownNow();
        }
      } catch (InterruptedException e) {
        workerExecutor.shutdownNow();
        Thread.currentThread().interrupt();
      }

      // Flush sink and wait for all pending bulk requests to complete
      try {
        if (searchIndexSink != null) {
          LOG.info("Flushing sink and waiting for pending requests");
          boolean completed = searchIndexSink.flushAndAwait(60);
          if (!completed) {
            LOG.warn("Sink flush timed out - some requests may not be reflected in final stats");
          }
        }
      } catch (Exception e) {
        LOG.error("Error flushing sink", e);
      }

      // Flush and close failure recorder before stats aggregator so failure count is available
      try {
        if (failureRecorder != null) {
          failureRecorder.close();
        }
      } catch (Exception e) {
        LOG.error("Error closing failure recorder", e);
      }

      // Clear failure callback from sink
      try {
        if (searchIndexSink != null) {
          searchIndexSink.setFailureCallback(null);
          searchIndexSink.setWriteBlockListener(null);
        }
      } catch (Exception e) {
        LOG.debug("Error clearing failure callback", e);
      }

      // Final stats broadcast and cleanup
      try {
        statsAggregator.forceUpdate();
        statsAggregator.stop();
      } catch (Exception e) {
        LOG.error("Error stopping stats aggregator", e);
      }

      try {
        if (metrics != null && timerSample != null) {
          SearchIndexJob finalJob = coordinator.getJob(jobId).orElse(null);
          recordTerminalMetric(
              metrics, timerSample, finalJob != null ? finalJob.getStatus() : null);
        }
      } catch (Exception e) {
        LOG.debug("Error recording metrics", e);
      }

      // Notify other servers that job has completed
      try {
        if (jobNotifier != null) {
          jobNotifier.notifyJobCompleted(jobId);
        }
      } catch (Exception e) {
        LOG.debug("Error notifying job completion", e);
      }

      // Restore default pool sizes
      resetPoolSizes(bulkSink);

      // Remove from coordinated jobs set
      COORDINATED_JOBS.remove(jobId);
      LOG.debug("Removed job {} from coordinated jobs set", jobId);
    }

    return finalResult(jobId);
  }

  /**
   * Starts the run's threads and workers. {@link #execute} owns the lock by now, so {@link
   * #failIfNotStarted} no longer ends the job: a step here that throws, such as reading the
   * partitions on a saturated database, fails it instead. Otherwise the job stayed RUNNING with
   * pending partitions that other servers could still claim and that nothing would promote.
   */
  private CountDownLatch startRunOrFailJob(
      UUID jobId,
      boolean startedJob,
      BulkSink bulkSink,
      ReindexContext stagedIndexContext,
      ReindexingConfiguration reindexConfig) {
    try {
      return startRun(jobId, startedJob, bulkSink, stagedIndexContext, reindexConfig);
    } catch (RuntimeException e) {
      abandonRunThatCouldNotStart(jobId, bulkSink, e);
      throw e;
    }
  }

  private CountDownLatch startRun(
      UUID jobId,
      boolean startedJob,
      BulkSink bulkSink,
      ReindexContext stagedIndexContext,
      ReindexingConfiguration reindexConfig) {
    // Notify other servers that a job has started so they can participate
    if (startedJob && jobNotifier != null && currentJob.getStatus() == IndexJobStatus.RUNNING) {
      jobNotifier.notifyJobStarted(jobId, "SEARCH_INDEX");
      LOG.info("Notified other servers about job {} via {}", jobId, jobNotifier.getType());
    }

    // Mark this job as being coordinated by this server (prevents participant from joining)
    COORDINATED_JOBS.add(jobId);
    LOG.debug("Marked job {} as coordinated by this server", jobId);

    // Create job context for listener callbacks
    jobContext = new DistributedJobContext(currentJob);

    // Notify listeners that job has started
    listeners.onJobStarted(jobContext);

    // Notify listeners with auto-tuned configuration
    if (reindexConfig != null) {
      listeners.onJobConfigured(jobContext, reindexConfig);
    }

    // Create stats aggregator with app context for proper WebSocket matching
    long statsInterval =
        reindexConfig.statsIntervalMs() > 0
            ? reindexConfig.statsIntervalMs()
            : DistributedJobStatsAggregator.DEFAULT_POLL_INTERVAL_MS;
    statsAggregator =
        new DistributedJobStatsAggregator(coordinator, jobId, appId, appStartTime, statsInterval);

    // Set up progress listener on stats aggregator
    if (listeners.getListenerCount() > 0) {
      statsAggregator.setProgressListener(listeners, jobContext);
    }

    statsAggregator.setBulkSink(bulkSink);
    statsAggregator.start();

    // Store sink reference for stats persistence
    this.searchIndexSink = bulkSink;

    // Initialize failure recorder
    this.failureRecorder = new IndexingFailureRecorder(collectionDAO, jobId.toString(), serverId);

    // Set up failure callback on the sink to record sink failures
    bulkSink.setFailureCallback(
        (entityType, entityId, entityFqn, errorMessage, stage) -> {
          if (failureRecorder != null) {
            if (stage == IndexingFailureRecorder.FailureStage.PROCESS) {
              failureRecorder.recordProcessFailure(entityType, entityId, entityFqn, errorMessage);
            } else {
              failureRecorder.recordSinkFailure(entityType, entityId, entityFqn, errorMessage);
            }
          }
        });
    bulkSink.setWriteBlockListener(reason -> stopOnWriteBlock(jobId, reason));

    // Stats are tracked per-entityType by StageStatsTracker in PartitionWorker
    // No need for redundant server-level stats persistence

    // Store staged index context for per-entity promotion
    this.stagedIndexContext = stagedIndexContext;

    // Initialize entity completion tracker for per-entity index promotion
    this.entityTracker = new EntityCompletionTracker(jobId);
    initializeEntityTracker(jobId);
    coordinator.setEntityCompletionTracker(entityTracker);

    // Start lock refresh thread to prevent lock expiration during long-running jobs
    lockRefreshThread =
        Thread.ofVirtual()
            .name("reindex-lock-refresh-" + jobId.toString().substring(0, 8))
            .start(() -> runLockRefreshLoop(jobId));

    // Start partition heartbeat thread to keep owned partitions alive
    partitionHeartbeatThread =
        Thread.ofVirtual()
            .name("reindex-partition-heartbeat-" + jobId.toString().substring(0, 8))
            .start(this::runPartitionHeartbeatLoop);
    LocalReindexRegistry.watchHeartbeatThreads(jobId, lockRefreshThread, partitionHeartbeatThread);

    // Apply CPU-budgeted pool sizes from auto-tune
    applyPoolSizes(reindexConfig, bulkSink);

    // Calculate worker threads from auto-tuned configuration
    int numWorkers = Math.min(Math.max(1, reindexConfig.consumerThreads()), MAX_WORKER_THREADS);
    LOG.info(
        "Distributed executor using {} workers, batch size {} (autoTune={})",
        numWorkers,
        reindexConfig.batchSize(),
        reindexConfig.autoTune());

    String jobIdShort = jobId.toString().substring(0, 8);
    workerExecutor =
        Executors.newFixedThreadPool(
            numWorkers,
            Thread.ofPlatform()
                .name("reindex-partition-worker-" + jobIdShort + "-", 0)
                .priority(Thread.MIN_PRIORITY)
                .factory());

    final AtomicLong totalSuccess = new AtomicLong(0);
    AtomicLong totalFailed = new AtomicLong(0);
    CountDownLatch workerLatch = new CountDownLatch(numWorkers);

    // Start worker threads that continuously claim and process partitions
    int batchSize = reindexConfig.batchSize();

    for (int i = 0; i < numWorkers; i++) {
      final int workerId = i;
      workerExecutor.submit(
          () -> {
            try {
              runWorkerLoop(
                  workerId,
                  bulkSink,
                  batchSize,
                  stagedIndexContext,
                  totalSuccess,
                  totalFailed,
                  reindexConfig);
            } catch (Error e) {
              onWorkerDied(jobId, workerId, e);
            } catch (RuntimeException e) {
              onWorkerFailed(jobId, workerId, e, numWorkers);
            } finally {
              workerLatch.countDown();
            }
          });
    }

    staleReclaimerThread =
        Thread.ofVirtual()
            .name("reindex-stale-reclaimer-" + jobId.toString().substring(0, 8))
            .start(() -> runStaleReclaimerLoop(jobId));

    indexingStarted = true;
    return workerLatch;
  }

  /** Whether {@link #execute} started its workers; until then no staged index was promoted. */
  public boolean indexingStarted() {
    return indexingStarted;
  }

  private void abandonRunThatCouldNotStart(UUID jobId, BulkSink bulkSink, RuntimeException cause) {
    LOG.error("Reindex job {} could not start on server {}", jobId, serverId, cause);
    failJobLogged(
        jobId,
        String.format("Reindex could not start on server %s: %s", serverId, cause.getMessage()));
    markStopped();
    interruptAndJoin(partitionHeartbeatThread, "partition-heartbeat");
    interruptAndJoin(staleReclaimerThread, "stale-reclaimer");
    Optional.ofNullable(workerExecutor).ifPresent(ExecutorService::shutdownNow);
    Optional.ofNullable(statsAggregator).ifPresent(DistributedJobStatsAggregator::stop);
    bulkSink.setFailureCallback(null);
    bulkSink.setWriteBlockListener(null);
    resetPoolSizes(bulkSink);
    COORDINATED_JOBS.remove(jobId);
  }

  /**
   * A worker that fails stops alone, and the others carry on. Once every worker has failed nothing
   * here will finish the job's partitions, and the run would wait for ever, so the job fails with
   * the last cause. A worker unwinding from a stop is not a failure of the run.
   */
  private void onWorkerFailed(UUID jobId, int workerId, RuntimeException cause, int workers) {
    LOG.error("Reindex worker {} for job {} exited on an exception", workerId, jobId, cause);
    if (failedWorkers.incrementAndGet() == workers && !stopped.get()) {
      failJobLogged(
          jobId,
          String.format(
              "Every reindex worker on server %s stopped on an error; the last one: %s",
              serverId, cause));
    }
  }

  private void failJobLogged(UUID jobId, String reason) {
    try {
      coordinator.failJob(jobId, reason);
    } catch (JdbiException e) {
      LOG.error("Could not fail job {} ({})", jobId, reason, e);
    }
  }

  /**
   * Creates the job under the reindex lock the caller took before its preflight, instead of taking
   * a new one. The preflight marks stale app runs stopped and deletes old failure records, so it
   * must not run while another server's trigger is starting a reindex.
   */
  public void useStartLock(UUID lockHolder) {
    this.preflightLockHolder = lockHolder;
  }

  private boolean holdsStartLockOrAcquires(UUID lockHolder) {
    return preflightLockHolder != null
        ? coordinator.refreshReindexLock(lockHolder)
        : coordinator.tryAcquireReindexLock(lockHolder);
  }

  /**
   * Fails a created job whose run never took over the reindex lock, and frees the lock. The
   * strategy calls this when anything between {@link #createJob} and the point where {@link
   * #execute} owns the lock fails: preparing the staged indexes, or starting the job on a saturated
   * database. Without it the job sat READY with its lock held, blocking every new run until the
   * lock expired. Does nothing once {@link #execute} owns the lock, which ends the job from then on.
   */
  public void failIfNotStarted(String reason) {
    final SearchIndexJob job = currentJob;
    if (job != null && !runHoldsLock.get()) {
      markJobAsFailed(job.getId(), reason);
      releaseLockLogged(job.getId(), "after a failed setup");
    }
  }

  /**
   * Stops renewing the reindex lock and the job's {@code updatedAt}, then releases the lock. The
   * strategy calls this from its {@code finally} once promotion is done, so a job whose staged
   * indexes are still being promoted keeps looking alive to every server's orphan sweep. Releases
   * the lock at most once, only if {@link #execute} took it over, and ends this server's
   * registration of the job.
   */
  public void finishRun() {
    final SearchIndexJob job = currentJob;
    if (job != null && runHoldsLock.compareAndSet(true, false)) {
      interruptAndJoin(lockRefreshThread, "lock-refresh");
      releaseLockLogged(job.getId(), "at the end of its run");
    }
    closeCoordinatorRegistration();
  }

  /**
   * Whether another run has taken the reindex lock from this one. After a stall the lock lapses,
   * the sweep fails the job and a new run may start, building indexes under the same names; this
   * run must then not promote, which moves aliases and deletes indexes by name. Renews the lock, or
   * takes it back when nothing else holds it. A lock that cannot be read is not reported as lost,
   * so a database blip does not leave a healthy run unpromoted. A run that never took the lock
   * over, such as one stopped before it started, does not touch it: {@link #finishRun} would not
   * release a lock taken here.
   */
  public boolean lostReindexLock() {
    final SearchIndexJob job = currentJob;
    boolean lost = false;
    if (job != null && runHoldsLock.get()) {
      try {
        lost =
            !coordinator.refreshReindexLock(job.getId())
                && !coordinator.tryAcquireReindexLock(job.getId());
      } catch (JdbiException e) {
        LOG.warn("Could not read the reindex lock of job {}; promoting as before", job.getId(), e);
      }
    }
    return lost;
  }

  /** Fails this run's job with {@code reason}, unless it has already ended. */
  public void failRun(String reason) {
    final SearchIndexJob job = currentJob;
    if (job != null) {
      failJobLogged(job.getId(), reason);
    }
  }

  private void releaseLockLogged(UUID jobId, String when) {
    try {
      coordinator.releaseReindexLock(jobId);
    } catch (JdbiException e) {
      LOG.warn("Could not release the reindex lock for job {} {}", jobId, when, e);
    }
  }

  private void closeCoordinatorRegistration() {
    final LocalReindexRegistry.Registration registration = coordinatorRegistration;
    coordinatorRegistration = null;
    if (registration != null) {
      registration.close();
    }
  }

  private boolean startJobIfReady(UUID jobId) {
    boolean ready = currentJob.getStatus() == IndexJobStatus.READY;
    if (ready) {
      coordinator.startJob(jobId);
      currentJob = coordinator.getJob(jobId).orElseThrow();
    }
    return ready;
  }

  /**
   * The run was stopped before this job started, possibly before {@link #createJob} had a job to
   * request a stop for. Starting it anyway would flip it to RUNNING with none of our workers on it:
   * peer servers then adopt it as an orphan and reindex what was just stopped, and nothing ever
   * finishes the app run. Stop it before it starts instead.
   */
  private ExecutionResult endJobStoppedBeforeStart(UUID jobId) {
    LOG.info("Stop was requested before job {} started; not starting it", jobId);
    if (!isJobTerminalOrStopping(jobId)) {
      coordinator.requestStop(jobId);
    }
    coordinator.releaseReindexLock(jobId);
    return finalResult(jobId);
  }

  private ExecutionResult finalResult(UUID jobId) {
    currentJob = coordinator.getJobWithAggregatedStats(jobId);
    return new ExecutionResult(
        currentJob.getStatus(),
        currentJob.getTotalRecords(),
        currentJob.getSuccessRecords(),
        currentJob.getFailedRecords(),
        currentJob.getStartedAt(),
        currentJob.getCompletedAt());
  }

  private void applyPoolSizes(ReindexingConfiguration config, BulkSink sink) {
    if (config.fieldFetchThreads() > 0) {
      EntityRepository.setFieldFetchPoolSize(config.fieldFetchThreads());
    }
    if (config.docBuildThreads() > 0) {
      if (sink instanceof OpenSearchBulkSink) {
        OpenSearchBulkSink.setDocBuildPoolSize(config.docBuildThreads());
      } else if (sink instanceof ElasticSearchBulkSink) {
        ElasticSearchBulkSink.setDocBuildPoolSize(config.docBuildThreads());
      }
    }
  }

  private void resetPoolSizes(BulkSink sink) {
    try {
      EntityRepository.resetFieldFetchPoolSize();
      if (sink instanceof OpenSearchBulkSink) {
        OpenSearchBulkSink.resetDocBuildPoolSize();
      } else if (sink instanceof ElasticSearchBulkSink) {
        ElasticSearchBulkSink.resetDocBuildPoolSize();
      }
    } catch (Exception e) {
      LOG.debug("Error resetting pool sizes", e);
    }
  }

  /**
   * Worker loop that continuously claims and processes partitions.
   */
  private void runWorkerLoop(
      int workerId,
      BulkSink bulkSink,
      int batchSize,
      ReindexContext stagedIndexContext,
      AtomicLong totalSuccess,
      AtomicLong totalFailed,
      ReindexingConfiguration reindexConfig) {

    LOG.info("Worker {} starting for job {}", workerId, currentJob.getId());
    final PartitionWorker worker =
        new PartitionWorker(
            coordinator, bulkSink, batchSize, stagedIndexContext, failureRecorder, reindexConfig);
    synchronized (activeWorkers) {
      activeWorkers.add(worker);
    }
    try {
      claimAndProcessUntilDone(workerId, worker, new WorkerTotals(totalSuccess, totalFailed));
    } finally {
      synchronized (activeWorkers) {
        activeWorkers.remove(worker);
      }
      LOG.debug("Worker {} exiting", workerId);
    }
  }

  private record WorkerTotals(AtomicLong success, AtomicLong failed) {}

  /**
   * Claims and processes partitions until none is left, the job ends, or the worker is stopped. A
   * database call that fails is retried with backoff instead of ending the worker: a worker that
   * gave up on a timeout left its partitions to nobody while the coordinator went on renewing the
   * job's lock, so the run waited for ever.
   */
  private void claimAndProcessUntilDone(int workerId, PartitionWorker worker, WorkerTotals totals) {
    long retryDelayMs = WORKER_RETRY_INITIAL_MS;
    boolean done = false;
    while (!done && !stopped.get()) {
      try {
        done = claimAndProcessNext(workerId, worker, totals);
        retryDelayMs = WORKER_RETRY_INITIAL_MS;
      } catch (JdbiException e) {
        LOG.warn(
            "Worker {} could not reach job {} in the database ({}); retrying in {} ms",
            workerId,
            currentJob.getId(),
            e.getMessage(),
            retryDelayMs);
        done = !pauseWorker(retryDelayMs);
        retryDelayMs = Math.min(WORKER_RETRY_MAX_MS, retryDelayMs * 2);
      }
    }
  }

  /** Returns whether the worker is done: the job ended, or every partition finished. */
  private boolean claimAndProcessNext(int workerId, PartitionWorker worker, WorkerTotals totals) {
    final SearchIndexJob job = coordinator.getJob(currentJob.getId()).orElse(null);
    final boolean jobOver =
        job == null || job.getStatus() == IndexJobStatus.STOPPING || job.isTerminal();
    boolean done = jobOver;
    if (jobOver) {
      LOG.info(
          "Worker {} stopping - job state: {}", workerId, job != null ? job.getStatus() : "null");
    } else {
      final Optional<SearchIndexPartition> partition =
          coordinator.claimNextPartition(currentJob.getId());
      if (partition.isPresent()) {
        processClaimed(workerId, worker, partition.get(), totals);
      } else {
        done = allPartitionsFinished(workerId) || !pauseWorker(WORKER_IDLE_WAIT_MS);
      }
    }
    return done;
  }

  /** Waits {@code millis}; returns false when the worker was interrupted, which ends it. */
  private static boolean pauseWorker(long millis) {
    boolean slept = true;
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      slept = false;
    }
    return slept;
  }

  private boolean allPartitionsFinished(int workerId) {
    final UUID jobId = currentJob.getId();
    final boolean finished =
        coordinator.getPartitions(jobId, PartitionStatus.PENDING).isEmpty()
            && coordinator.getPartitions(jobId, PartitionStatus.PROCESSING).isEmpty();
    if (finished) {
      LOG.info(
          "Worker {} exiting - all partitions complete (completed: {}, failed: {})",
          workerId,
          coordinator.getPartitions(jobId, PartitionStatus.COMPLETED).size(),
          coordinator.getPartitions(jobId, PartitionStatus.FAILED).size());
    }
    return finished;
  }

  private void processClaimed(
      int workerId, PartitionWorker worker, SearchIndexPartition partition, WorkerTotals totals) {
    LOG.info(
        "Worker {} processing partition {} for {}",
        workerId,
        partition.getId(),
        partition.getEntityType());
    activePartitions.add(partition.getId());
    try {
      final PartitionWorker.PartitionResult result = worker.processPartition(partition);
      totals.success().addAndGet(result.successCount());
      totals.failed().addAndGet(result.failedCount());
      coordinatorReaderSuccess.addAndGet(result.successCount());
      coordinatorReaderFailed.addAndGet(result.readerFailed());
      coordinatorReaderWarnings.addAndGet(result.readerWarnings());
      coordinatorPartitionsCompleted.incrementAndGet();
    } catch (RuntimeException e) {
      LOG.error(
          "Worker {} failed partition {} for {}: {}",
          workerId,
          partition.getId(),
          partition.getEntityType(),
          e.getMessage(),
          e);
    } finally {
      activePartitions.remove(partition.getId());
    }
  }

  /**
   * Periodically checks for and reclaims stale partitions.
   */
  private void runStaleReclaimerLoop(UUID jobId) {
    while (!stopped.get() && !Thread.currentThread().isInterrupted()) {
      try {
        Thread.sleep(STALE_CHECK_INTERVAL_MS);

        SearchIndexJob job = coordinator.getJob(jobId).orElse(null);
        if (job == null || job.isTerminal()) {
          break;
        }

        int reclaimed = coordinator.reclaimStalePartitions(jobId);
        if (reclaimed > 0) {
          LOG.info("Reclaimed {} stale partitions for job {}", reclaimed, jobId);
        }

        if (entityTracker != null) {
          List<SearchIndexPartition> allPartitions = coordinator.getPartitions(jobId, null);
          entityTracker.reconcileFromDatabase(allPartitions);
        }

      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      } catch (Exception e) {
        LOG.error("Error in stale reclaimer for job {}", jobId, e);
      }
    }
  }

  /**
   * Ensures the job reaches a terminal state as the coordinator unwinds. A STOPPING job force-cancels
   * its PROCESSING partitions (the user asked to stop). Otherwise, once this coordinator has drained
   * its own partitions ({@code drained}), any still-PROCESSING partitions belong to participant
   * servers: wait for them to finish so every entity completes and is promoted with a fully-built
   * index, never force-cancelling in-flight work (which would promote a partial index). The
   * stale-reclaimer runs alongside this wait, reconciling finished entities as their partitions land
   * and re-queuing stragglers a crashed participant abandoned. If the wait is exhausted - a wedged
   * job whose reclaimed work no surviving worker picks up - the partitions are left in-flight for the
   * orphan-job monitor to finalize rather than cancelled.
   */
  private void driveJobToTerminalState(UUID jobId, boolean drained) {
    SearchIndexJob state = coordinator.getJob(jobId).orElse(null);
    if (state != null && state.getStatus() == IndexJobStatus.STOPPING) {
      coordinator.forceCompleteProcessingPartitions(jobId);
    } else if (drained
        && !coordinator.getPartitions(jobId, PartitionStatus.PROCESSING).isEmpty()
        && !awaitProcessingComplete(jobId, participantDrainTimeoutMs)) {
      LOG.warn(
          "Job {} still has PROCESSING partitions after waiting {}ms for participant servers to "
              + "finish; leaving them in-flight rather than cancelling, so entities are promoted "
              + "with complete indexes once their partitions actually finish",
          jobId,
          participantDrainTimeoutMs);
    }
    coordinator.checkAndUpdateJobCompletion(jobId);
  }

  /**
   * Waits up to {@code timeoutMs} for the job's partitions to all finish processing (the job reaching
   * PROMOTING or a terminal state), reconciling entity completion each cycle so partitions finished
   * by participant servers are promoted as they land. Returns whether processing completed in time.
   */
  private boolean awaitProcessingComplete(UUID jobId, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    boolean processingComplete = isJobProcessingComplete(jobId);
    while (!processingComplete && !Thread.currentThread().isInterrupted()) {
      if (entityTracker != null) {
        entityTracker.reconcileFromDatabase(coordinator.getPartitions(jobId, null));
      }
      if (System.currentTimeMillis() >= deadline) {
        break;
      }
      sleepQuietly(Math.min(STALE_CHECK_INTERVAL_MS, DRAIN_WAIT_POLL_INTERVAL_MS));
      processingComplete = isJobProcessingComplete(jobId);
    }
    return processingComplete;
  }

  private boolean isJobProcessingComplete(UUID jobId) {
    SearchIndexJob job = coordinator.getJob(jobId).orElse(null);
    return job == null || job.isProcessingComplete();
  }

  private void sleepQuietly(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Records the timing metric for the run based on the job's status when {@code execute()} unwinds.
   * PROMOTING is the normal drained end-state - the strategy's promotion sweep flips it terminal
   * afterwards, outside this timer scope - so it counts as a completed run rather than a failure.
   */
  private void recordTerminalMetric(
      ReindexingMetrics metrics, Timer.Sample timerSample, IndexJobStatus finalStatus) {
    if (finalStatus == IndexJobStatus.COMPLETED
        || finalStatus == IndexJobStatus.COMPLETED_WITH_ERRORS
        || finalStatus == IndexJobStatus.PROMOTING) {
      metrics.recordJobCompleted(timerSample);
    } else if (finalStatus == IndexJobStatus.STOPPED) {
      metrics.recordJobStopped(timerSample);
    } else {
      metrics.recordJobFailed(timerSample);
    }
  }

  /**
   * Periodically refreshes the distributed lock to prevent expiration during long-running jobs.
   *
   * <p>This ensures that if a job runs longer than the lock timeout, the lock is refreshed
   * and other servers won't mistakenly think the lock is abandoned.
   */
  private void runLockRefreshLoop(UUID jobId) {
    final RunProgressWatch progressWatch = new RunProgressWatch(progressStallMs);
    while (!stopped.get() && !Thread.currentThread().isInterrupted()) {
      long started = 0;
      try {
        Thread.sleep(lockRefreshIntervalMs);
        started = System.currentTimeMillis();

        // Every database call here goes through the control plane, so the reindex's own reads on
        // the request pool cannot hold up the proof that the job is alive.
        ReindexControlPlane controlPlane = ReindexControlPlane.of(collectionDAO);
        SearchIndexJobRecord job = controlPlane.jobDAO().findById(jobId.toString());
        if (job == null || IndexJobStatus.valueOf(job.status()).isTerminal()) {
          LOG.debug("Lock refresh loop exiting - job {} is terminal or not found", jobId);
          break;
        }

        if (runHasStalled(jobId, controlPlane, progressWatch, started)) {
          LOG.debug("Not renewing the reindex lock of stalled job {}", jobId);
        } else if (coordinator.refreshReindexLock(jobId)) {
          LOG.debug("Refreshed reindex lock for job {}", jobId);
          controlPlane.jobDAO().touchJob(jobId.toString(), System.currentTimeMillis());
          warnIfSlow("Renewing the reindex lock", jobId, started);
        } else {
          LOG.warn("Failed to refresh reindex lock for job {} - lock may have been stolen", jobId);
          // Mark the job as failed since we lost the lock
          markJobAsFailedDueToLostLock(jobId);
          stop();
          break;
        }

      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      } catch (Exception e) {
        LOG.error(
            "Error refreshing lock for job {} after {} ms; retrying in {} ms",
            jobId,
            System.currentTimeMillis() - started,
            lockRefreshIntervalMs,
            e);
      } catch (Error e) {
        LOG.error("Reindex lock refresh for job {} stopped by an error", jobId, e);
        throw e;
      }
    }
  }

  /**
   * Whether the run has made no progress on any server for {@link #progressStallMs}; its lock and
   * heartbeat are then left to lapse so the orphan sweep can fail it. Only a run that {@link
   * #execute} owns is judged, since building partitions moves no count. A count that cannot be read
   * counts as progress, so a slow database alone never stops the renewal.
   */
  private boolean runHasStalled(
      UUID jobId, ReindexControlPlane controlPlane, RunProgressWatch watch, long now) {
    boolean stalled = false;
    if (runHoldsLock.get()) {
      try {
        final SearchIndexPartitionDAO.AggregatedStatsRecord stats =
            controlPlane.partitionDAO().getAggregatedStats(jobId.toString());
        final long localProgressAt =
            LocalReindexRegistry.activity(jobId)
                .map(LocalReindexRegistry.Activity::lastProgressAt)
                .orElse(Long.MIN_VALUE);
        stalled = watch.stalled(stats == null ? 0 : stats.processedRecords(), localProgressAt, now);
      } catch (JdbiException e) {
        LOG.debug("Could not read the progress of job {}; renewing its lock", jobId, e);
      }
    }
    logStallChange(jobId, stalled);
    return stalled;
  }

  private void logStallChange(UUID jobId, boolean stalled) {
    if (stalled && !renewalPaused) {
      LOG.error(
          "Job {} has made no progress on any server for {} min; no longer renewing its lock and "
              + "heartbeat, so the orphan sweep can fail it",
          jobId,
          TimeUnit.MILLISECONDS.toMinutes(progressStallMs));
    } else if (!stalled && renewalPaused) {
      LOG.info("Job {} is making progress again; renewing its lock and heartbeat", jobId);
    }
    renewalPaused = stalled;
  }

  private static void warnIfSlow(String operation, UUID jobId, long startedAt) {
    long elapsed = System.currentTimeMillis() - startedAt;
    if (elapsed > SLOW_HEARTBEAT_MS) {
      LOG.warn(
          "{} for job {} took {} ms; the database may be saturated, and the orphan sweep fails a "
              + "job whose heartbeat stays stale for 10 minutes",
          operation,
          jobId,
          elapsed);
    }
  }

  /**
   * Periodically updates heartbeats for partitions being processed by this server.
   *
   * <p>This ensures that if a partition takes a long time to process (but is still active),
   * other servers won't reclaim it as stale.
   */
  private void runPartitionHeartbeatLoop() {
    while (!stopped.get() && !Thread.currentThread().isInterrupted()) {
      try {
        Thread.sleep(partitionHeartbeatIntervalMs);

        // Get all processing partitions assigned to this server
        if (currentJob == null || currentJob.isTerminal()) {
          break;
        }
        UUID jobId = currentJob.getId();

        long started = System.currentTimeMillis();
        SearchIndexPartitionDAO partitionDAO = ReindexControlPlane.of(collectionDAO).partitionDAO();
        List<SearchIndexPartitionRecord> processing =
            partitionDAO.findByJobIdAndStatus(jobId.toString(), PartitionStatus.PROCESSING.name());

        int updated = 0;
        long now = System.currentTimeMillis();
        for (SearchIndexPartitionRecord partition : processing) {
          if (serverId.equals(partition.assignedServer())
              && activePartitions.contains(UUID.fromString(partition.id()))) {
            partitionDAO.updateHeartbeat(partition.id(), now);
            updated++;
          }
        }

        if (updated > 0) {
          LOG.debug("Updated heartbeats for {} partitions", updated);
        }
        warnIfSlow("Heartbeating partitions", jobId, started);

      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      } catch (Exception e) {
        LOG.error("Error updating partition heartbeats", e);
      } catch (Error e) {
        LOG.error("Partition heartbeats stopped by an error", e);
        throw e;
      }
    }
  }

  public IndexingFailureRecorder getFailureRecorder() {
    return failureRecorder;
  }

  /**
   * Mark a job as failed with a custom error message.
   *
   * @param jobId The job ID
   * @param errorMessage The error message
   */
  private void markJobAsFailed(UUID jobId, String errorMessage) {
    try {
      CollectionDAO.SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
      CollectionDAO.SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

      CollectionDAO.SearchIndexPartitionDAO.AggregatedStatsRecord stats =
          partitionDAO.getAggregatedStats(jobId.toString());

      long now = System.currentTimeMillis();

      jobDAO.update(
          jobId.toString(),
          IndexJobStatus.FAILED.name(),
          stats != null ? stats.processedRecords() : 0,
          stats != null ? stats.successRecords() : 0,
          stats != null ? stats.failedRecords() : 0,
          null,
          null,
          now,
          now,
          errorMessage);

      partitionDAO.cancelPendingPartitions(jobId.toString());

      LOG.error("Job {} marked as FAILED: {}", jobId, errorMessage);
    } catch (Exception e) {
      LOG.error("Error marking job {} as failed", jobId, e);
    }
  }

  /**
   * Wait for all workers to finish, re-checking job state on each poll so the orchestrator
   * thread cannot hang indefinitely on {@code workerLatch.await()}.
   *
   * <p>A healthy reindex can legitimately run for hours, so there is no wall-clock cap: while the
   * job keeps progressing it is never terminal and this simply keeps waiting. But once the job
   * reaches a terminal/STOPPING state (lock lost, stop requested, or recovered/failed by another
   * pod), a worker wedged inside a single partition on an unresponsive search backend would
   * otherwise never count down the latch — leaving the Quartz execution thread stuck and blocking
   * every retrigger with "Job is already running". On terminal state we force {@link #stop()}
   * (which interrupts wedged workers via {@code shutdownNow}) and return; the caller's {@code
   * finally} performs the bounded drain ({@code awaitTermination} + sink flush).
   *
   * @return {@code true} if all workers drained normally, {@code false} if the orchestrator
   *     force-unwound because the job reached a terminal/STOPPING state first
   */
  private boolean awaitWorkers(CountDownLatch workerLatch, UUID jobId) throws InterruptedException {
    boolean drained = false;
    boolean done = false;
    while (!done) {
      drained = workerLatch.await(latchPollIntervalSeconds, TimeUnit.SECONDS);
      if (drained) {
        done = true;
      } else if (isJobTerminalOrStopping(jobId)) {
        LOG.warn(
            "Job {} is terminal/stopping but workers have not drained; forcing executor "
                + "shutdown so the orchestrator can unwind",
            jobId);
        stop();
        done = true;
      }
    }
    return drained;
  }

  /**
   * Whether the job has reached a terminal/STOPPING state. A read failure is treated as
   * non-terminal so a transient DB blip during polling keeps the orchestrator waiting rather than
   * tearing down an otherwise-healthy multi-hour reindex; the wedge unwinds on the next clean poll.
   */
  private boolean isJobTerminalOrStopping(UUID jobId) {
    boolean terminal;
    try {
      SearchIndexJob job = coordinator.getJob(jobId).orElse(null);
      terminal = job == null || job.isTerminal() || job.getStatus() == IndexJobStatus.STOPPING;
    } catch (Exception e) {
      LOG.warn("Could not read job {} state while awaiting workers; will keep waiting", jobId, e);
      terminal = false;
    }
    return terminal;
  }

  /**
   * A worker loop ended on an Error, such as an OutOfMemoryError. The task runs inside an executor
   * whose Future nobody reads, so without this the error vanished and the job sat RUNNING until the
   * sweep called it abandoned. Fail the job with the cause and stop the run.
   */
  private void onWorkerDied(UUID jobId, int workerId, Error cause) {
    LOG.error("Reindex worker {} for job {} died", workerId, jobId, cause);
    if (workerDeath.compareAndSet(null, cause)) {
      markJobAsFailed(
          jobId,
          String.format("Reindex worker died on server %s: %s", serverId, String.valueOf(cause)));
      stop();
    }
  }

  /**
   * The cluster refused this run's writes, and would refuse the rest too. Fail the job with the
   * block as its cause and stop, instead of letting every remaining bulk spend its retries first.
   */
  private void stopOnWriteBlock(UUID jobId, String blockReason) {
    try {
      coordinator.failJob(jobId, ReindexWriteBlock.jobError(serverId, blockReason));
    } catch (JdbiException e) {
      LOG.error("Could not fail job {} after a search cluster write block", jobId, e);
    } finally {
      stop();
    }
  }

  /**
   * Whether any server stopped this run on a write block: this server's sink knows at once, and
   * another server's block is read from the job.
   */
  private boolean isStoppedByWriteBlock() {
    final BulkSink sink = searchIndexSink;
    return (sink != null && sink.writeBlockReason() != null) || isJobFailedByWriteBlock();
  }

  private boolean isJobFailedByWriteBlock() {
    final SearchIndexJob job = currentJob;
    boolean failedByBlock = false;
    if (job != null) {
      try {
        failedByBlock =
            coordinator
                .getJob(job.getId())
                .map(ReindexWriteBlock::isWriteBlockFailure)
                .orElse(false);
      } catch (JdbiException e) {
        LOG.warn("Could not read job {} before promoting an entity", job.getId(), e);
      }
    }
    return failedByBlock;
  }

  private void markJobAsFailedDueToLostLock(UUID jobId) {
    markJobAsFailed(
        jobId, "Lost distributed lock - another server may have taken over or lock expired");
  }

  private static final long THREAD_JOIN_TIMEOUT_MS = 5000;

  private void interruptAndJoin(Thread thread, String name) {
    if (thread == null) {
      return;
    }
    thread.interrupt();
    try {
      thread.join(THREAD_JOIN_TIMEOUT_MS);
      if (thread.isAlive()) {
        LOG.warn(
            "Thread {} did not terminate within {}ms after interrupt",
            name,
            THREAD_JOIN_TIMEOUT_MS);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Request to stop the current job execution.
   */
  public void stop() {
    if (markStopped()) {
      LOG.info("Stop requested for distributed executor");

      // Interrupt lock-refresh and heartbeat threads first so they cannot flip
      // the job back to RUNNING or extend the lock TTL after requestStop() is called.
      interruptAndJoin(lockRefreshThread, "lock-refresh");
      interruptAndJoin(partitionHeartbeatThread, "partition-heartbeat");

      // Stop all active workers
      synchronized (activeWorkers) {
        for (PartitionWorker worker : activeWorkers) {
          worker.stop();
        }
      }

      // Request job stop via coordinator
      if (currentJob != null) {
        coordinator.requestStop(currentJob.getId());
      }

      // Forcibly interrupt blocked worker threads. {@code worker.stop()} above only sets a
      // boolean — workers parked inside the bulk-sink semaphore, a slow {@code
      // initializeKeysetCursor} DB query, or {@code waitForSinkOperations} (5-minute deadline)
      // won't observe that flag for a long time. {@code shutdownNow} sends Thread.interrupt()
      // to every running task so the existing InterruptedException catch blocks unwind quickly
      // and {@code workerLatch} can count down. Without this the user-clicked Stop is invisible
      // for minutes, the aggregator keeps broadcasting stale state, and the UI stays "Running".
      if (workerExecutor != null && !workerExecutor.isShutdown()) {
        workerExecutor.shutdownNow();
      }
    }
  }

  /** Returns whether this call is the one that stopped the executor. */
  private boolean markStopped() {
    synchronized (startLock) {
      return stopped.compareAndSet(false, true);
    }
  }

  /**
   * Check if stop has been requested.
   *
   * @return true if stop was requested
   */
  public boolean isStopped() {
    return stopped.get();
  }

  /**
   * Get fresh job stats from the database.
   *
   * <p>Unlike getCurrentJob() which returns a cached reference, this method queries the database
   * for the latest aggregated statistics.
   *
   * @return The job with current aggregated stats, or null if no job is active
   */
  public SearchIndexJob getJobWithFreshStats() {
    if (currentJob == null) {
      return null;
    }
    return coordinator.getJobWithAggregatedStats(currentJob.getId());
  }

  /**
   * Get the entity completion tracker for checking which entities have been promoted.
   *
   * @return The entity completion tracker, or null if not initialized
   */
  public EntityCompletionTracker getEntityTracker() {
    return entityTracker;
  }

  /**
   * Flip the job from PROMOTING to its terminal status after the strategy's promotion sweep. Thin
   * delegate to the coordinator so the strategy does not reach past the executor.
   */
  public void markPromotionComplete(UUID jobId, boolean allPromoted) {
    coordinator.markPromotionComplete(jobId, allPromoted);
  }

  /** As {@link #markPromotionComplete(UUID, boolean)}, naming the entities left unpromoted. */
  public void markPromotionComplete(
      UUID jobId, boolean allPromoted, Set<String> unpromotedEntities) {
    coordinator.markPromotionComplete(jobId, allPromoted, unpromotedEntities);
  }

  /**
   * Update the staged index mapping for the current job. This mapping tells participant servers
   * which staged index to write to for each entity type during index recreation.
   *
   * @param stagedIndexMapping Map of entity type to staged index name
   */
  public void updateStagedIndexMapping(Map<String, String> stagedIndexMapping) {
    if (currentJob == null) {
      LOG.warn("Cannot update staged index mapping - no current job");
      return;
    }
    synchronized (publishedStagedIndexes) {
      coordinator.updateStagedIndexMapping(currentJob.getId(), stagedIndexMapping);
      publishedStagedIndexes.clear();
      publishedStagedIndexes.putAll(stagedIndexMapping);
    }
  }

  /**
   * Takes an entity out of the job's staged-index mapping once its staged index was promoted or
   * dropped, so the other servers stop writing to it at their next routing refresh. Only the
   * server that retired an index knew of it, so until the run ended the others went on writing
   * each edit twice to the now-live index, or into a re-created copy of a dropped one.
   */
  public void retireStagedIndex(String entityType) {
    final SearchIndexJob job = currentJob;
    synchronized (publishedStagedIndexes) {
      if (job != null && publishedStagedIndexes.remove(entityType) != null) {
        publishStagedIndexes(job.getId());
      }
    }
  }

  private void publishStagedIndexes(UUID jobId) {
    try {
      coordinator.updateStagedIndexMapping(jobId, Map.copyOf(publishedStagedIndexes));
    } catch (JdbiException e) {
      LOG.warn(
          "Could not remove a retired staged index from job {}; other servers keep writing to it "
              + "until the run ends",
          jobId,
          e);
    }
  }

  /** Publishes the entity types participants rewrite in their live index. */
  public void updateInPlaceIndexMapping(Map<String, String> inPlaceIndexMapping) {
    if (currentJob == null) {
      LOG.warn("Cannot update in-place index mapping - no current job");
      return;
    }
    coordinator.updateInPlaceIndexMapping(currentJob.getId(), inPlaceIndexMapping);
  }

  /**
   * Initialize the entity completion tracker with partition counts and promotion callback.
   */
  private void initializeEntityTracker(UUID jobId) {
    // Count partitions per entity
    Map<String, Integer> partitionCountByEntity = new HashMap<>();
    List<SearchIndexPartition> allPartitions = coordinator.getPartitions(jobId, null);
    for (SearchIndexPartition p : allPartitions) {
      partitionCountByEntity.merge(p.getEntityType(), 1, Integer::sum);
    }

    // Initialize tracking for each entity
    for (Map.Entry<String, Integer> entry : partitionCountByEntity.entrySet()) {
      entityTracker.initializeEntity(entry.getKey(), entry.getValue());
    }

    LOG.info(
        "Initialized entity tracker for job {} with {} entity types: {}",
        jobId,
        partitionCountByEntity.size(),
        partitionCountByEntity);

    if (partitionCountByEntity.isEmpty()) {
      LOG.info("No partitions found for job {}; finalizer will promote staged indexes", jobId);
      return;
    }

    if (stagedIndexContext == null || stagedIndexContext.isEmpty()) {
      throw new IllegalStateException("Staged index context is required for entity promotion");
    }
    indexPromotionHandler = Entity.getSearchRepository().createReindexHandler();
    // Wire job configuration so applyLiveServingSettings can revert bulk-build overrides
    // (refresh=-1, replicas=0, async translog) before the per-entity alias swap.
    if (indexPromotionHandler instanceof DefaultRecreateHandler defaultHandler
        && currentJob != null
        && currentJob.getJobConfiguration() != null) {
      defaultHandler.withJobData(currentJob.getJobConfiguration());
    }
    entityTracker.setOnEntityComplete(this::promoteEntityIndex);
    LOG.info(
        "Per-entity promotion callback set for job {} (staged index entities={})",
        jobId,
        stagedIndexContext.getEntities());
  }

  /**
   * Promote a single entity's index when all its partitions complete. An entity with failed
   * records is left to the end-of-job finalizer, which judges its success ratio from the job's
   * stats before deciding whether its staged index may replace the one users search.
   */
  private boolean promoteEntityIndex(String entityType, boolean success) {
    if (!success) {
      LOG.debug(
          "Deferring promotion of '{}' with failed records to the job's finalizer", entityType);
      return false;
    }
    if (indexPromotionHandler == null || stagedIndexContext == null) {
      LOG.warn(
          "Cannot promote index for entity '{}' - no index promotion handler or staged context",
          entityType);
      return false;
    }

    if (stagedIndexContext.getStagedIndex(entityType).isEmpty()) {
      LOG.debug("No staged index for entity '{}', skipping promotion", entityType);
      return true;
    }
    if (lostReindexLock()) {
      LOG.warn(
          "Not promoting '{}': another reindex holds the reindex lock and builds the same indexes",
          entityType);
      // Left registered, this server's routing would outrank the new run's and keep its live
      // writes on an index nothing will promote. The index itself is left for the cleanup.
      stagedIndexContext
          .getStagedIndex(entityType)
          .ifPresent(
              staged -> Entity.getSearchRepository().unregisterStagedIndex(entityType, staged));
      return false;
    }
    EntityReindexContext entityContext =
        EntityReindexContextMapper.fromStagedContext(stagedIndexContext, entityType);
    entityContext.setStoppedByWriteBlock(isStoppedByWriteBlock());

    boolean promoted = false;
    try {
      LOG.debug(
          "Promoting entity '{}': success={}, canonicalIndex={}, stagedIndex={}",
          entityType,
          success,
          entityContext.getCanonicalIndex(),
          entityContext.getStagedIndex());

      if (indexPromotionHandler instanceof DefaultRecreateHandler defaultHandler) {
        LOG.info("Promoting index for entity '{}' (success={})", entityType, success);
        promoted = defaultHandler.promoteEntityIndex(entityContext, success);
      } else {
        promoted = indexPromotionHandler.finalizeReindex(entityContext, success);
      }
    } catch (Exception e) {
      LOG.error("Failed to promote index for entity '{}'", entityType, e);
    }
    if (promoted) {
      retireStagedIndex(entityType);
    }
    return promoted;
  }

  /**
   * Result of job execution.
   */
  public record ExecutionResult(
      IndexJobStatus status,
      long totalRecords,
      long successRecords,
      long failedRecords,
      Long startedAt,
      Long completedAt) {

    public double getSuccessRate() {
      if (totalRecords == 0) return 0.0;
      return (successRecords * 100.0) / totalRecords;
    }

    public long getDurationMs() {
      if (startedAt == null || completedAt == null) return 0;
      return completedAt - startedAt;
    }
  }
}
