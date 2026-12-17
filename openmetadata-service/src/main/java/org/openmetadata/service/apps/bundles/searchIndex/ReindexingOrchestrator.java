package org.openmetadata.service.apps.bundles.searchIndex;

import static org.openmetadata.service.apps.scheduler.AppScheduler.ON_DEMAND_JOB;
import static org.openmetadata.service.socket.WebSocketManager.SEARCH_INDEX_JOB_BROADCAST_CHANNEL;

import com.fasterxml.jackson.core.type.TypeReference;
import io.micrometer.core.instrument.Timer;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.configuration.OpenMetadataBaseUrlConfiguration;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.FailureContext;
import org.openmetadata.schema.entity.app.SuccessContext;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.DistributedSearchIndexCoordinator;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.JobRecoveryManager;
import org.openmetadata.service.apps.bundles.searchIndex.listeners.LoggingProgressListener;
import org.openmetadata.service.apps.bundles.searchIndex.listeners.SlackProgressListener;
import org.openmetadata.service.apps.scheduler.OmAppJobListener;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.fitness.ReindexDiskPreflight;
import org.openmetadata.service.socket.WebSocketManager;
import org.slf4j.MDC;

@Slf4j
public class ReindexingOrchestrator {
  private final CollectionDAO collectionDAO;
  private final SearchRepository searchRepository;
  private final OrchestratorContext context;
  private final ReindexStopSignal stopSignal;

  @Getter private EventPublisherJob jobData;
  private volatile DistributedIndexingStrategy activeStrategy;
  // The reindex lock holder id taken before the preflight, handed to the job this run creates.
  private UUID startLock;
  private volatile Map<String, Object> resultMetadata = Collections.emptyMap();

  public ReindexingOrchestrator(
      CollectionDAO collectionDAO,
      SearchRepository searchRepository,
      OrchestratorContext context,
      ReindexStopSignal stopSignal) {
    this.collectionDAO = collectionDAO;
    this.searchRepository = searchRepository;
    this.context = context;
    this.stopSignal = stopSignal;
  }

  public void run(EventPublisherJob initialJobData) {
    this.jobData = initialJobData;
    initializeState();
    initializeJobData();
    stopSignal.onStop(this::recordStop);

    String jobId = UUID.randomUUID().toString().substring(0, 8);
    MDC.put("reindexJobId", jobId);

    ReindexingMetrics metrics = ReindexingMetrics.getInstance();
    Timer.Sample timerSample = null;
    if (metrics != null) {
      metrics.recordJobStarted();
      timerSample = metrics.startJobTimer();
    }

    boolean preparedCluster = false;
    try {
      Optional<String> activeReindex = activeReindex().or(this::takeStartLock);
      if (activeReindex.isPresent()) {
        refuseRun(activeReindex.get());
      } else {
        preparedCluster = true;
        preflightFixes();
        runReindexing();
      }
    } catch (Exception ex) {
      handleExecutionException(ex);
    } finally {
      finalizeJobExecution();
      if (preparedCluster) {
        cleanupOrphanedIndices();
      }
      releaseStartLock();

      if (metrics != null && timerSample != null) {
        EventPublisherJob.Status status = jobData != null ? jobData.getStatus() : null;
        if (status == EventPublisherJob.Status.COMPLETED
            || status == EventPublisherJob.Status.ACTIVE_ERROR) {
          metrics.recordJobCompleted(timerSample);
        } else if (status == EventPublisherJob.Status.STOPPED) {
          metrics.recordJobStopped(timerSample);
        } else {
          metrics.recordJobFailed(timerSample);
        }
      }

      MDC.remove("reindexJobId");
    }
  }

  private void recordStop() {
    LOG.info("Reindexing job is being stopped.");

    if (jobData != null) {
      jobData.setStatus(EventPublisherJob.Status.STOPPED);
    }

    AppRunRecord appRecord = context.getJobRecord();
    appRecord.setStatus(AppRunRecord.Status.STOPPED);
    sanitizeRunRecordConfig(appRecord);
    OmAppJobListener.fillTerminalTimings(appRecord);
    context.storeRunRecord(JsonUtils.pojoToJson(appRecord));
    context.pushStatusUpdate(appRecord, true);
    sendUpdates();

    LOG.info("Reindexing job stopped successfully.");
  }

  private void initializeState() {
    activeStrategy = null;
    resultMetadata = Collections.emptyMap();
  }

  private void initializeJobData() {
    if (jobData == null) {
      jobData = loadJobData();
    }

    if (ON_DEMAND_JOB.equals(context.getJobName())) {
      Map<String, Object> jsonAppConfig =
          JsonUtils.convertValue(jobData, new TypeReference<Map<String, Object>>() {});
      SearchIndexAppConfigSanitizer.removeRemovedOptions(jsonAppConfig);
      context.updateAppConfiguration(jsonAppConfig);
    }
  }

  private EventPublisherJob loadJobData() {
    String appConfigJson = context.getAppConfigJson();
    if (appConfigJson != null) {
      Map<String, Object> appConfig =
          JsonUtils.readValue(appConfigJson, new TypeReference<Map<String, Object>>() {});
      return JsonUtils.convertValue(
          SearchIndexAppConfigSanitizer.copyWithoutRemovedOptions(appConfig),
          EventPublisherJob.class);
    }

    Map<String, Object> appConfig = context.getAppConfiguration();
    if (appConfig != null) {
      return JsonUtils.convertValue(
          SearchIndexAppConfigSanitizer.copyWithoutRemovedOptions(appConfig),
          EventPublisherJob.class);
    }

    LOG.error("Unable to initialize jobData from JobDataMap or App configuration");
    throw new SearchIndexApp.ReindexingException("JobData is not initialized");
  }

  /**
   * Another reindex is already running, on this server or another. Checked before anything else:
   * the preflight deletes rebuild indexes, marks earlier runs stopped and clears failure records,
   * all of which would then belong to the running job. The app scheduler only stops a second run on
   * the same server.
   */
  private Optional<String> activeReindex() {
    Optional<String> active;
    try {
      active =
          new JobRecoveryManager(collectionDAO)
              .checkForBlockingJob()
              .map(
                  job ->
                      String.format(
                          "Another reindex is already %s (job %s); this run was not started.",
                          job.getStatus().name().toLowerCase(Locale.ROOT), job.getId()));
    } catch (RuntimeException e) {
      // Best effort by design: createJob() checks again under the reindex lock.
      LOG.warn("Could not check for a running reindex; the reindex lock still guards the start", e);
      active = Optional.empty();
    }
    return active;
  }

  /**
   * Takes the reindex lock before the preflight marks stale app runs stopped, deletes old failure
   * records and cleans up rebuild indexes, and hands it to the job this run creates. Two triggers on
   * different servers could both pass the active-run check before either created a job, and the
   * slower one's preflight then marked the faster one's app run stopped and deleted its failure
   * records. Returns why the run is refused when another holder has the lock; when the lock cannot
   * be asked for here, the run goes on and createJob() takes it, as before.
   */
  private Optional<String> takeStartLock() {
    final UUID holder = UUID.randomUUID();
    Optional<String> refusal = Optional.empty();
    try {
      if (new DistributedSearchIndexCoordinator(collectionDAO).acquireReindexLockIfFree(holder)) {
        startLock = holder;
      } else {
        refusal = Optional.of("Another reindex is starting or running; this run was not started.");
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not take the reindex lock before the preflight; createJob() takes it", e);
    }
    return refusal;
  }

  /** Frees the start lock unless the job took it over, which renamed its holder. */
  private void releaseStartLock() {
    final UUID holder = startLock;
    startLock = null;
    if (holder != null) {
      try {
        new DistributedSearchIndexCoordinator(collectionDAO).releaseReindexLock(holder);
      } catch (RuntimeException e) {
        LOG.warn("Could not release the reindex start lock {}; it expires by itself", holder, e);
      }
    }
  }

  private void refuseRun(String reason) {
    LOG.warn("Reindex not started: {}", reason);
    jobData.setStatus(EventPublisherJob.Status.FAILED);
    jobData.setFailure(
        new IndexingError().withErrorSource(IndexingError.ErrorSource.JOB).withMessage(reason));
  }

  private void preflightFixes() {
    LOG.info("Running preflight fixes before reindexing");
    markStaleRunningJobsStopped();
    syncIndexTemplates();
    cleanupOrphanedIndicesPreFlight();
  }

  private void syncIndexTemplates() {
    try {
      searchRepository.createOrUpdateIndexTemplates();
      LOG.info("Preflight: synced index templates from indexMapping files");
    } catch (Exception e) {
      LOG.warn("Preflight: failed to sync index templates: {}", e.getMessage());
    }
  }

  private static final String APP_NAME = "SearchIndexingApplication";

  private void markStaleRunningJobsStopped() {
    try {
      AppRunRecord currentRecord = context.getJobRecord();
      if (currentRecord != null && currentRecord.getStartTime() != null) {
        collectionDAO
            .appExtensionTimeSeriesDao()
            .markStaleEntriesStoppedBefore(APP_NAME, currentRecord.getStartTime());
        LOG.info("Preflight: marked stale running jobs as stopped for {}", APP_NAME);
      }
    } catch (Exception e) {
      LOG.warn("Preflight: failed to cleanup stale running jobs: {}", e.getMessage());
    }
  }

  private void cleanupOrphanedIndicesPreFlight() {
    OrphanedIndexCleaner cleaner = new OrphanedIndexCleaner(collectionDAO);
    try {
      OrphanedIndexCleaner.CleanupResult result =
          cleaner.cleanupOrphanedIndices(searchRepository.getSearchClient());
      if (result.found() > 0) {
        LOG.info(
            "Preflight: cleaned up {} orphaned rebuild indices (found={}, failed={})",
            result.deleted(),
            result.found(),
            result.failed());
      }
    } catch (Exception e) {
      LOG.warn("Preflight: failed to cleanup orphaned indices: {}", e.getMessage());
    }
    detachOrphanedIndexesPreFlight(cleaner);
  }

  /**
   * An upgrade that renames or drops an entity type leaves its index behind still attached to the
   * parent aliases the old release gave it, and {@code index=all} keeps querying it with this
   * release's clauses. Reindexing is the point at which the cluster is reconciled against the
   * registry, so it is the point at which the stale alias links go.
   */
  private void detachOrphanedIndexesPreFlight(OrphanedIndexCleaner cleaner) {
    try {
      int detached = cleaner.detachOrphanedIndexesFromAliases(searchRepository);
      if (detached > 0) {
        LOG.info("Preflight: detached {} orphaned index-to-alias links", detached);
      }
    } catch (Exception e) {
      LOG.warn("Preflight: failed to detach orphaned indexes from aliases: {}", e.getMessage());
    }
  }

  private void runReindexing() {
    if (hasNoEntitiesSelected()) {
      completeWithoutEntities();
    } else {
      setupEntities();
      final Optional<String> noDiskRoom =
          ReindexDiskPreflight.check(searchRepository, jobData.getEntities());
      if (noDiskRoom.isPresent()) {
        refuseRun(noDiskRoom.get());
      } else {
        runDistributedReindex();
      }
    }
  }

  private void runDistributedReindex() {
    cleanupOldFailures();
    logJobStart();

    DistributedIndexingStrategy strategy = createDistributedStrategy();
    if (startLock != null) {
      strategy.withStartLock(startLock);
    }
    activeStrategy = strategy;
    registerProgressListeners(strategy);

    ReindexingConfiguration config = buildReindexingConfiguration();
    ExecutionResult result = executeDistributedReindex(strategy, config);
    persistExecutionResult(result);
  }

  private boolean hasNoEntitiesSelected() {
    return jobData.getEntities() == null || jobData.getEntities().isEmpty();
  }

  private void completeWithoutEntities() {
    LOG.info("No entities selected for reindexing, completing immediately");
    jobData.setStatus(EventPublisherJob.Status.COMPLETED);
    jobData.setStats(new Stats());
  }

  private void logJobStart() {
    LOG.info(
        "Search Index Job Started for Entities: {} using staged index promotion",
        jobData.getEntities());
  }

  private DistributedIndexingStrategy createDistributedStrategy() {
    AppRunRecord appRecord = context.getJobRecord();
    return new DistributedIndexingStrategy(
        collectionDAO,
        searchRepository,
        jobData,
        appRecord.getAppId(),
        appRecord.getStartTime(),
        context.getJobName(),
        stopSignal);
  }

  private void registerProgressListeners(DistributedIndexingStrategy strategy) {
    strategy.addListener(context.createProgressListener(jobData));
    strategy.addListener(new LoggingProgressListener());

    if (hasSlackConfig()) {
      strategy.addListener(
          new SlackProgressListener(
              jobData.getSlackBotToken(), jobData.getSlackChannel(), getInstanceUrl()));
    }
  }

  private ReindexingConfiguration buildReindexingConfiguration() {
    ReindexingConfiguration config = ReindexingConfiguration.from(jobData);
    config =
        ReindexingConfiguration.applyAutoTuning(config, searchRepository, countTotalEntities());
    config.applyTo(jobData);
    updateRunRecordConfig(config);
    return config;
  }

  private ExecutionResult executeDistributedReindex(
      DistributedIndexingStrategy strategy, ReindexingConfiguration config) {
    return strategy.execute(config, context.createReindexingContext());
  }

  private void persistExecutionResult(ExecutionResult result) {
    updateJobDataFromResult(result);

    if (jobData.getStats() != null) {
      context.storeRunStats(jobData.getStats());
    }

    if (!result.metadata().isEmpty()) {
      saveResultMetadataToJobRecord(result.metadata());
    }
  }

  private void updateJobDataFromResult(ExecutionResult result) {
    if (result.finalStats() != null) {
      Stats stats = result.finalStats();
      StatsReconciler.reconcile(stats);
      jobData.setStats(stats);
    }

    resultMetadata = result.metadata() != null ? result.metadata() : Collections.emptyMap();

    switch (result.status()) {
      case COMPLETED -> jobData.setStatus(EventPublisherJob.Status.COMPLETED);
      case COMPLETED_WITH_ERRORS -> jobData.setStatus(EventPublisherJob.Status.ACTIVE_ERROR);
      case FAILED -> jobData.setStatus(EventPublisherJob.Status.FAILED);
      case STOPPED -> jobData.setStatus(EventPublisherJob.Status.STOPPED);
    }
    if (result.status() == ExecutionResult.Status.FAILED
        && resultMetadata.get(ExecutionResult.FAILURE_REASON_KEY) instanceof String reason) {
      jobData.setFailure(
          new IndexingError().withErrorSource(IndexingError.ErrorSource.JOB).withMessage(reason));
    }
  }

  private void updateRunRecordConfig(ReindexingConfiguration config) {
    try {
      AppRunRecord appRecord = context.getJobRecord();
      if (appRecord != null) {
        Map<String, Object> configMap = appRecord.getConfig();
        if (configMap != null) {
          SearchIndexAppConfigSanitizer.removeRemovedOptions(configMap);
          configMap.put("batchSize", config.batchSize());
          configMap.put("consumerThreads", config.consumerThreads());
          configMap.put("producerThreads", config.producerThreads());
          configMap.put("queueSize", config.queueSize());
          configMap.put("maxConcurrentRequests", config.maxConcurrentRequests());
          configMap.put("payLoadSize", config.payloadSize());
        }
        context.storeRunRecord(JsonUtils.pojoToJson(appRecord));
      }
    } catch (Exception e) {
      LOG.warn("Failed to update run record with auto-tuned config", e);
    }
  }

  private void saveResultMetadataToJobRecord(Map<String, Object> metadata) {
    try {
      AppRunRecord appRecord = context.getJobRecord();
      SuccessContext successContext = appRecord.getSuccessContext();
      if (successContext == null) {
        successContext = new SuccessContext();
      }

      for (Map.Entry<String, Object> entry : metadata.entrySet()) {
        successContext.withAdditionalProperty(entry.getKey(), entry.getValue());
      }

      if (jobData.getStats() != null) {
        successContext.withAdditionalProperty("stats", jobData.getStats());
      }

      appRecord.setSuccessContext(successContext);
      context.storeRunRecord(JsonUtils.pojoToJson(appRecord));
    } catch (Exception e) {
      LOG.error("Failed to save result metadata to job record", e);
    }
  }

  private void handleExecutionException(Exception ex) {
    DistributedIndexingStrategy strategy = this.activeStrategy;
    if (strategy != null && jobData != null) {
      try {
        strategy.getStats().ifPresent(jobData::setStats);
      } catch (Exception e) {
        LOG.debug("Could not capture strategy stats during exception handling", e);
      }
    }

    if (stopSignal.isStopRequested()) {
      if (jobData != null) {
        jobData.setStatus(EventPublisherJob.Status.STOPPED);
      }
    } else {
      IndexingError error =
          new IndexingError()
              .withErrorSource(IndexingError.ErrorSource.JOB)
              .withMessage("Reindexing Job Exception: " + ex.getMessage());
      LOG.error("Reindexing Job Failed", ex);

      if (jobData != null) {
        jobData.setStatus(EventPublisherJob.Status.FAILED);
        jobData.setFailure(error);
      }
    }
  }

  private void finalizeJobExecution() {
    sendUpdates();

    if (stopSignal.isStopRequested()) {
      AppRunRecord appRecord = context.getJobRecord();
      appRecord.setStatus(AppRunRecord.Status.STOPPED);
      sanitizeRunRecordConfig(appRecord);
      OmAppJobListener.fillTerminalTimings(appRecord);
      context.storeRunRecord(JsonUtils.pojoToJson(appRecord));
    }
  }

  private void sendUpdates() {
    try {
      updateRecordToDbAndNotify();
    } catch (Exception ex) {
      LOG.error("Failed to send updates", ex);
    }
  }

  private void updateRecordToDbAndNotify() {
    AppRunRecord appRecord = context.getJobRecord();
    appRecord.setStatus(AppRunRecord.Status.fromValue(jobData.getStatus().value()));
    sanitizeRunRecordConfig(appRecord);
    OmAppJobListener.fillTerminalTimings(appRecord);

    if (jobData.getFailure() != null) {
      appRecord.setFailureContext(
          new FailureContext().withAdditionalProperty("failure", jobData.getFailure()));
    }

    if (jobData.getStats() != null) {
      SuccessContext successContext = appRecord.getSuccessContext();
      if (successContext == null) {
        successContext = new SuccessContext();
      }
      successContext.withAdditionalProperty("stats", jobData.getStats());

      String distributedJobId = (String) resultMetadata.get("distributedJobId");

      try {
        UUID appId = context.getAppId();
        String jobIdStr =
            distributedJobId != null ? distributedJobId : (appId != null ? appId.toString() : null);
        if (jobIdStr != null) {
          int failureCount = collectionDAO.searchIndexFailureDAO().countFailuresByJobId(jobIdStr);
          if (failureCount > 0) {
            successContext.withAdditionalProperty("failureRecordCount", failureCount);
          }
        }
      } catch (Exception e) {
        LOG.debug("Could not get failure count", e);
      }

      Object serverStats = resultMetadata.get("serverStats");
      if (serverStats != null) {
        successContext.withAdditionalProperty("serverStats", serverStats);
        successContext.withAdditionalProperty("serverCount", resultMetadata.get("serverCount"));
        successContext.withAdditionalProperty("distributedJobId", distributedJobId);
      }

      appRecord.setSuccessContext(successContext);
    }

    // Persist before broadcasting so OmAppJobListener.jobWasExecuted() sees the correct
    // terminal status (FAILED, STOPPED, etc.) rather than the initial RUNNING record,
    // and so the database is consistent before the UI is notified.
    context.storeRunRecord(JsonUtils.pojoToJson(appRecord));

    if (WebSocketManager.getInstance() != null) {
      String messageJson = JsonUtils.pojoToJson(appRecord);
      WebSocketManager.getInstance()
          .broadCastMessageToAll(SEARCH_INDEX_JOB_BROADCAST_CHANNEL, messageJson);
    }
  }

  private void sanitizeRunRecordConfig(AppRunRecord appRecord) {
    if (appRecord != null) {
      SearchIndexAppConfigSanitizer.removeRemovedOptions(appRecord.getConfig());
    }
  }

  private void cleanupOldFailures() {
    try {
      int deleted = collectionDAO.searchIndexFailureDAO().deleteAll();
      if (deleted > 0) {
        LOG.info("Cleaned up {} failure records from previous runs", deleted);
      }
    } catch (Exception e) {
      LOG.warn("Failed to cleanup old failure records", e);
    }
  }

  private void cleanupOrphanedIndices() {
    try {
      OrphanedIndexCleaner cleaner = new OrphanedIndexCleaner(collectionDAO);
      OrphanedIndexCleaner.CleanupResult result =
          cleaner.cleanupOrphanedIndices(searchRepository.getSearchClient());
      if (result.deleted() > 0) {
        LOG.info(
            "Cleaned up {} orphaned rebuild indices on Job End (found={}, failed={})",
            result.deleted(),
            result.found(),
            result.failed());
      }
    } catch (Exception e) {
      LOG.warn("Failed to cleanup orphaned indices on Job End: {}", e.getMessage());
    }
  }

  private void setupEntities() {
    Set<String> entities =
        jobData.getEntities().contains(SearchIndexEntityTypes.ALL)
            ? getAll()
            : jobData.getEntities();
    jobData.setEntities(SearchIndexEntityTypes.normalizeEntityTypes(entities));
  }

  private Set<String> getAll() {
    return new HashSet<>(searchRepository.getIndexedEntityTypes());
  }

  private boolean hasSlackConfig() {
    return jobData.getSlackBotToken() != null
        && !jobData.getSlackBotToken().isEmpty()
        && jobData.getSlackChannel() != null
        && !jobData.getSlackChannel().isEmpty();
  }

  private long countTotalEntities() {
    long total = 0;
    for (String entityType : jobData.getEntities()) {
      try {
        String normalizedEntityType = SearchIndexEntityTypes.normalizeEntityType(entityType);
        if (!SearchIndexEntityTypes.isTimeSeriesEntity(normalizedEntityType)) {
          EntityRepository<?> repository = Entity.getEntityRepository(normalizedEntityType);
          total += repository.getDao().listCount(repository.getReindexFilter());
        }
      } catch (Exception e) {
        LOG.debug("Could not count entities for {}: {}", entityType, e.getMessage());
      }
    }
    return total;
  }

  private String getInstanceUrl() {
    try {
      SystemRepository systemRepository = Entity.getSystemRepository();
      if (systemRepository != null) {
        Settings settings = systemRepository.getOMBaseUrlConfigInternal();
        if (settings != null && settings.getConfigValue() != null) {
          OpenMetadataBaseUrlConfiguration urlConfig =
              (OpenMetadataBaseUrlConfiguration) settings.getConfigValue();
          if (urlConfig != null && urlConfig.getOpenMetadataUrl() != null) {
            return urlConfig.getOpenMetadataUrl();
          }
        }
      }
    } catch (Exception e) {
      LOG.debug("Could not get instance URL from SystemSettings", e);
    }
    return "http://localhost:8585";
  }
}
