package org.openmetadata.service.apps.bundles.rdf;

import static org.openmetadata.service.apps.scheduler.AppScheduler.ON_DEMAND_JOB;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.APP_CONFIG;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.APP_RUN_STATS;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.TRIGGER_TYPE_KEY;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.WEBSOCKET_STATUS_CHANNEL;
import static org.openmetadata.service.socket.WebSocketManager.RDF_INDEX_JOB_BROADCAST_CHANNEL;

import io.micrometer.core.instrument.Metrics;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.jena.rdf.model.Model;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.system.EntityStats;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.AbstractNativeApplication;
import org.openmetadata.service.apps.bundles.rdf.sink.RdfBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ServerIdentityResolver;
import org.openmetadata.service.exception.AppException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.monitoring.OntologyMetrics;
import org.openmetadata.service.rdf.RdfBackgroundScheduler;
import org.openmetadata.service.rdf.RdfExcludedEntities;
import org.openmetadata.service.rdf.RdfProjectionHealth;
import org.openmetadata.service.rdf.RdfProjectionStateResolver;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.rdf.rebuild.RdfDatasetManager.BuildTarget;
import org.openmetadata.service.rdf.storage.CompactionResult;
import org.openmetadata.service.rdf.storage.RdfStorageLowDiskException;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.socket.WebSocketManager;
import org.quartz.JobExecutionContext;

@Slf4j
public class RdfIndexApp extends AbstractNativeApplication {
  private static final String ALL = "all";
  private static final int DEFAULT_BATCH_SIZE = 100;
  private static final int DEFAULT_READER_THREADS = 4;
  private static final int MAX_READER_THREADS = 10;
  private static final long WEBSOCKET_UPDATE_INTERVAL_MS = 2000;
  private static final long HEARTBEAT_INTERVAL_SECONDS = 30;
  private static final String RUN_LOCK_LOST =
      "The RDF reindex lock expired before it could be renewed and another run took it over, so"
          + " this run stopped instead of rewriting the graph alongside that run";

  private static final Set<String> EXCLUDED_ENTITY_TYPES =
      RdfExcludedEntities.EXCLUDED_ENTITY_TYPES;

  private static final String METRIC_RDF_INDEX_JOB = "rdf.index.job";
  private static final String TAG_OUTCOME = "outcome";
  private static final double DEFAULT_MIN_SUCCESS_RATIO = 0.95d;

  // Not final: resolved lazily via rdf() so the app can still be constructed when RDF
  // is disabled at startup and enabled later.
  private RdfRepository rdfRepository;
  private RdfBatchProcessor batchProcessor;

  // Package-private so tests can replace the guard with a fake; production wiring
  // happens in the constructor.
  RdfReindexAdmissionGuard admissionGuard;

  // The repository used by the current run, retained so run teardown can clear the
  // auto-tune payload-budget override on exactly the instance that received it.
  private volatile RdfRepository runRepository;
  // Non-null only while a blue/green rebuild is populating an idle dataset; cleared once the
  // rebuild is promoted or abandoned.
  private volatile String buildDataset;
  // Identifies this run in the reindex lock and in its failure records.
  private volatile UUID runId;
  private volatile RdfReindexRunLock runLock;
  private volatile IllegalStateException runLockLoss;
  private volatile ScheduledFuture<?> heartbeat;
  private volatile RuntimeException rebuildLeaseFailure;
  private long initialProjectionFailureVersion;
  private boolean rebuildsEntireProjection;
  private volatile boolean stopped = false;
  private boolean projectionUnchanged;
  private boolean priorAuthProjectionCurrent;
  // Set from reader threads when an entity is indexed without its loaded authorization fields.
  private volatile boolean authFieldsIncomplete;
  private volatile long lastWebSocketUpdate = 0;

  @Getter private EventPublisherJob jobData;
  private JobExecutionContext jobExecutionContext;
  private final AtomicReference<Stats> rdfIndexStats = new AtomicReference<>();

  public RdfIndexApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
    super(collectionDAO, searchRepository);
    this.rdfRepository = RdfRepository.getInstanceOrNull();
    this.batchProcessor =
        this.rdfRepository == null
            ? null
            : new RdfBatchProcessor(collectionDAO, this.rdfRepository);
    this.admissionGuard = RdfReindexAdmissionGuard.forProduction(collectionDAO);
  }

  /**
   * Resolves the repository without throwing. Returns null when RDF was never initialized, which
   * is the case on servers that start with RDF disabled.
   */
  private RdfRepository rdfOrNull() {
    if (rdfRepository == null) {
      RdfRepository repository = RdfRepository.getInstanceOrNull();
      if (repository != null) {
        rdfRepository = repository;
        batchProcessor = new RdfBatchProcessor(collectionDAO, repository);
      }
    }
    return rdfRepository;
  }

  private RdfRepository rdf() {
    if (rdfRepository == null) {
      rdfRepository = RdfRepository.getInstance();
      batchProcessor = new RdfBatchProcessor(collectionDAO, rdfRepository);
    }
    return rdfRepository;
  }

  @Override
  public void init(App app) {
    super.init(app);
    jobData = JsonUtils.convertValue(app.getAppConfiguration(), EventPublisherJob.class);
  }

  @Override
  public void execute(JobExecutionContext jobExecutionContext) {
    long jobStartNanos = System.nanoTime();
    try {
      executeInternal(jobExecutionContext);
    } finally {
      String outcome =
          jobData != null && jobData.getStatus() != null ? jobData.getStatus().value() : "unknown";
      Metrics.timer(METRIC_RDF_INDEX_JOB, TAG_OUTCOME, outcome)
          .record(System.nanoTime() - jobStartNanos, TimeUnit.NANOSECONDS);
    }
  }

  private void executeInternal(JobExecutionContext jobExecutionContext) {
    this.jobExecutionContext = jobExecutionContext;
    stopped = false;
    projectionUnchanged = false;
    priorAuthProjectionCurrent = false;
    authFieldsIncomplete = false;

    if (jobData == null) {
      String appConfigJson =
          (String) jobExecutionContext.getJobDetail().getJobDataMap().get(APP_CONFIG);
      if (appConfigJson != null) {
        jobData = JsonUtils.readValue(appConfigJson, EventPublisherJob.class);
      } else if (getApp() != null && getApp().getAppConfiguration() != null) {
        jobData = JsonUtils.convertValue(getApp().getAppConfiguration(), EventPublisherJob.class);
      } else {
        LOG.error("Unable to initialize jobData from JobDataMap or App configuration");
        throw new IllegalStateException("JobData is not initialized");
      }
    }

    RdfRepository repository = rdfOrNull();
    if (repository == null || !repository.isEnabled()) {
      // Skip reporting rebuild metrics when RDF is disabled.
      LOG.info("RDF is not configured on this server, skipping RDF indexing");
      projectionUnchanged = true;
      jobData.setStatus(EventPublisherJob.Status.COMPLETED);
      sendUpdates(jobExecutionContext, true);
      return;
    }

    if (!acquireRunLockOrSkip(jobExecutionContext)) {
      return;
    }
    startHeartbeat();
    try {
      runHoldingLock(jobExecutionContext);
    } finally {
      stopHeartbeat();
      releaseRunLock();
    }
  }

  /** Everything a run does once it holds the reindex lock, which the heartbeat keeps renewed. */
  private void runHoldingLock(JobExecutionContext jobExecutionContext) {
    if (!admitAgainstSearchReindex(jobExecutionContext)) {
      return;
    }

    try {
      rdf().ensureStorageReady();
    } catch (Exception e) {
      LOG.error("RDF storage is not ready; aborting indexing job", e);
      updateJobStatus(EventPublisherJob.Status.FAILED);
      jobData.setFailure(
          new IndexingError()
              .withErrorSource(IndexingError.ErrorSource.JOB)
              .withMessage("RDF storage is not ready: " + e.getMessage()));
      sendUpdates(jobExecutionContext, true);
      return;
    }

    String jobName = jobExecutionContext.getJobDetail().getKey().getName();
    if (jobName.equals(ON_DEMAND_JOB)) {
      Map<String, Object> jsonAppConfig = JsonUtils.convertValue(jobData, Map.class);
      getApp().setAppConfiguration(jsonAppConfig);
    }

    boolean writesServingGraph = false;
    try {
      initialProjectionFailureVersion = RdfProjectionHealth.failureVersion();
      priorAuthProjectionCurrent = resolvePriorAuthProjectionCurrent(jobExecutionContext);
      jobData.setRdfBuildDataset(null);
      jobData.setRdfRebuildId(null);
      rebuildLeaseFailure = null;
      final Set<String> requested = jobData.getEntities();
      final boolean includesOntologies =
          requested == null
              || requested.isEmpty()
              || requested.contains(ALL)
              || requested.contains(Entity.ONTOLOGY);
      jobData.setEntities(resolveEntityTypes(jobData.getEntities()));
      rebuildsEntireProjection =
          Boolean.TRUE.equals(jobData.getRecreateIndex())
              && jobData.getEntities().containsAll(getAll());
      if (jobData.getEntities().isEmpty() && !includesOntologies) {
        throw new IllegalStateException(
            "No repository-backed entity types configured for RDF indexing");
      }
      buildDataset = resolveBlueGreenBuildDataset();
      RdfRepository indexingRepository = rdf().forRun(buildDataset, jobData.getRdfRebuildId(), 0);
      runRepository = indexingRepository;
      RdfAutoTune.applyTo(jobData, indexingRepository);
      batchProcessor =
          new RdfBatchProcessor(
              collectionDAO,
              indexingRepository,
              RdfIndexingRunContext.forJob(jobData).withJobIdentity(runId, serverId()));

      LOG.info(
          "RDF Index Job Started for Entities: {}, RecreateIndex: {}, BuildDataset: {}",
          jobData.getEntities(),
          jobData.getRecreateIndex(),
          buildDataset != null ? buildDataset : "<serving>");

      initializeJob(jobExecutionContext);

      if (buildDataset != null) {
        prepareBuildDataset(indexingRepository, buildDataset);
      } else {
        // An in-place run rewrites the serving graph outside the live-write queue, so reasoning
        // results computed before it, or while it runs, must not pass for current afterwards.
        writesServingGraph = true;
        RdfUpdater.recordUntrackedWrite();
        if (Boolean.TRUE.equals(jobData.getRecreateIndex())) {
          LOG.info("Clearing existing RDF data");
          markIncompleteDuringInPlaceRebuild();
          clearRdfData();
        } else if (includesOntologies) {
          indexingRepository.rebuildOntologyGraphs();
        }
      }

      updateJobStatus(EventPublisherJob.Status.RUNNING);
      reindex(indexingRepository);
      requireRunLock();

      if (stopped) {
        updateJobStatus(EventPublisherJob.Status.STOPPED);
        abandonBuildDataset();
      } else {
        final String retiring = buildDataset == null ? null : rdf().activeDatasetName();
        final boolean promoted = promoteBuildDataset(indexingRepository);
        updateJobStatus(EventPublisherJob.Status.COMPLETED);
        if (promoted) {
          // Reported first: returning the retired dataset's disk can take minutes.
          sendUpdates(jobExecutionContext, true);
          clearRetiredDataset(retiring);
        } else {
          // In-place indexing reports completion before potentially lengthy disk maintenance, so
          // it records its rewrite of the serving graph first: once reported, the run is over.
          RdfUpdater.recordUntrackedWrite();
          writesServingGraph = false;
          sendUpdates(jobExecutionContext, true);
          compactServingBestEffort();
        }
      }

      LOG.info("RDF Index Job Completed for Entities: {}", jobData.getEntities());
    } catch (Exception ex) {
      abandonBuildDataset();
      if (stopped) {
        LOG.info("RDF Index Job Stopped for Entities: {}", jobData.getEntities());
        jobData.setStatus(EventPublisherJob.Status.STOPPED);
      } else {
        handleJobFailure(ex);
      }
    } finally {
      if (writesServingGraph) {
        RdfUpdater.recordUntrackedWrite();
      }
      clearAutoTuneOverride();
      sendUpdates(jobExecutionContext, true);
    }
  }

  /**
   * An in-place rebuild empties the serving graph before refilling it, so the graph is incomplete
   * until the run completes, and a run cut short by a restart leaves it so until the next full
   * rebuild. Marking the projection degraded first makes the RDF status say so. Re-reading the
   * failure version afterwards lets a completed full rebuild clear this marker, while live-write
   * failures during the run stay recorded.
   */
  private void markIncompleteDuringInPlaceRebuild() {
    RdfProjectionHealth.markDegraded(
        new IllegalStateException(
            "An in-place RDF rebuild cleared the graph, so it is incomplete until a full rebuild"
                + " completes"));
    initialProjectionFailureVersion = RdfProjectionHealth.failureVersion();
  }

  private void clearAutoTuneOverride() {
    RdfRepository repository = runRepository;
    runRepository = null;
    if (repository != null) {
      repository.clearAppendPayloadBudgetOverride();
    }
  }

  /**
   * A run that finds another run holding the lock is redundant rather than broken, so it ends
   * STOPPED with the holder named, as a deferred run does, and does not trip failure alerting. A
   * run that ends here, either way, never touched the projection, so it leaves the projection state
   * as the last indexing run left it.
   */
  private boolean acquireRunLockOrSkip(JobExecutionContext jobExecutionContext) {
    boolean acquired = false;
    try {
      acquireRunLock();
      acquired = true;
    } catch (RdfReindexRunLock.HeldByAnotherRun held) {
      LOG.warn(held.getMessage());
      projectionUnchanged = true;
      endBeforeIndexing(jobExecutionContext, EventPublisherJob.Status.STOPPED, held.getMessage());
    } catch (RuntimeException lockUnavailable) {
      LOG.error("Could not take the RDF reindex lock", lockUnavailable);
      projectionUnchanged = true;
      endBeforeIndexing(
          jobExecutionContext,
          EventPublisherJob.Status.FAILED,
          "Could not take the RDF reindex lock: " + lockUnavailable.getMessage());
    }
    return acquired;
  }

  private void endBeforeIndexing(
      JobExecutionContext jobExecutionContext, EventPublisherJob.Status status, String reason) {
    updateJobStatus(status);
    jobData.setFailure(
        new IndexingError().withErrorSource(IndexingError.ErrorSource.JOB).withMessage(reason));
    sendUpdates(jobExecutionContext, true);
  }

  private void acquireRunLock() {
    runLockLoss = null;
    runId = UUID.randomUUID();
    final RdfReindexRunLock lock =
        RdfReindexRunLock.forRun(collectionDAO.rdfReindexLockDAO(), runId.toString(), serverId());
    lock.acquire();
    runLock = lock;
  }

  private void releaseRunLock() {
    final RdfReindexRunLock lock = runLock;
    runLock = null;
    if (lock != null) {
      lock.release();
    }
  }

  private static String serverId() {
    return ServerIdentityResolver.getInstance().getServerId();
  }

  /**
   * Cron-triggered runs defer while a Search reindex is active — two concurrent full entity-table
   * scans thrash the database. On-demand runs bypass the guard (operator intent wins) but log the
   * contention. Returns false when the run was deferred past the guard's window and ended STOPPED.
   */
  private boolean admitAgainstSearchReindex(JobExecutionContext jobExecutionContext) {
    boolean admitted = true;
    String triggerType =
        (String) jobExecutionContext.getJobDetail().getJobDataMap().get(TRIGGER_TYPE_KEY);
    if (ON_DEMAND_JOB.equals(triggerType)) {
      admissionGuard
          .currentContention()
          .ifPresent(
              contention ->
                  LOG.warn(
                      "Starting on-demand RDF reindex despite active search reindex ({}); "
                          + "concurrent full entity scans will degrade both jobs",
                      contention));
    } else if (admissionGuard.currentContention().isPresent()) {
      RdfReindexAdmissionGuard.AdmissionResult result = admissionGuard.awaitAdmission();
      if (!result.admitted()) {
        markRunDeferred(jobExecutionContext, result);
        admitted = false;
      }
    }
    return admitted;
  }

  private void markRunDeferred(
      JobExecutionContext jobExecutionContext, RdfReindexAdmissionGuard.AdmissionResult result) {
    String message =
        String.format(
            "RDF reindex deferred to avoid concurrent full entity-table scans and aborted after "
                + "%d minutes: %s. It will run at the next scheduled time, or trigger it manually "
                + "to override the guard.",
            TimeUnit.MILLISECONDS.toMinutes(result.waitedMs()), result.contention());
    LOG.warn(message);
    projectionUnchanged = true;
    updateJobStatus(EventPublisherJob.Status.STOPPED);
    jobData.setFailure(
        new IndexingError().withErrorSource(IndexingError.ErrorSource.JOB).withMessage(message));
    sendUpdates(jobExecutionContext, true);
  }

  /**
   * The dataset a promotion retired keeps a full copy of the old graph until the next build reuses
   * it; nothing reads it, so its disk is returned now. A failure leaves it for that next build.
   */
  private void clearRetiredDataset(final String retired) {
    try {
      final CompactionResult result = rdf().clearRetiredDataset(retired);
      LOG.info("Emptied retired RDF dataset '{}' ({})", retired, result.outcome());
    } catch (RuntimeException exception) {
      LOG.error(
          "Could not empty retired RDF dataset '{}'; the next blue/green build clears it",
          retired,
          exception);
    }
  }

  /**
   * Live writes keep reaching the serving dataset while it is compacted, and Fuseki blocks them for
   * the whole copy, so they are paused meanwhile instead of timing out.
   */
  private void compactServingBestEffort() {
    try {
      rdf()
          .withServingWritesPaused(
              runId.toString(), holder -> holder.compact(holder.maintenanceBudget()));
    } catch (RuntimeException compactFailure) {
      LOG.warn(
          "RDF index compaction failed; disk reclamation skipped. Reason: {}",
          compactFailure.getMessage(),
          compactFailure);
    }
  }

  private void compactStorageBestEffort(final RdfRepository repository) {
    // TDB2 copies index pages on every write transaction, including append-only rebuilds.
    // Failure to reclaim obsolete pages does not invalidate the indexed graph.
    try {
      repository.compact(repository.maintenanceBudget());
    } catch (RuntimeException compactFailure) {
      LOG.warn(
          "RDF index compaction failed; disk reclamation skipped. Reason: {}",
          compactFailure.getMessage(),
          compactFailure);
    }
  }

  private void initializeJob(JobExecutionContext jobExecutionContext) {
    LOG.debug("Executing RDF Indexing Job with JobData: {}", jobData);
    updateJobStatus(EventPublisherJob.Status.RUNNING);

    LOG.debug("Initializing job statistics.");
    rdfIndexStats.set(initializeTotalRecords(jobData.getEntities()));
    jobData.setStats(rdfIndexStats.get());

    cleanupPreviousRunFailures();

    // bulkAddGlossaryTermRelations has no per-batch DELETE side, so stale
    // glossary-term relations would accumulate forever across reindex runs.
    // When recreateIndex=true clearAll() already wipes everything, so we
    // only need this targeted cleanup on incremental runs.
    //
    // Let the failure propagate: clearAllGlossaryTermRelations rethrows on
    // failure precisely so the indexer can fail loudly instead of silently
    // marking a job successful while the graph still has stale predicates.
    // The outer try/catch in execute() will set the run status to FAILED.
    if (!Boolean.TRUE.equals(jobData.getRecreateIndex())
        && jobData.getEntities() != null
        && jobData.getEntities().contains(Entity.GLOSSARY_TERM)) {
      LOG.info("Clearing existing glossary term relations before re-indexing");
      rdf().clearAllGlossaryTermRelations();
    }

    sendUpdates(jobExecutionContext, true);
  }

  /**
   * Drop failure records from earlier runs so the table stays bounded by a single run's failures
   * rather than growing forever, and so an operator inspecting failures after a run sees only that
   * run's. Safe to wipe wholesale: the reindex lock prevents two RDF index jobs from overlapping.
   * Best-effort — a cleanup problem must not stop an indexing run from starting.
   */
  private void cleanupPreviousRunFailures() {
    try {
      int deleted = collectionDAO.rdfIndexFailureDAO().deleteAll();
      if (deleted > 0) {
        LOG.info("Cleaned up {} RDF index failure record(s) from previous runs", deleted);
      }
    } catch (Exception e) {
      LOG.warn("Could not clean up RDF index failure records from previous runs", e);
    }
  }

  /** Picks the idle dataset and generation every write of this run targets. */
  private String resolveBlueGreenBuildDataset() {
    if (!Boolean.TRUE.equals(jobData.getRecreateIndex())
        || !Boolean.TRUE.equals(jobData.getBlueGreenRebuild())) {
      return null;
    }
    if (!rdf().supportsBlueGreenRebuild()) {
      throw new IllegalStateException(
          "Blue/green RDF rebuilds are unsupported by this storage backend");
    }
    final BuildTarget target = rdf().beginBlueGreenRebuild();
    jobData.setRdfBuildDataset(target.dataset());
    jobData.setRdfRebuildId(target.id());
    return target.dataset();
  }

  /**
   * Renews the run lock until the run ends, and a blue/green run's dataset lease while its build
   * dataset is being filled; the lease is looked up on each renewal because the run chooses its
   * build dataset after the heartbeat starts.
   */
  private void startHeartbeat() {
    final RdfReindexRunLock lock = runLock;
    heartbeat =
        RdfBackgroundScheduler.getInstance()
            .scheduleWithFixedDelay(
                () -> renewLeases(lock),
                HEARTBEAT_INTERVAL_SECONDS,
                HEARTBEAT_INTERVAL_SECONDS,
                TimeUnit.SECONDS);
  }

  private void renewLeases(final RdfReindexRunLock lock) {
    renewRunLock(lock);
    final BuildTarget target = currentBuildTarget();
    if (target != null) {
      renewBuildLease(target);
    }
  }

  private BuildTarget currentBuildTarget() {
    final String dataset = buildDataset;
    final String rebuildId = jobData == null ? null : jobData.getRdfRebuildId();
    return dataset == null || rebuildId == null ? null : new BuildTarget(rebuildId, dataset);
  }

  /**
   * Renewals that keep failing past the lock's expiry, through a database outage say, let another
   * run take the lock over. This run then stops writing and fails rather than rebuilding the graph
   * alongside it. A renewal that lands after this run released its own lock is not a loss.
   */
  private void renewRunLock(final RdfReindexRunLock lock) {
    try {
      if (!lock.renew() && lock == runLock) {
        runLockLoss = new IllegalStateException(RUN_LOCK_LOST);
        LOG.error(RUN_LOCK_LOST);
      }
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not renew the RDF reindex lock; it expires unless a later renewal succeeds",
          exception);
    }
  }

  private void renewBuildLease(final BuildTarget target) {
    try {
      rdf().renewBuild(target);
    } catch (RuntimeException exception) {
      rebuildLeaseFailure = exception;
      LOG.error("RDF rebuild lost its dataset lease", exception);
    }
  }

  private void requireRunLock() {
    if (runLockLoss != null) {
      throw runLockLoss;
    }
  }

  private boolean isStopRequestedOrLockLost() {
    return stopped || runLockLoss != null;
  }

  private void stopHeartbeat() {
    if (heartbeat != null) {
      heartbeat.cancel(false);
      heartbeat = null;
    }
  }

  /** Reuse the idle alternate only after the shared generation fence has been acquired. */
  private void prepareBuildDataset(RdfRepository indexingRepository, String targetDataset) {
    LOG.info("Preparing blue/green build dataset '{}'", targetDataset);
    indexingRepository.clearAll();
    indexingRepository.compact(indexingRepository.maintenanceBudget());
    indexingRepository.reloadOntologies();
    indexingRepository.rebuildOntologyGraphs();
    rdf().copyOkfSignalsTo(indexingRepository);
    LOG.info("Build dataset '{}' is empty and ontology-seeded", targetDataset);
  }

  /** Validate the rebuild before replaying live changes and atomically switching serving. */
  private boolean promoteBuildDataset(RdfRepository indexingRepository) {
    if (buildDataset == null) {
      return false;
    }
    checkBuildCanPromote();
    long triples = indexingRepository.getTripleCount();
    long successRecords = successRecordsSoFar();
    if (successRecords > 0 && triples <= 0) {
      throw new IllegalStateException(
          String.format(
              "Refusing to activate RDF dataset '%s': indexed %d records but the dataset reports "
                  + "%d triples",
              buildDataset, successRecords, triples));
    }
    requirePromotionSuccessRatio(successRecords);
    // Compact the target while live writers still use the serving dataset.
    compactStorageBestEffort(indexingRepository);
    checkBuildCanPromote();
    rdf()
        .activateDataset(
            buildDataset,
            jobData.getRdfRebuildId(),
            getApp() != null ? getApp().getName() : "system");
    LOG.info(
        "Activated RDF dataset '{}' ({} triples before live mutation replay).",
        buildDataset,
        triples);
    buildDataset = null;
    return true;
  }

  private void checkBuildCanPromote() {
    requireRunLock();
    if (stopped) {
      throw new CancellationException("RDF rebuild was stopped before promotion");
    }
    if (rebuildLeaseFailure != null) {
      throw new IllegalStateException("RDF rebuild lost its dataset lease", rebuildLeaseFailure);
    }
  }

  /**
   * Blue/green promotion gate: refuse to flip the serving pointer when the rebuild lost more than
   * the configured fraction of records — the old dataset keeps serving and the run fails visibly
   * instead of silently promoting a hollow graph. Skipped when totals are unavailable (an
   * accounting gap must not veto an otherwise successful rebuild).
   */
  private void requirePromotionSuccessRatio(long successRecords) {
    long totalRecords = totalRecordsSoFar();
    double minSuccessRatio =
        jobData.getMinSuccessRatio() != null
            ? jobData.getMinSuccessRatio()
            : DEFAULT_MIN_SUCCESS_RATIO;
    if (totalRecords > 0 && (double) successRecords / totalRecords < minSuccessRatio) {
      throw new IllegalStateException(
          String.format(
              "Refusing to activate RDF dataset '%s': success ratio %.4f (%d/%d) is below "
                  + "minSuccessRatio %.2f. The previous dataset keeps serving.",
              buildDataset,
              (double) successRecords / totalRecords,
              successRecords,
              totalRecords,
              minSuccessRatio));
    }
  }

  private long totalRecordsSoFar() {
    Stats stats = rdfIndexStats.get();
    StepStats jobStats = stats != null ? stats.getJobStats() : null;
    Integer totalRecords = jobStats != null ? jobStats.getTotalRecords() : null;
    return totalRecords != null ? totalRecords : 0L;
  }

  /**
   * Success count so far, or 0 when stats are unavailable. Never throws: an accounting gap must not
   * turn a successful rebuild into a failed job.
   */
  private long successRecordsSoFar() {
    Stats stats = rdfIndexStats.get();
    StepStats jobStats = stats != null ? stats.getJobStats() : null;
    Integer successRecords = jobStats != null ? jobStats.getSuccessRecords() : null;
    return successRecords != null ? successRecords : 0L;
  }

  /**
   * Leave the serving pointer untouched after a failed or stopped rebuild. The half-built dataset
   * is retained rather than deleted so it can be inspected; the next rebuild clears it before
   * reuse.
   */
  private void abandonBuildDataset() {
    final String dataset = buildDataset;
    // Cleared first so the heartbeat stops renewing a lease that is about to be released.
    buildDataset = null;
    if (dataset != null) {
      try {
        rdf().abandonBuild(new BuildTarget(jobData.getRdfRebuildId(), dataset));
      } catch (RuntimeException exception) {
        LOG.error("Could not release the failed RDF rebuild; its lease will expire", exception);
      }
      LOG.warn(
          "RDF rebuild did not complete; serving dataset unchanged and build dataset '{}' left "
              + "in place for inspection",
          dataset);
    }
  }

  /**
   * Empties the serving dataset with every other writer paused. Live writes queue meanwhile and
   * are applied once the pause ends, so the clear never competes with them for Fuseki's writer.
   */
  private void clearRdfData() {
    try {
      rdf()
          .withServingWritesPaused(
              runId.toString(),
              holder -> {
                resetServingDataset(holder);
                return null;
              });
    } catch (RuntimeException e) {
      LOG.error("Failed to clear RDF data", e);
      // The run's failure message is all CI keeps, so it names the underlying cause.
      throw new IllegalStateException(
          "Failed to clear RDF data: " + ExceptionUtils.getRootCauseMessage(e), e);
    }
  }

  /**
   * CLEAR ALL is a logical delete on TDB2: it writes new pages and frees nothing, so the dataset is
   * compacted next, while it is empty and even when the clear failed. CLEAR ALL also wipes the
   * ontology and shapes graphs, which are reloaded before indexing starts.
   */
  private static void resetServingDataset(final RdfRepository holder) {
    final Model preservedOkfSignals = holder.exportOkfSignalsGraphBestEffort();
    try {
      try {
        clearMakingRoom(holder);
      } finally {
        holder.compact(holder.maintenanceBudget());
      }
      LOG.info("Cleared all RDF data");
      holder.reloadOntologies();
      holder.rebuildOntologyGraphs();
      holder.restoreOkfSignalsGraphBestEffort(preservedOkfSignals);
    } finally {
      if (preservedOkfSignals != null) {
        preservedOkfSignals.close();
      }
    }
  }

  /**
   * A reindex is how a store is recovered, so it has to work on a full volume too: when Fuseki's
   * disk guard refuses the clear, a compaction frees the space old pages hold and the clear runs
   * again once. A second refusal means the live data itself fills the volume.
   */
  private static void clearMakingRoom(final RdfRepository holder) {
    try {
      holder.clearAllAsMaintenance(holder.maintenanceBudget());
    } catch (RdfStorageLowDiskException lowDisk) {
      LOG.warn("The RDF store refused the reindex clear for low disk; compacting, then retrying");
      holder.compact(holder.maintenanceBudget());
      holder.clearAllAsMaintenance(holder.maintenanceBudget());
    }
  }

  private void reindex(final RdfRepository indexingRepository) throws InterruptedException {
    try (RdfBulkSink sink =
        new RdfBulkSink(indexingRepository, batchProcessor, this::isStopRequestedOrLockLost)) {
      new RdfReindexer(
              sink::submit,
              RdfReindexer::repositoryPages,
              new RunListener(sink),
              batchSize(),
              readerThreads())
          .index(jobData.getEntities());
      sink.throwIfWriterFailed();
    }
  }

  private int batchSize() {
    return jobData.getBatchSize() != null ? jobData.getBatchSize() : DEFAULT_BATCH_SIZE;
  }

  /** {@code producerThreads} is the configured number of threads loading entities to index. */
  private int readerThreads() {
    return jobData.getProducerThreads() != null
        ? Math.clamp(jobData.getProducerThreads(), 1, MAX_READER_THREADS)
        : DEFAULT_READER_THREADS;
  }

  private final class RunListener implements RdfReindexer.Listener {
    private final RdfBulkSink sink;

    private RunListener(final RdfBulkSink sink) {
      this.sink = sink;
    }

    /** Paging also stops once the writer has failed, since no page read after it can be written. */
    @Override
    public boolean isStopRequested() {
      return isStopRequestedOrLockLost() || sink.writerFailed();
    }

    @Override
    public void onPageRead() {
      sendUpdates(jobExecutionContext, false);
    }

    @Override
    public void onBatchWritten(final String entityType, final StepStats batch) {
      updateEntityStats(entityType, batch);
    }

    @Override
    public void onBatchFailed(
        final String entityType, final int failedRecords, final String reason) {
      recordIndexingFailure(entityType, failedRecords, reason);
    }

    @Override
    public void onRowDropped(final String entityType, final String reason) {
      batchProcessor.recordReaderFailure(entityType, reason);
    }

    @Override
    public void onEntityTypeUnreadable(
        final String entityType, final long rowsRead, final String reason) {
      final StepStats entityStats =
          rdfIndexStats.get().getEntityStats().getAdditionalProperties().get(entityType);
      final int unread =
          entityStats == null ? 0 : (int) Math.max(0, entityStats.getTotalRecords() - rowsRead);
      updateEntityStats(
          entityType, new StepStats().withSuccessRecords(0).withFailedRecords(unread));
      recordIndexingFailure(entityType, unread, "could not read them: " + reason);
    }

    /**
     * The entities stay indexed (#29211), but a graph missing their loaded authorization fields
     * cannot be declared current for non-admin reads, so this run neither stamps nor preserves the
     * authorization projection version.
     */
    @Override
    public void onStoredDataOnly(final String entityType, final int entities, final String reason) {
      authFieldsIncomplete = true;
      LOG.warn(
          "RDF reindex indexed {} {} entities without their loaded fields, so non-admin SPARQL "
              + "reads stay closed until a clean run; first reason: {}",
          entities,
          entityType,
          reason);
    }
  }

  private void recordIndexingFailure(String entityType, int failedCount, String errorMessage) {
    String message =
        String.format(
            "%d record(s) failed for entity type %s: %s",
            failedCount, entityType, errorMessage != null ? errorMessage : "");
    if (jobData.getFailure() == null) {
      jobData.setFailure(
          new IndexingError().withErrorSource(IndexingError.ErrorSource.JOB).withMessage(message));
    }
  }

  private Stats initializeTotalRecords(Set<String> entities) {
    Stats stats = new Stats();
    stats.setEntityStats(new EntityStats());

    int total = 0;
    for (String entityType : entities) {
      int entityTotal = getTotalEntityRecords(entityType);
      total += entityTotal;

      StepStats entityStats = new StepStats();
      entityStats.setTotalRecords(entityTotal);
      entityStats.setSuccessRecords(0);
      entityStats.setFailedRecords(0);

      stats.getEntityStats().getAdditionalProperties().put(entityType, entityStats);
      LOG.debug("Set Total Records for entityType '{}': {}", entityType, entityTotal);
    }

    StepStats jobStats = new StepStats();
    jobStats.setTotalRecords(total);
    jobStats.setSuccessRecords(0);
    jobStats.setFailedRecords(0);
    stats.setJobStats(jobStats);

    return stats;
  }

  private int getTotalEntityRecords(String entityType) {
    try {
      EntityRepository<?> repository = Entity.getEntityRepository(entityType);
      return repository.getDao().listTotalCount();
    } catch (Exception e) {
      LOG.error("Error getting total count for entity type {}", entityType, e);
      return 0;
    }
  }

  private static long nullSafe(Long value) {
    return value == null ? 0L : value;
  }

  private synchronized void updateEntityStats(String entityType, StepStats currentEntityStats) {
    Stats stats = rdfIndexStats.get();
    if (stats == null) {
      return;
    }

    StepStats entityStats = stats.getEntityStats().getAdditionalProperties().get(entityType);
    if (entityStats != null) {
      entityStats.withSuccessRecords(
          entityStats.getSuccessRecords() + currentEntityStats.getSuccessRecords());
      entityStats.withFailedRecords(
          entityStats.getFailedRecords() + currentEntityStats.getFailedRecords());
      entityStats.withReaderTimeMs(
          nullSafe(entityStats.getReaderTimeMs()) + nullSafe(currentEntityStats.getReaderTimeMs()));
      entityStats.withSinkTimeMs(
          nullSafe(entityStats.getSinkTimeMs()) + nullSafe(currentEntityStats.getSinkTimeMs()));
      entityStats.withProcessTimeMs(
          nullSafe(entityStats.getProcessTimeMs())
              + nullSafe(currentEntityStats.getProcessTimeMs()));
      entityStats.withTotalTimeMs(
          nullSafe(entityStats.getReaderTimeMs())
              + nullSafe(entityStats.getProcessTimeMs())
              + nullSafe(entityStats.getSinkTimeMs()));
    }

    StepStats jobStats = stats.getJobStats();
    int totalSuccess =
        stats.getEntityStats().getAdditionalProperties().values().stream()
            .mapToInt(StepStats::getSuccessRecords)
            .sum();
    int totalFailed =
        stats.getEntityStats().getAdditionalProperties().values().stream()
            .mapToInt(StepStats::getFailedRecords)
            .sum();

    long totalReaderTimeMs =
        stats.getEntityStats().getAdditionalProperties().values().stream()
            .mapToLong(stat -> nullSafe(stat.getReaderTimeMs()))
            .sum();

    long totalSinkTimeMs =
        stats.getEntityStats().getAdditionalProperties().values().stream()
            .mapToLong(stat -> nullSafe(stat.getSinkTimeMs()))
            .sum();

    long totalProcessTimeMs =
        stats.getEntityStats().getAdditionalProperties().values().stream()
            .mapToLong(stat -> nullSafe(stat.getProcessTimeMs()))
            .sum();

    jobStats
        .withSuccessRecords(totalSuccess)
        .withFailedRecords(totalFailed)
        .withReaderTimeMs(totalReaderTimeMs)
        .withProcessTimeMs(totalProcessTimeMs)
        .withSinkTimeMs(totalSinkTimeMs)
        .withTotalTimeMs(totalReaderTimeMs + totalProcessTimeMs + totalSinkTimeMs);

    rdfIndexStats.set(stats);
    jobData.setStats(stats);
  }

  private void updateJobStatus(EventPublisherJob.Status newStatus) {
    final EventPublisherJob.Status currentStatus = jobData.getStatus();
    final boolean canUpdate =
        !stopped
            || newStatus == EventPublisherJob.Status.STOP_IN_PROGRESS
            || newStatus == EventPublisherJob.Status.STOPPED;
    if (canUpdate) {
      LOG.info("Updating job status from {} to {}", currentStatus, newStatus);
      recordRebuildTransition(currentStatus, newStatus);
      jobData.setStatus(newStatus);
    } else {
      LOG.info("Skipping status update to {} because stop has been initiated", newStatus);
    }
  }

  private void recordRebuildTransition(
      final EventPublisherJob.Status currentStatus, final EventPublisherJob.Status newStatus) {
    if (currentStatus != newStatus) {
      switch (newStatus) {
        case RUNNING -> OntologyMetrics.recordGraphRebuildStarted();
        case COMPLETED, SUCCESS -> {
          OntologyMetrics.recordGraphRebuildCompleted();
          if (rebuildsEntireProjection) {
            RdfProjectionHealth.markReady(initialProjectionFailureVersion);
          }
        }
        case FAILED, ACTIVE_ERROR, STOPPED -> OntologyMetrics.recordGraphRebuildFailed();
        case STARTED, ACTIVE, STOP_IN_PROGRESS -> {}
      }
    }
  }

  private void sendUpdates(JobExecutionContext jobExecutionContext, boolean forceUpdate) {
    try {
      long currentTime = System.currentTimeMillis();
      if (!forceUpdate && (currentTime - lastWebSocketUpdate < WEBSOCKET_UPDATE_INTERVAL_MS)) {
        return;
      }
      lastWebSocketUpdate = currentTime;

      jobExecutionContext.getJobDetail().getJobDataMap().put(APP_RUN_STATS, jobData.getStats());
      jobExecutionContext
          .getJobDetail()
          .getJobDataMap()
          .put(WEBSOCKET_STATUS_CHANNEL, RDF_INDEX_JOB_BROADCAST_CHANNEL);
      updateRecordToDbAndNotify(jobExecutionContext);
    } catch (Exception ex) {
      LOG.error("Failed to send updated stats with WebSocket", ex);
    }
  }

  public void updateRecordToDbAndNotify(JobExecutionContext jobExecutionContext) {
    AppRunRecord appRecord = getJobRecord(jobExecutionContext);

    appRecord.setStatus(AppRunRecord.Status.fromValue(jobData.getStatus().value()));
    if (jobData.getFailure() != null) {
      appRecord.setFailureContext(
          RdfProjectionStateResolver.failureContext(jobData.getFailure(), projectionUnchanged));
    }
    boolean preservesAuthProjection = authProjectionCurrentAfterRun();
    if (jobData.getStats() != null) {
      appRecord.setSuccessContext(
          RdfProjectionStateResolver.successContextForProjection(
              jobData.getStats(), preservesAuthProjection));
    } else if (preservesAuthProjection
        && jobData.getStatus() == EventPublisherJob.Status.COMPLETED) {
      appRecord.setSuccessContext(
          RdfProjectionStateResolver.successContextForProjection(null, true));
    }
    if (projectionUnchanged && jobData.getFailure() == null) {
      appRecord.setSuccessContext(RdfProjectionStateResolver.successContextOfUnchangedProjection());
    }
    pushAppStatusUpdates(jobExecutionContext, appRecord, true);

    if (WebSocketManager.getInstance() != null) {
      String messageJson = JsonUtils.pojoToJson(appRecord);
      WebSocketManager.getInstance()
          .broadCastMessageToAll(RDF_INDEX_JOB_BROADCAST_CHANNEL, messageJson);
    }
  }

  /**
   * Whether this run leaves the graph's authorization projection current: a clean run over every
   * entity type, or a clean non-destructive partial run over a graph that was already current. A
   * run that indexed any entity without its loaded authorization fields never qualifies.
   */
  boolean authProjectionCurrentAfterRun() {
    boolean cleanRun =
        !projectionUnchanged && jobData.getFailure() == null && !authFieldsIncomplete;
    boolean coversAllEntities =
        jobData.getEntities() != null && jobData.getEntities().containsAll(getAll());
    boolean extendsCurrentProjection =
        !Boolean.TRUE.equals(jobData.getRecreateIndex()) && priorAuthProjectionCurrent;
    return cleanRun && (coversAllEntities || extendsCurrentProjection);
  }

  private void handleJobFailure(Exception ex) {
    IndexingError indexingError =
        new IndexingError()
            .withErrorSource(IndexingError.ErrorSource.JOB)
            .withMessage(String.format("RDF Indexing Job Failed: %s", ex.getMessage()));
    LOG.error("RDF Indexing Job Failed", ex);

    jobData.setStatus(EventPublisherJob.Status.FAILED);
    jobData.setFailure(indexingError);
  }

  @Override
  public void stop() {
    LOG.info("RDF indexing job is being stopped.");
    stopped = true;
    if (jobData != null) {
      jobData.setStatus(EventPublisherJob.Status.STOP_IN_PROGRESS);
    }
  }

  @Override
  protected void validateConfig(Map<String, Object> appConfig) {
    validateConfigForSave(appConfig);
  }

  @Override
  public void validateConfigForSave(Map<String, Object> appConfig) {
    try {
      JsonUtils.convertValue(appConfig, EventPublisherJob.class);
    } catch (IllegalArgumentException e) {
      throw AppException.byMessage(Response.Status.BAD_REQUEST, "Invalid App Configuration");
    }
  }

  private boolean resolvePriorAuthProjectionCurrent(JobExecutionContext jobExecutionContext) {
    boolean current = false;
    if (collectionDAO != null && collectionDAO.appExtensionTimeSeriesDao() != null) {
      AppRunRecord currentRecord = getJobRecord(jobExecutionContext);
      Long currentStartTime = currentRecord == null ? null : currentRecord.getStartTime();
      current =
          new RdfProjectionStateResolver(collectionDAO.appExtensionTimeSeriesDao())
              .hasPriorCurrentAuthProjection(currentStartTime);
    }
    return current;
  }

  private Set<String> getAll() {
    return resolveEntityTypes(new HashSet<>(Entity.getEntityList()));
  }

  private Set<String> resolveEntityTypes(Set<String> requestedEntities) {
    Set<String> entitiesToResolve = requestedEntities;
    if (entitiesToResolve == null
        || entitiesToResolve.isEmpty()
        || entitiesToResolve.contains(ALL)) {
      entitiesToResolve = new HashSet<>(Entity.getEntityList());
    }

    Set<String> resolvedEntities = new LinkedHashSet<>();
    List<String> skippedEntities = new ArrayList<>();
    List<String> excludedEntities = new ArrayList<>();
    for (String entityType : entitiesToResolve) {
      if (entityType == null || entityType.isBlank() || ALL.equals(entityType)) {
        continue;
      }
      if (EXCLUDED_ENTITY_TYPES.contains(entityType)) {
        excludedEntities.add(entityType);
      } else if (isIndexableEntityType(entityType)) {
        resolvedEntities.add(entityType);
      } else {
        skippedEntities.add(entityType);
      }
    }

    if (!excludedEntities.isEmpty()) {
      LOG.info("Skipping RDF indexing for entity types excluded from RDF: {}", excludedEntities);
    }
    if (!skippedEntities.isEmpty()) {
      LOG.info("Skipping RDF indexing for non repository-backed entity types: {}", skippedEntities);
    }

    return resolvedEntities;
  }

  private boolean isIndexableEntityType(String entityType) {
    try {
      Entity.getEntityRepository(entityType);
      return true;
    } catch (Exception e) {
      return false;
    }
  }
}
