package org.openmetadata.service.jobs;

import io.dropwizard.lifecycle.Managed;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.socket.WebSocketManager;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PerRequestContextCleaner;

@Slf4j
public class GenericBackgroundWorker implements Managed {

  private static final int INITIAL_BACKOFF_SECONDS = 1;
  private static final int MAX_BACKOFF_SECONDS = 600; // 10 minutes
  public static final int NO_JOB_SLEEP_SECONDS = 10; // Sleep if no jobs are available
  // A single long-running job (e.g. a recursive CSV export of a large service)
  // must not head-of-line-block every other queued job, so jobs execute on a
  // small pool. Jobs are claimed atomically before submission, which also
  // prevents double execution across pool threads and across servers.
  public static final int WORKER_POOL_SIZE = 3;

  static final Duration RUNNING_JOB_STALE_AFTER = Duration.ofMinutes(5);

  // Keep this comfortably below RUNNING_JOB_STALE_AFTER so cleanup cannot claim work owned by a
  // live server.
  private static final long HEARTBEAT_SECONDS = 60L;

  private static final Set<GenericBackgroundWorker> ACTIVE_WORKERS = ConcurrentHashMap.newKeySet();

  private final JobDAO jobDao;
  private final JobHandlerRegistry handlerRegistry;
  private final Semaphore workerSlots = new Semaphore(WORKER_POOL_SIZE);
  private final Semaphore wakeSignal = new Semaphore(0);
  private final AtomicInteger memoryJobsInFlight = new AtomicInteger();
  private final AtomicBoolean resultScopeJobInFlight = new AtomicBoolean();
  // Bounded by WORKER_POOL_SIZE — a job is added when claimed and removed when it finishes.
  private final Set<Long> inFlightJobIds = ConcurrentHashMap.newKeySet();
  private volatile boolean running = true;
  private Thread pollerThread;
  private ExecutorService workerPool;
  private ScheduledExecutorService heartbeatScheduler;

  public GenericBackgroundWorker(JobDAO jobDao, JobHandlerRegistry handlerRegistry) {
    this.jobDao = jobDao;
    this.handlerRegistry = handlerRegistry;
  }

  @Override
  public void start() {
    LOG.info("Starting background job worker with {} executor threads", WORKER_POOL_SIZE);
    running = true;
    workerPool = createWorkerPool();
    heartbeatScheduler = createHeartbeatScheduler();
    pollerThread = new Thread(this::runWorker, "background-job-poller");
    pollerThread.setDaemon(true);
    ACTIVE_WORKERS.add(this);
    try {
      pollerThread.start();
    } catch (final Throwable failure) {
      ACTIVE_WORKERS.remove(this);
      throw failure;
    }
  }

  // Wakes idle pollers on this node so newly enqueued jobs run without waiting for the 10s poll
  // timeout. Cross-node jobs are still picked up by the periodic poll
  // (ADR:2026-12-19-background-workers-wake-on-enqueue-after-commit-and-initial-reads).
  public static void notifyJobEnqueued() {
    for (final GenericBackgroundWorker worker : ACTIVE_WORKERS) {
      worker.wake();
    }
  }

  void wake() {
    if (wakeSignal.availablePermits() == 0) {
      wakeSignal.release();
    }
  }

  private ScheduledExecutorService createHeartbeatScheduler() {
    ScheduledExecutorService scheduler =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "background-job-heartbeat");
              thread.setDaemon(true);
              return thread;
            });
    scheduler.scheduleWithFixedDelay(
        this::heartbeatInFlightJobs, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    return scheduler;
  }

  // Tells the cluster these jobs still have a live owner. Without it a long export
  // that reports no progress for a while — the gather phase of a large recursive
  // export, say — would look orphaned and be failed out from under itself.
  private void heartbeatInFlightJobs() {
    try {
      touchInFlightJobs();
    } catch (Throwable failure) {
      // A scheduled task that throws is never run again, so an Error must not escape.
      logSurvivedFailure("Failed to heartbeat background jobs", failure);
    }
  }

  private void touchInFlightJobs() {
    long now = System.currentTimeMillis();
    for (Long jobId : inFlightJobIds) {
      try {
        jobDao.touchJob(jobId, now);
      } catch (Exception e) {
        LOG.warn("Failed to heartbeat background job {}", jobId, e);
      }
    }
  }

  @Override
  public void stop() {
    running = false;
    ACTIVE_WORKERS.remove(this);
    wake();
    if (heartbeatScheduler != null) {
      heartbeatScheduler.shutdownNow();
    }
    if (pollerThread != null) {
      pollerThread.interrupt();
      try {
        pollerThread.join(TimeUnit.SECONDS.toMillis(5));
        if (pollerThread.isAlive()) {
          LOG.warn("Background job poller did not terminate within timeout.");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    if (workerPool != null) {
      workerPool.shutdownNow();
      try {
        if (!workerPool.awaitTermination(5, TimeUnit.SECONDS)) {
          LOG.warn("Background job worker pool did not terminate within timeout.");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private ExecutorService createWorkerPool() {
    AtomicInteger threadSequence = new AtomicInteger();
    return Executors.newFixedThreadPool(
        WORKER_POOL_SIZE,
        runnable -> {
          Thread thread =
              new Thread(runnable, "background-job-worker-" + threadSequence.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        });
  }

  private void runWorker() {
    int backoff = INITIAL_BACKOFF_SECONDS;

    try {
      while (running) {
        try {
          boolean dispatched = pollAndDispatch();
          if (dispatched) {
            backoff = INITIAL_BACKOFF_SECONDS; // Reset backoff after successful dispatch
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          running = false;
        } catch (Throwable failure) {
          // Nothing restarts this thread, so an Error (an OutOfMemoryError, say) must not end it.
          logSurvivedFailure("Unexpected error in background job worker", failure);
          backoff =
              Math.min(backoff * 5, MAX_BACKOFF_SECONDS); // Exponential backoff with max limit
          backOff(backoff);
        }
      }
    } finally {
      ACTIVE_WORKERS.remove(this);
    }

    LOG.info("Background job worker terminated successfully.");
  }

  private void backOff(final int seconds) {
    try {
      sleep(seconds);
    } catch (InterruptedException interruptedException) {
      Thread.currentThread().interrupt();
      running = false;
    }
  }

  private static void logSurvivedFailure(final String message, final Throwable failure) {
    try {
      LOG.error("{}: {}", message, failure.getMessage(), failure);
    } catch (Throwable loggingFailure) {
      // Logging allocates and can fail again while the heap is exhausted. Dropping this line is
      // better than letting the error end the thread that called us.
    }
  }

  // Claims at most one PENDING job and hands it to the pool. Holds a worker
  // slot only while a claimed job is in flight; when the queue is empty the
  // slot is released and the poller sleeps.
  private boolean pollAndDispatch() throws InterruptedException {
    boolean dispatched = false;
    workerSlots.acquire();
    boolean slotHandedToTask = false;
    try {
      if (running) {
        // Drain before querying so any wake() fired after fetchPendingJob() starts is preserved
        // and prevents awaitJobOrTimeout() from sleeping past a newly committed job.
        wakeSignal.drainPermits();
        Optional<BackgroundJob> jobOpt =
            jobDao.fetchPendingJob(memoryJobsInFlight.get() == 0, !resultScopeJobInFlight.get());
        if (running && jobOpt.isPresent() && jobDao.claimPendingJob(jobOpt.get().getId()) > 0) {
          BackgroundJob job = jobOpt.get();
          handOff(job);
          slotHandedToTask = true;
          dispatched = true;
        } else if (jobOpt.isEmpty()) {
          awaitJobOrTimeout(NO_JOB_SLEEP_SECONDS);
        }
      }
      // A present-but-unclaimed job was taken by another worker/server; loop
      // again immediately to pick up the next pending job.
    } finally {
      if (!slotHandedToTask) {
        workerSlots.release();
      }
    }
    return dispatched;
  }

  private void awaitJobOrTimeout(final int seconds) throws InterruptedException {
    wakeSignal.tryAcquire(seconds, TimeUnit.SECONDS);
  }

  // Reserve capacity before submission since the poller can fetch again before the task starts.
  private void handOff(final BackgroundJob job) {
    updateLimitedJobCapacity(job, true);
    try {
      workerPool.submit(() -> PerRequestContextCleaner.runInCleanContext(() -> runClaimedJob(job)));
    } catch (Throwable failure) {
      updateLimitedJobCapacity(job, false);
      throw failure;
    }
  }

  private void runClaimedJob(BackgroundJob job) {
    inFlightJobIds.add(job.getId());
    try {
      processJob(job);
    } catch (Exception e) {
      failUnlessLeftForRecovery(job, e, () -> markJobAsFailedUnexpectedly(job, e));
    } finally {
      inFlightJobIds.remove(job.getId());
      updateLimitedJobCapacity(job, false);
      workerSlots.release();
    }
  }

  private void updateLimitedJobCapacity(final BackgroundJob job, final boolean claimed) {
    if (isMemoryJob(job)) {
      memoryJobsInFlight.addAndGet(claimed ? 1 : -1);
    } else if (BackgroundJobTypes.TEST_RESULT_SCOPE_REFRESH.equals(job.getJobType())) {
      resultScopeJobInFlight.set(claimed);
    }
  }

  private boolean isMemoryJob(BackgroundJob job) {
    return BackgroundJobTypes.CONTEXT_MEMORY_EXTRACTION.equals(job.getJobType())
        || BackgroundJobTypes.MEMORY_GLOSSARY_DERIVATION.equals(job.getJobType());
  }

  private void processJob(BackgroundJob job) {
    try {
      JobHandler handler = handlerRegistry.getHandler(job);
      handler.runJob(job);
      if (isTerminal(job)) {
        if (handler.sendStatusToWebSocket()) {
          sendJobStatusUpdate(job);
        }
        return;
      }
      markJobAsCompleted(job);

      if (handler.sendStatusToWebSocket()) {
        sendJobStatusUpdate(job);
      }
    } catch (BackgroundJobException e) {
      failUnlessLeftForRecovery(job, e, () -> markJobAsFailedAndNotify(job, e));
    }
  }

  private void failUnlessLeftForRecovery(BackgroundJob job, Exception failure, Runnable fail) {
    if (isLeftForRecovery(job, failure)) {
      LOG.info(
          "Background Job {} ended during a server stop and is left RUNNING for recovery: {}",
          job.getId(),
          ExceptionUtils.getRootCauseMessage(failure));
    } else {
      fail.run();
    }
  }

  // A stop leaves a memory extraction job RUNNING, as a crash would, for the stale-job reaper to
  // requeue. Other types are still marked FAILED, which Collate's admin-ops jobs depend on.
  // ADR:2026-11-09-a-server-stop-leaves-memory-extraction-for-recovery
  static boolean isLeftForRecovery(BackgroundJob job, Throwable failure) {
    return RECOVERED_AFTER_STOP.contains(job.getJobType())
        && Interruptions.isStopInterruption(failure);
  }

  // These idempotent jobs can continue after a restart.
  private static final Set<String> RECOVERED_AFTER_STOP =
      Set.of(
          BackgroundJobTypes.CONTEXT_MEMORY_EXTRACTION,
          BackgroundJobTypes.INHERITED_CHANGE_FAN_OUT,
          BackgroundJobTypes.DERIVED_ASSIGNEE_REFRESH,
          BackgroundJobTypes.TEST_RESULT_SCOPE_REFRESH);

  private void markJobAsFailedAndNotify(BackgroundJob job, BackgroundJobException e) {
    markJobAsFailed(job, e);
    sendJobStatusUpdate(job);
  }

  private void markJobAsFailedUnexpectedly(BackgroundJob job, Exception e) {
    LOG.error("Background Job {} failed with unexpected error", job.getId(), e);
    jobDao.updateJobStatus(job.getId(), BackgroundJob.Status.FAILED);
  }

  private void markJobAsCompleted(BackgroundJob job) {
    job.setStatus(BackgroundJob.Status.COMPLETED);
    jobDao.updateJobStatus(job.getId(), BackgroundJob.Status.COMPLETED);
    LOG.info(
        "Background Job {} completed successfully. Type: {}, Method: {}",
        job.getId(),
        job.getJobType(),
        job.getMethodName());
  }

  private boolean isTerminal(BackgroundJob job) {
    Optional<BackgroundJob> updatedJob = jobDao.fetchJobById(job.getId());
    if (updatedJob.isEmpty()) {
      return false;
    }
    BackgroundJob.Status status = updatedJob.get().getStatus();
    return status == BackgroundJob.Status.COMPLETED
        || status == BackgroundJob.Status.FAILED
        || status == BackgroundJob.Status.CANCELLED;
  }

  private void markJobAsFailed(BackgroundJob job, Exception e) {
    job.setStatus(BackgroundJob.Status.FAILED);
    jobDao.updateJobStatus(job.getId(), BackgroundJob.Status.FAILED);
    LOG.error(
        "Background Job {} failed. Type: {}, Method: {}. Error: {}",
        job.getId(),
        job.getJobType(),
        job.getMethodName(),
        e.getMessage(),
        e);
  }

  private void sleep(int seconds) throws InterruptedException {
    Thread.sleep(seconds * 1000L);
  }

  private void sendJobStatusUpdate(BackgroundJob job) {
    String jsonMessage = JsonUtils.pojoToJson(job);
    User user =
        Entity.getCollectionDAO()
            .userDAO()
            .findEntityByName(FullyQualifiedName.quoteName(job.getCreatedBy()));
    WebSocketManager.getInstance()
        .sendToOne(user.getId(), WebSocketManager.BACKGROUND_JOB_CHANNEL, jsonMessage);
  }
}
