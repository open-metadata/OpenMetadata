package org.openmetadata.service.apps.bundles.searchIndex;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.DistributedSearchIndexExecutor;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.IndexJobStatus;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.JobRecoveryManager;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.LocalReindexRegistry;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ReindexWriteBlock;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.SearchIndexJob;
import org.openmetadata.service.apps.bundles.searchIndex.promotion.RatioPromotionPolicy;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.EntityTimeSeriesRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.search.DefaultRecreateHandler;
import org.openmetadata.service.search.RecreateIndexHandler;
import org.openmetadata.service.search.ReindexContext;
import org.openmetadata.service.search.SearchDocumentRebuilder;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
public class DistributedIndexingStrategy {
  private static final long MONITOR_POLL_INTERVAL_MS = 2000;
  // The reindex lock holder id the orchestrator took before its preflight, if any.
  private UUID startLock;
  static final String LOST_LOCK_FAILURE =
      "Another reindex took the reindex lock while this one was stalled; this run left the live and"
          + " staged indexes as they were, and its staged indexes are removed by a later run's cleanup";

  private final CollectionDAO collectionDAO;
  private final SearchRepository searchRepository;
  private final EventPublisherJob jobData;
  private final UUID appId;
  private final Long appStartTime;
  private final String createdBy;
  private final ReindexStopSignal stopSignal;
  private final DistributedReindexStatsMapper statsMapper;

  private final CompositeProgressListener listeners = new CompositeProgressListener();
  private final AtomicReference<Stats> currentStats = new AtomicReference<>();
  // Entities the last promotion sweep left on their pre-reindex index, named in the job's error.
  private Set<String> unpromotedEntities = Set.of();

  private volatile DistributedSearchIndexExecutor distributedExecutor;
  private volatile BulkSink searchIndexSink;
  private volatile ReindexingConfiguration config;

  public DistributedIndexingStrategy(
      CollectionDAO collectionDAO,
      SearchRepository searchRepository,
      EventPublisherJob jobData,
      UUID appId,
      Long appStartTime,
      String createdBy,
      ReindexStopSignal stopSignal) {
    this.collectionDAO = collectionDAO;
    this.searchRepository = searchRepository;
    this.jobData = jobData;
    this.appId = appId;
    this.appStartTime = appStartTime;
    this.createdBy = createdBy;
    this.stopSignal = stopSignal;
    this.statsMapper = new DistributedReindexStatsMapper(collectionDAO);
  }

  public void addListener(ReindexingProgressListener listener) {
    listeners.addListener(listener);
  }

  public ExecutionResult execute(ReindexingConfiguration config, ReindexingJobContext context) {
    long startTime = System.currentTimeMillis();
    try {
      return doExecute(config, context, startTime);
    } catch (Exception e) {
      LOG.error("Distributed reindexing failed", e);
      if (searchIndexSink != null) {
        try {
          searchIndexSink.close();
        } catch (Exception closeEx) {
          LOG.error("Error closing search index sink during exception handling", closeEx);
        }
        searchIndexSink = null;
      }
      Stats stats = currentStats.get();
      return ExecutionResult.fromStats(stats, ExecutionResult.Status.FAILED, startTime);
    }
  }

  private ExecutionResult doExecute(
      ReindexingConfiguration config, ReindexingJobContext context, long startTime) {
    this.config = config;
    // CLI --force sets force; it rebuilds every index instead of rewriting live ones in place.
    ReindexTargets targets =
        planTargets(SearchIndexEntityTypes.normalizeEntityTypes(config.entities()), config.force());
    return targets.typesToRead().isEmpty()
        ? ExecutionResult.fromStats(
            initializeTotalRecords(Set.of()), ExecutionResult.Status.COMPLETED, startTime)
        : reindex(targets, startTime);
  }

  /** Which indexes the run rewrites in place and which it rebuilds into new ones. */
  ReindexTargets planTargets(Set<String> requestedTypes, boolean forceRecreate) {
    return ReindexTargets.plan(collectionDAO, searchRepository, requestedTypes, forceRecreate);
  }

  private ExecutionResult reindex(ReindexTargets targets, long startTime) {
    Set<String> entityTypes = targets.typesToRead();
    LOG.info("Starting distributed reindexing for entities: {}", entityTypes);

    Stats stats = initializeTotalRecords(entityTypes);
    currentStats.set(stats);

    int partitionSize = jobData.getPartitionSize() != null ? jobData.getPartitionSize() : 10000;
    distributedExecutor =
        new DistributedSearchIndexExecutor(collectionDAO, partitionSize, stopSignal);
    distributedExecutor.performStartupRecovery();

    distributedExecutor.addListener(listeners);
    if (startLock != null) {
      distributedExecutor.useStartLock(startLock);
    }

    SearchIndexJob distributedJob =
        distributedExecutor.createJob(entityTypes, jobData, createdBy, config);

    LOG.info(
        "Created distributed job {} with {} total records",
        distributedJob.getId(),
        distributedJob.getTotalRecords());

    // Registered until promotion is done so this server's orphan sweep never fails the job while
    // it is still working here, and finishRun() keeps the lock until then for every other server.
    try (LocalReindexRegistry.Registration running =
        LocalReindexRegistry.register(
            distributedJob.getId(), LocalReindexRegistry.Role.COORDINATOR)) {
      return runAndPromote(distributedJob, targets, stats, startTime);
    } catch (RuntimeException e) {
      distributedExecutor.failIfNotStarted(
          "Reindex setup failed before indexing started: " + e.getMessage());
      throw e;
    } finally {
      distributedExecutor.finishRun();
    }
  }

  /** Creates the job under the reindex lock the caller already holds as {@code lockHolder}. */
  public DistributedIndexingStrategy withStartLock(UUID lockHolder) {
    this.startLock = lockHolder;
    return this;
  }

  private ExecutionResult runAndPromote(
      SearchIndexJob distributedJob, ReindexTargets targets, Stats stats, long startTime) {
    searchIndexSink =
        searchRepository.createBulkSink(
            config.batchSize(),
            config.maxConcurrentRequests(),
            config.payloadSize(),
            config.bulkRetryPolicy());
    final RecreateIndexHandler stagedIndexHandler = searchRepository.createReindexHandler();
    if (stagedIndexHandler instanceof DefaultRecreateHandler defaultHandler) {
      defaultHandler.withJobData(jobData);
    }
    final ReindexContext stagedIndexContext = prepareIndexes(stagedIndexHandler, targets);
    runIndexingOrDiscard(distributedJob.getId(), stagedIndexHandler, stagedIndexContext);
    try {
      return finishRun(
          distributedJob.getId(),
          targets,
          stagedIndexHandler,
          stagedIndexContext,
          stats,
          startTime);
    } catch (RuntimeException e) {
      stopRoutingLiveWritesTo(stagedIndexContext);
      throw e;
    }
  }

  private ExecutionResult finishRun(
      UUID jobId,
      ReindexTargets targets,
      RecreateIndexHandler stagedIndexHandler,
      ReindexContext stagedIndexContext,
      Stats stats,
      long startTime) {
    final SearchIndexJob finalJob = distributedExecutor.getJobWithFreshStats();
    final boolean stoppedByWriteBlock = ReindexWriteBlock.isWriteBlockFailure(finalJob);
    final Map<String, Object> metadata = collectFinalStats(stats, finalJob);
    final boolean ownsIndexes = !distributedExecutor.lostReindexLock();
    if (!ownsIndexes) {
      stopRoutingLiveWritesTo(stagedIndexContext);
    }
    boolean allFinished = false;
    if (ownsIndexes) {
      final boolean ranToTheEnd = !isStopped() && !stoppedByWriteBlock;
      if (ranToTheEnd) {
        fillMissingDocuments(stagedIndexContext);
      }
      // Batches are read after startTime, so this run did not rewrite a document read before it.
      final boolean inPlaceFinished =
          !ranToTheEnd || targets.finishInPlace(stagedIndexHandler, stagedIndexContext, startTime);
      allFinished =
          promoteAll(
              jobId,
              stagedIndexHandler,
              stagedIndexContext,
              stats,
              stoppedByWriteBlock,
              inPlaceFinished);
    }
    final Optional<String> failure = runFailure(finalJob, ownsIndexes);
    failure.ifPresent(reason -> metadata.put(ExecutionResult.FAILURE_REASON_KEY, reason));
    return buildResult(
        stats, resultStatus(stats, allFinished, failure.isPresent()), metadata, startTime);
  }

  /**
   * Stops this server's live writes to the staged indexes of a run that lost its lock or failed
   * after its workers started, without deleting them. Promotion was the only step that unregistered them, and this server's own
   * routing outranks the cluster-wide one, so its edits kept going to indexes nothing will promote
   * instead of to the new run's, until a restart.
   */
  private void stopRoutingLiveWritesTo(ReindexContext stagedIndexContext) {
    stagedIndexContext
        .getEntities()
        .forEach(
            entityType ->
                stagedIndexContext
                    .getStagedIndex(entityType)
                    .ifPresent(
                        staged -> searchRepository.unregisterStagedIndex(entityType, staged)));
  }

  /**
   * Why the run failed, if it did. Either another run took the reindex lock while this one was
   * stalled, and this one left every index alone, since promotion moves and deletes indexes by
   * name; or its job was failed (a write block, every worker failing) other than by an abandonment
   * it outlived. A failed job with no failed records used to be reported as completed.
   */
  private Optional<String> runFailure(SearchIndexJob finalJob, boolean ownsIndexes) {
    Optional<String> failure = Optional.empty();
    if (!ownsIndexes) {
      failure = Optional.of(LOST_LOCK_FAILURE);
      distributedExecutor.failRun(LOST_LOCK_FAILURE);
    } else if (finalJob != null
        && finalJob.getStatus() == IndexJobStatus.FAILED
        && !JobRecoveryManager.isAbandonment(finalJob.getErrorMessage())) {
      failure =
          Optional.of(Objects.requireNonNullElse(finalJob.getErrorMessage(), "Reindex failed"));
    }
    return failure;
  }

  /** Creates the new indexes and tells every server which indexes the run writes. */
  private ReindexContext prepareIndexes(
      RecreateIndexHandler stagedIndexHandler, ReindexTargets targets) {
    final ReindexContext context = targets.prepare(stagedIndexHandler);
    try {
      distributedExecutor.updateInPlaceIndexMapping(context.getInPlaceIndexMapping());
      distributedExecutor.updateStagedIndexMapping(context.getStagedIndexMapping());
      if (!context.getEntities().isEmpty()) {
        awaitClusterWideRouting();
      }
    } catch (RuntimeException e) {
      stagedIndexHandler.discardStagedIndexes(context);
      throw e;
    }
    return context;
  }

  /**
   * A run that fails before its workers start never promotes, so its staged indexes are deleted
   * and live writes stop being routed to them; this server's own routing never expires. Once
   * workers ran, entities may already have been promoted, so none is deleted and this server only
   * stops writing to them.
   */
  private void runIndexingOrDiscard(
      UUID jobId, RecreateIndexHandler stagedIndexHandler, ReindexContext stagedIndexContext) {
    try {
      runIndexing(jobId, stagedIndexContext);
    } catch (RuntimeException e) {
      if (distributedExecutor.indexingStarted()) {
        stopRoutingLiveWritesTo(stagedIndexContext);
      } else {
        stagedIndexHandler.discardStagedIndexes(stagedIndexContext);
      }
      throw e;
    }
  }

  private void runIndexing(UUID jobId, ReindexContext stagedIndexContext) {
    distributedExecutor.setAppContext(appId, appStartTime);
    distributedExecutor.execute(searchIndexSink, stagedIndexContext, config);
    monitorDistributedJob(jobId);
    flushAndAwaitSink();
  }

  /** Rows the partitions did not reach are written to each new index before it is promoted. */
  private void fillMissingDocuments(ReindexContext stagedIndexContext) {
    final StagedIndexCompleteness completeness =
        new StagedIndexCompleteness(
            searchRepository, new SearchDocumentRebuilder(searchRepository));
    stagedIndexContext.getStagedIndexMapping().entrySet().stream()
        .filter(staged -> hasRowsToCheck(staged.getKey()))
        .forEach(staged -> fillMissing(completeness, staged.getKey(), staged.getValue()));
  }

  private void fillMissing(
      StagedIndexCompleteness completeness, String entityType, String stagedIndex) {
    try {
      completeness.fillMissing(entityType, stagedIndex, config.getTimeSeriesStartTs(entityType));
    } catch (Exception e) {
      LOG.warn("Could not check {} for rows the run did not write", stagedIndex, e);
    }
  }

  /** Column documents and data insight reports are not rows; some types have no repository. */
  private static boolean hasRowsToCheck(String entityType) {
    return !Entity.TABLE_COLUMN.equals(entityType)
        && !SearchIndexEntityTypes.isDataInsightEntity(entityType)
        && Entity.hasEntityRepository(entityType);
  }

  /** Folds the job's final counts into {@code stats}; returns the run's result metadata. */
  private Map<String, Object> collectFinalStats(Stats stats, SearchIndexJob finalJob) {
    final Map<String, Object> metadata = new HashMap<>();
    if (finalJob != null) {
      final StepStats sinkStats = searchIndexSink != null ? searchIndexSink.getStats() : null;
      updateStatsFromDistributedJob(stats, finalJob, sinkStats);
      final StepStats sinkVectorStats =
          searchIndexSink != null ? searchIndexSink.getVectorStats() : null;
      if (sinkVectorStats != null && sinkVectorStats.getTotalRecords() > 0) {
        stats.setVectorStats(sinkVectorStats);
      }
      if (finalJob.getServerStats() != null && !finalJob.getServerStats().isEmpty()) {
        metadata.put("serverStats", finalJob.getServerStats());
        metadata.put("serverCount", finalJob.getServerStats().size());
        metadata.put("distributedJobId", finalJob.getId().toString());
      }
    }
    currentStats.set(stats);
    return metadata;
  }

  /**
   * Promotes every entity not promoted during the run, then flips the job from PROMOTING to its
   * terminal status. The job stayed non-terminal until now, so the pod was not torn down
   * mid-promotion.
   */
  private boolean promoteAll(
      UUID jobId,
      RecreateIndexHandler stagedIndexHandler,
      ReindexContext stagedIndexContext,
      Stats stats,
      boolean stoppedByWriteBlock,
      boolean inPlaceFinished) {
    final boolean allPromoted =
        finalizeAllEntityReindex(
            jobId,
            stagedIndexHandler,
            stagedIndexContext,
            !isStopped() && !hasIncompleteProcessing(stats),
            stoppedByWriteBlock);
    final boolean allFinished = allPromoted && inPlaceFinished;
    distributedExecutor.markPromotionComplete(jobId, allFinished, unpromotedEntities);
    return allFinished;
  }

  private ExecutionResult.Status resultStatus(Stats stats, boolean allFinished, boolean failed) {
    final ExecutionResult.Status status = determineStatus(stats);
    final boolean staleIndexesLeft = !allFinished && status == ExecutionResult.Status.COMPLETED;
    if (staleIndexesLeft) {
      LOG.error(
          "Reindex finished but a staged index could not be promoted or an index rewritten in "
              + "place could not be cleaned up; reporting COMPLETED_WITH_ERRORS so the indexes "
              + "are not treated as a clean rebuild");
    }
    final ExecutionResult.Status promotedStatus =
        staleIndexesLeft ? ExecutionResult.Status.COMPLETED_WITH_ERRORS : status;
    return failed ? ExecutionResult.Status.FAILED : promotedStatus;
  }

  private ExecutionResult buildResult(
      Stats stats, ExecutionResult.Status status, Map<String, Object> metadata, long startTime) {
    StatsReconciler.reconcile(stats);
    return ExecutionResult.builder()
        .status(status)
        .totalRecords(stats.getJobStats().getTotalRecords())
        .successRecords(stats.getJobStats().getSuccessRecords())
        .failedRecords(stats.getJobStats().getFailedRecords())
        .startTime(startTime)
        .endTime(System.currentTimeMillis())
        .finalStats(stats)
        .metadata(metadata)
        .build();
  }

  /**
   * Every server reads the job's staged indexes every few seconds and from then on writes its live
   * edits to them too. Waiting two reads before indexing starts means no entity is read before
   * every server writes there, so an edit taken on another server is in the staged index either way:
   * written by that server, or read by the reindex after the edit reached the database.
   * ADR:2026-12-16-live-writes-reach-both-the-live-and-the-staged-index-on-every-server
   */
  private void awaitClusterWideRouting() {
    try {
      Thread.sleep(routingSettle.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted before indexing started", e);
    }
  }

  private static volatile Duration routingSettle = Duration.ofSeconds(10);

  /** Shortens the wait for every server to route to the staged indexes; tests only. */
  static AutoCloseable useRoutingSettleForTesting(Duration settle) {
    Duration previous = routingSettle;
    routingSettle = settle;
    return () -> routingSettle = previous;
  }

  private void flushAndAwaitSink() {
    if (searchIndexSink == null) {
      return;
    }

    int pendingVectorTasks = searchIndexSink.getPendingVectorTaskCount();
    if (pendingVectorTasks > 0) {
      LOG.info("Waiting for {} pending vector embedding tasks to complete", pendingVectorTasks);
      boolean vectorComplete = searchIndexSink.awaitVectorCompletion(120);
      if (!vectorComplete) {
        LOG.warn("Vector embedding wait timed out - some tasks may not be reflected in stats");
      }
    }

    LOG.info("Flushing sink and waiting for pending bulk requests");
    boolean flushComplete = searchIndexSink.flushAndAwait(60);
    if (!flushComplete) {
      LOG.warn("Sink flush timed out - some requests may not be reflected in stats");
    }

    try {
      searchIndexSink.close();
    } catch (Exception e) {
      LOG.error("Error closing search index sink", e);
    }
  }

  private void monitorDistributedJob(UUID jobId) {
    CountDownLatch completionLatch = new CountDownLatch(1);
    ScheduledExecutorService monitor =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform()
                .name("reindex-distributed-monitor-" + jobId.toString().substring(0, 8))
                .factory());

    try {
      monitor.scheduleAtFixedRate(
          () -> {
            try {
              if (isStopped()) {
                LOG.info("Stop signal received, stopping distributed job");
                distributedExecutor.stop();
                completionLatch.countDown();
                return;
              }

              SearchIndexJob job = distributedExecutor.getJobWithFreshStats();
              if (job == null) {
                completionLatch.countDown();
                return;
              }

              // PROMOTING counts as processing-complete: stop monitoring and let the strategy run
              // the
              // promotion sweep, then flip the job terminal via markPromotionComplete().
              if (job.isProcessingComplete()) {
                LOG.info("Distributed job {} reached status: {}", jobId, job.getStatus());
                completionLatch.countDown();
                return;
              }

              updateStatsFromDistributedJob(currentStats.get(), job, null);
            } catch (Exception e) {
              LOG.error("Error in distributed job monitor task for job {}", jobId, e);
            }
          },
          0,
          MONITOR_POLL_INTERVAL_MS,
          TimeUnit.MILLISECONDS);

      completionLatch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.warn("Distributed job monitoring interrupted");
    } finally {
      monitor.shutdownNow();
      try {
        if (!monitor.awaitTermination(5, TimeUnit.SECONDS)) {
          LOG.warn("Distributed job monitor did not terminate within 5 seconds");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private void updateStatsFromDistributedJob(
      Stats stats, SearchIndexJob distributedJob, StepStats actualSinkStats) {
    statsMapper.updateStats(stats, distributedJob, actualSinkStats, getColumnStats());
  }

  private ExecutionResult.Status determineStatus(Stats stats) {
    if (isStopped()) {
      return ExecutionResult.Status.STOPPED;
    }
    if (hasIncompleteProcessing(stats)) {
      return ExecutionResult.Status.COMPLETED_WITH_ERRORS;
    }
    return ExecutionResult.Status.COMPLETED;
  }

  /**
   * A reindex is considered errored only when there are real failures ({@code failedRecords > 0}).
   *
   * <p>It deliberately does not treat {@code successRecords < totalRecords} as an error.
   * {@code totalRecords} is a pre-count estimate ({@code getEntityTotal} runs {@code COUNT(*)}
   * before reading), and the gap is made up of records that cannot be indexed but are not
   * failures — chiefly stale-relationship warnings (e.g. a {@code testCaseResolutionStatus} whose
   * parent test case was hard-deleted) and rows deleted between the count and the read. Escalating
   * that benign gap marked clean jobs as {@code failed} with {@code failedRecords: 0}.
   */
  private boolean hasIncompleteProcessing(Stats stats) {
    if (stats == null || stats.getJobStats() == null) {
      return false;
    }
    StepStats jobStats = stats.getJobStats();
    long failed = jobStats.getFailedRecords() != null ? jobStats.getFailedRecords() : 0;
    return failed > 0;
  }

  private boolean finalizeAllEntityReindex(
      UUID jobId,
      RecreateIndexHandler indexPromotionHandler,
      ReindexContext stagedIndexContext,
      boolean finalSuccess,
      boolean stoppedByWriteBlock) {
    if (indexPromotionHandler == null || stagedIndexContext == null) {
      return finalSuccess;
    }

    double minRatio =
        config != null ? config.minSuccessRatio() : RatioPromotionPolicy.DEFAULT_MIN_SUCCESS_RATIO;
    DistributedReindexFinalizer finalizer =
        new DistributedReindexFinalizer(
            indexPromotionHandler,
            stagedIndexContext,
            new RatioPromotionPolicy(minRatio),
            entityType -> {
              LocalReindexRegistry.recordProgress(jobId);
              distributedExecutor.retireStagedIndex(entityType);
            });
    finalizer.stoppedByWriteBlock(stoppedByWriteBlock);
    boolean allPromoted =
        finalizer.finalizeRemainingEntities(
            getPromotedEntities(), getFinalEntityStats(), finalSuccess);
    unpromotedEntities = finalizer.unpromotedEntities();
    return allPromoted;
  }

  private StepStats getColumnStats() {
    return searchIndexSink != null ? searchIndexSink.getColumnStats() : null;
  }

  private Set<String> getPromotedEntities() {
    if (distributedExecutor != null && distributedExecutor.getEntityTracker() != null) {
      return distributedExecutor.getEntityTracker().getPromotedEntities();
    }
    return Collections.emptySet();
  }

  private Map<String, SearchIndexJob.EntityTypeStats> getFinalEntityStats() {
    Map<String, SearchIndexJob.EntityTypeStats> finalEntityStats = new HashMap<>();
    if (distributedExecutor == null) {
      mergeInitializedEntityStats(finalEntityStats);
      return finalEntityStats;
    }
    SearchIndexJob finalJob = distributedExecutor.getJobWithFreshStats();
    if (finalJob != null && finalJob.getEntityStats() != null) {
      finalEntityStats.putAll(finalJob.getEntityStats());
    }
    mergeInitializedEntityStats(finalEntityStats);
    return finalEntityStats;
  }

  private void mergeInitializedEntityStats(
      Map<String, SearchIndexJob.EntityTypeStats> finalEntityStats) {
    Stats stats = currentStats.get();
    if (stats == null
        || stats.getEntityStats() == null
        || stats.getEntityStats().getAdditionalProperties() == null) {
      return;
    }

    stats
        .getEntityStats()
        .getAdditionalProperties()
        .forEach(
            (entityType, stepStats) ->
                finalEntityStats.computeIfAbsent(
                    entityType, key -> toEntityTypeStats(key, stepStats)));
  }

  private SearchIndexJob.EntityTypeStats toEntityTypeStats(String entityType, StepStats stepStats) {
    long success = stepStats != null ? statValue(stepStats.getSuccessRecords()) : 0L;
    long failed = stepStats != null ? statValue(stepStats.getFailedRecords()) : 0L;
    long warnings = stepStats != null ? statValue(stepStats.getWarningRecords()) : 0L;
    return SearchIndexJob.EntityTypeStats.builder()
        .entityType(entityType)
        .totalRecords(stepStats != null ? statValue(stepStats.getTotalRecords()) : 0L)
        .processedRecords(success + failed + warnings)
        .successRecords(success)
        .failedRecords(failed)
        .warningRecords(warnings)
        .totalPartitions(0)
        .completedPartitions(0)
        .failedPartitions(0)
        .build();
  }

  private long statValue(Number value) {
    return value != null ? value.longValue() : 0L;
  }

  public Optional<Stats> getStats() {
    return Optional.ofNullable(currentStats.get());
  }

  public boolean isStopped() {
    return stopSignal.isStopRequested();
  }

  Stats initializeTotalRecords(Set<String> entities) {
    Stats stats = new Stats();
    stats.setEntityStats(new org.openmetadata.schema.system.EntityStats());
    stats.setJobStats(new StepStats());
    stats.setReaderStats(new StepStats());
    stats.setProcessStats(new StepStats());
    stats.setSinkStats(new StepStats());
    stats.setVectorStats(new StepStats());

    List<String> ordered = EntityPriority.sortByPriority(entities);
    int total = 0;
    for (String entityType : ordered) {
      int entityTotal = getEntityTotal(entityType);
      total += entityTotal;

      StepStats entityStats = new StepStats();
      entityStats.setTotalRecords(entityTotal);
      entityStats.setSuccessRecords(0);
      entityStats.setFailedRecords(0);
      stats.getEntityStats().getAdditionalProperties().put(entityType, entityStats);
    }

    if (entities.contains(Entity.TABLE)
        && !entities.contains(Entity.TABLE_COLUMN)
        && searchRepository.isColumnIndexingEnabled()) {
      StepStats columnEntityStats = new StepStats();
      columnEntityStats.setTotalRecords(0);
      columnEntityStats.setSuccessRecords(0);
      columnEntityStats.setFailedRecords(0);
      stats.getEntityStats().getAdditionalProperties().put(Entity.TABLE_COLUMN, columnEntityStats);
      LOG.info("Added TABLE_COLUMN stats slot for column indexing tracking");
    }

    stats.getJobStats().setTotalRecords(total);
    stats.getJobStats().setSuccessRecords(0);
    stats.getJobStats().setFailedRecords(0);

    stats.getReaderStats().setTotalRecords(total);
    stats.getReaderStats().setSuccessRecords(0);
    stats.getReaderStats().setFailedRecords(0);

    stats.getProcessStats().setTotalRecords(0);
    stats.getProcessStats().setSuccessRecords(0);
    stats.getProcessStats().setFailedRecords(0);

    stats.getSinkStats().setTotalRecords(0);
    stats.getSinkStats().setSuccessRecords(0);
    stats.getSinkStats().setFailedRecords(0);

    stats.getVectorStats().setTotalRecords(0);
    stats.getVectorStats().setSuccessRecords(0);
    stats.getVectorStats().setFailedRecords(0);

    return stats;
  }

  private int getEntityTotal(String entityType) {
    try {
      String correctedType = SearchIndexEntityTypes.normalizeEntityType(entityType);

      if (!SearchIndexEntityTypes.isTimeSeriesEntity(correctedType)) {
        EntityRepository<?> repository = Entity.getEntityRepository(correctedType);
        return repository.getDao().listCount(repository.getReindexFilter());
      } else {
        // Include.ALL to match PartitionCalculator.getTimeSeriesEntityCount — the two counts
        // must use identical filters or the job total and the partition plan drift apart.
        ListFilter listFilter = new ListFilter(Include.ALL);
        EntityTimeSeriesRepository<?> repository;

        if (SearchIndexEntityTypes.isDataInsightEntity(correctedType)) {
          listFilter.addQueryParam("entityFQNHash", FullyQualifiedName.buildHash(correctedType));
          repository = Entity.getEntityTimeSeriesRepository(Entity.ENTITY_REPORT_DATA);
        } else {
          repository = Entity.getEntityTimeSeriesRepository(correctedType);
        }

        if (config != null) {
          long startTs = config.getTimeSeriesStartTs(correctedType);
          if (startTs > 0) {
            long endTs = System.currentTimeMillis();
            return repository.getTimeSeriesDao().listCount(listFilter, startTs, endTs, false);
          }
        }
        return repository.getTimeSeriesDao().listCount(listFilter);
      }
    } catch (Exception e) {
      LOG.debug("Error getting total for '{}'", entityType, e);
      return 0;
    }
  }

  DistributedSearchIndexExecutor getDistributedExecutor() {
    return distributedExecutor;
  }
}
