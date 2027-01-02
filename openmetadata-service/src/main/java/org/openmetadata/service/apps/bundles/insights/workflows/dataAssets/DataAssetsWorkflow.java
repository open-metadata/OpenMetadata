package org.openmetadata.service.apps.bundles.insights.workflows.dataAssets;

import static org.openmetadata.service.apps.bundles.insights.DataInsightsApp.getDataStreamName;
import static org.openmetadata.service.apps.bundles.insights.utils.TimestampUtils.END_TIMESTAMP_KEY;
import static org.openmetadata.service.apps.bundles.insights.utils.TimestampUtils.START_TIMESTAMP_KEY;
import static org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.enricher.EnrichmentContext.PARENT_TABLE_IDS_KEY;
import static org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.enricher.EnrichmentContext.SNAPSHOT_TIMESTAMP_KEY;
import static org.openmetadata.service.apps.logging.AppRunLogAppender.MDC_APP_RUN_ID;
import static org.openmetadata.service.workflows.searchIndex.ReindexingUtil.ENTITY_TYPE_KEY;
import static org.openmetadata.service.workflows.searchIndex.ReindexingUtil.getInitialStatsForEntities;
import static org.openmetadata.service.workflows.searchIndex.ReindexingUtil.getSearchIndexFields;

import com.google.common.annotations.VisibleForTesting;
import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import es.co.elastic.clients.transport.TransportException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.core5.http.MessageConstraintException;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.apps.bundles.insights.DataInsightsApp;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsStreamLifecycle;
import org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchConfiguration;
import org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchInterface;
import org.openmetadata.service.apps.bundles.insights.utils.TimestampUtils;
import org.openmetadata.service.apps.bundles.insights.workflows.DataInsightsWorkflow;
import org.openmetadata.service.apps.bundles.insights.workflows.WorkflowStats;
import org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.DataInsightsElasticSearchProcessor;
import org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.DataInsightsEntityEnricherProcessor;
import org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.DataInsightsOpenSearchProcessor;
import org.openmetadata.service.exception.SearchIndexException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchIndexSink;
import org.openmetadata.service.search.opensearch.OpenSearchIndexSink;
import org.openmetadata.service.workflows.interfaces.Processor;
import org.openmetadata.service.workflows.interfaces.Sink;
import org.openmetadata.service.workflows.interfaces.TaggedOperation;
import org.openmetadata.service.workflows.searchIndex.PaginatedEntitiesSource;
import org.slf4j.MDC;
import os.org.opensearch.client.opensearch._types.OpenSearchException;
import os.org.opensearch.client.transport.httpclient5.ResponseException;

@Slf4j
public class DataAssetsWorkflow implements DataInsightsWorkflow {
  public static final String DATA_STREAM_KEY = "DataStreamKey";
  public static final String ENTITY_TYPE_FIELDS_KEY = "EnityTypeFields";
  private static final String ALL_ENTITIES = "all";
  private static final String HEADER_COUNT_MESSAGE = "Maximum header count exceeded";
  private static final int MAX_LOGGED_CAUSES = 5;
  private static final int MAX_FRAMES_PER_CAUSE = 20;

  private final DataAssetsConfig dataAssetsConfig;
  private final int retentionDays = 30;
  private final Long startTimestamp;
  private final Long endTimestamp;
  private final long snapshotTimestamp;
  private final int batchSize;
  private final boolean backfillRun;
  private final TestCaseSnapshotStore testCaseSnapshots;
  private final SearchRepository searchRepository;
  private final CollectionDAO collectionDAO;
  private final List<PaginatedEntitiesSource> sources = new ArrayList<>();
  private final Set<String> entityTypes;
  private final DataInsightsSearchConfiguration dataInsightsSearchConfiguration;
  private final DataInsightsSearchInterface searchInterface;

  DataInsightsEntityEnricherProcessor entityEnricher;
  private Processor entityProcessor;
  private Sink searchIndexSink;
  private DataInsightsExtensions extensions;
  @Getter private final WorkflowStats workflowStats = new WorkflowStats("DataAssetsWorkflow");

  private volatile boolean stopped = false;
  private volatile ExecutorService executor;

  public DataAssetsWorkflow(
      DataAssetsConfig dataAssetsConfig,
      Long timestamp,
      int batchSize,
      Optional<DataInsightsApp.Backfill> backfill,
      Set<String> entityTypes,
      CollectionDAO collectionDAO,
      SearchRepository searchRepository,
      DataInsightsSearchInterface searchInterface) {
    if (backfill.isPresent()) {
      Long oldestPossibleTimestamp =
          TimestampUtils.getStartOfDayTimestamp(
              TimestampUtils.subtractDays(timestamp, retentionDays));

      this.endTimestamp =
          TimestampUtils.getEndOfDayTimestamp(
              Collections.max(
                  List.of(TimestampUtils.getTimestampFromDateString(backfill.get().endDate()))));
      this.startTimestamp =
          TimestampUtils.getStartOfDayTimestamp(
              Collections.max(
                  List.of(
                      TimestampUtils.getTimestampFromDateString(backfill.get().startDate()),
                      oldestPossibleTimestamp)));

      if (oldestPossibleTimestamp.equals(TimestampUtils.getStartOfDayTimestamp(endTimestamp))) {
        LOG.warn(
            "Backfill won't happen because the set date is before the limit of {}",
            oldestPossibleTimestamp);
      }
    } else {
      this.endTimestamp = TimestampUtils.getEndOfDayTimestamp(timestamp);
      this.startTimestamp =
          TimestampUtils.getStartOfDayTimestamp(TimestampUtils.subtractDays(timestamp, 1));
    }

    this.batchSize = batchSize;
    this.backfillRun = backfill.isPresent();
    this.testCaseSnapshots =
        new TestCaseSnapshotStore(
            searchRepository.getSearchClient(), searchRepository.getClusterAlias());
    this.snapshotTimestamp = timestamp;
    this.searchRepository = searchRepository;
    this.collectionDAO = collectionDAO;
    this.entityTypes = entityTypes;
    this.searchInterface = searchInterface;
    this.dataInsightsSearchConfiguration = searchInterface.readDataInsightsSearchConfiguration();
    this.dataAssetsConfig = dataAssetsConfig;
  }

  private void initialize() {
    Stats stats = getInitialStatsForEntities(entityTypes);
    int totalRecords = stats.getJobStats().getTotalRecords();

    Set<String> entityTypesToProcess = getEntityTypesToProcess();

    entityTypes.stream()
        .filter(
            entityType ->
                dataAssetsConfig.getEntities().equals(Set.of(ALL_ENTITIES))
                    || dataAssetsConfig.getEntities().contains(entityType)
                    || (Entity.TEST_CASE.equals(entityType)
                        && dataAssetsConfig.getEntities().contains(Entity.TABLE)))
        .filter(
            entityType ->
                entityTypesToProcess.equals(Set.of(ALL_ENTITIES))
                    || entityTypesToProcess.contains(entityType))
        .sorted(Comparator.comparing(entityType -> !Entity.TEST_CASE.equals(entityType)))
        .forEach(
            entityType -> {
              List<String> fields = getSearchIndexFields(entityType);
              ListFilter filter = getListFilter(entityType);
              PaginatedEntitiesSource source =
                  new PaginatedEntitiesSource(entityType, batchSize, fields, filter)
                      .withName(String.format("[DataAssetsWorkflow] %s", entityType));
              sources.add(source);
            });

    this.entityEnricher = new DataInsightsEntityEnricherProcessor(totalRecords);
    if (searchRepository.getSearchType().equals(ElasticSearchConfiguration.SearchType.OPENSEARCH)) {
      this.entityProcessor = new DataInsightsOpenSearchProcessor(totalRecords);
      this.searchIndexSink =
          new OpenSearchIndexSink(
              searchRepository,
              totalRecords,
              searchRepository.getSearchConfiguration().getPayLoadSize());
    } else {
      this.entityProcessor = new DataInsightsElasticSearchProcessor(totalRecords);
      this.searchIndexSink =
          new ElasticSearchIndexSink(
              searchRepository,
              totalRecords,
              searchRepository.getSearchConfiguration().getPayLoadSize());
    }
  }

  private ListFilter getListFilter(String entityType) {
    ListFilter filter = null;

    // data product does not support soft delete
    if (!entityType.equals("dataProduct")) {
      filter = new ListFilter();
      if (dataAssetsConfig.getServiceFilter() != null) {
        filter =
            filter.addQueryParam("service", dataAssetsConfig.getServiceFilter().getServiceName());
      }
    } else {
      filter = new ListFilter(Include.ALL);
    }

    return filter;
  }

  private Set<String> getEntityTypesToProcess() {
    if (dataAssetsConfig.getServiceFilter() != null) {
      final Set<String> selected =
          new HashSet<>(
              Entity.getEntityTypeInService(dataAssetsConfig.getServiceFilter().getServiceType()));
      if (selected.contains(Entity.TABLE)) {
        selected.add(Entity.TEST_CASE);
      }
      return selected;
    } else {
      return Set.of(ALL_ENTITIES);
    }
  }

  private int computeConcurrencyBudget() {
    int cpuBudget = Math.max(1, Runtime.getRuntime().availableProcessors() * 2);

    try {
      var applicationConfig = OpenMetadataApplicationConfigHolder.getInstance();
      int poolSize = applicationConfig.getDataSourceFactory().getMaxSize();
      int configuredBudget =
          applicationConfig.getAsyncOperationsConfiguration().getDataInsightsMaxConcurrentDbTasks();
      return computeConcurrencyBudget(cpuBudget, poolSize, configuredBudget);
    } catch (Exception e) {
      LOG.warn(
          "Could not determine database pool size, using default concurrency budget: {}",
          e.getMessage());
    }
    return Math.min(
        cpuBudget,
        new org.openmetadata.service.config.AsyncOperationsConfiguration()
            .getDataInsightsMaxConcurrentDbTasks());
  }

  static int computeConcurrencyBudget(int cpuBudget, int poolSize, int configuredBudget) {
    int databaseBudget = Math.max(1, poolSize / 10);
    return Math.max(1, Math.min(configuredBudget, Math.min(cpuBudget, databaseBudget)));
  }

  @Override
  public void process() throws SearchIndexException {
    if (!dataAssetsConfig.getEnabled() || stopped) {
      return;
    }
    LOG.info("[Data Insights] Processing Data Assets Insights.");
    initialize();
    DataInsightsExtension.RunContext runContext =
        new DataInsightsExtension.RunContext(
            UUID.randomUUID().toString(),
            System.currentTimeMillis(),
            snapshotTimestamp,
            collectionDAO,
            searchRepository,
            dataAssetsConfig,
            () -> stopped);
    try (DataInsightsExtensions runExtensions = DataInsightsExtensions.open(runContext)) {
      this.extensions = runExtensions;
      processSources();
      if (!stopped && !workflowStats.hasFailed()) {
        runExtensions.complete();
      }
    } catch (CancellationException ex) {
      stopped = true;
      LOG.info("[Data Insights] Data Assets workflow stopped: {}", ex.getMessage());
    } finally {
      this.extensions = null;
    }
  }

  private void processSources() throws SearchIndexException {
    Map<String, Object> contextData = new HashMap<>();

    contextData.put(START_TIMESTAMP_KEY, startTimestamp);
    contextData.put(END_TIMESTAMP_KEY, endTimestamp);

    int budget = computeConcurrencyBudget();
    LOG.info("[Data Insights] Using concurrency budget of {} virtual threads.", budget);

    for (PaginatedEntitiesSource source : sources) {
      if (stopped) {
        break;
      }
      final boolean testCases = Entity.TEST_CASE.equals(source.getEntityType());
      if (testCases && backfillRun) {
        continue;
      }
      if (testCases) {
        beginTestCaseCapture();
        contextData.put(SNAPSHOT_TIMESTAMP_KEY, snapshotTimestamp);
      } else {
        contextData.remove(SNAPSHOT_TIMESTAMP_KEY);
        new DataAssetsStreamLifecycle(searchRepository.getSearchClient(), searchInterface)
            .reconcile(
                getDataStreamName(searchRepository.getClusterAlias(), source.getEntityType()),
                dataAssetsConfig.getRetention(),
                System.currentTimeMillis());
        deletePreviousSnapshots(
            getDataStreamName(searchRepository.getClusterAlias(), source.getEntityType()),
            getDataStreamName(searchInterface.getClusterAlias(), source.getEntityType()));
      }
      contextData.put(
          DATA_STREAM_KEY,
          getDataStreamName(searchInterface.getClusterAlias(), source.getEntityType()));
      contextData.put(ENTITY_TYPE_KEY, source.getEntityType());
      contextData.put(
          ENTITY_TYPE_FIELDS_KEY,
          searchInterface.getEntityAttributeFields(
              dataInsightsSearchConfiguration, source.getEntityType()));

      processSource(source, Map.copyOf(contextData), budget);
      if (testCases && !stopped && !workflowStats.hasFailed()) {
        completeTestCaseCapture();
      }
    }
  }

  /**
   * Processes entities from {@code source} in parallel using virtual threads. Concurrency is
   * bounded by a semaphore with {@code budget} permits. Bulk operations produced by each thread are
   * collected in a concurrent queue and flushed to the search index after each batch. The method
   * blocks until all entities in a batch complete before reading the next one.
   */
  private void processSource(
      PaginatedEntitiesSource source, Map<String, Object> contextData, int budget)
      throws SearchIndexException {
    Semaphore concurrencyLimit = new Semaphore(budget);
    ConcurrentLinkedQueue<TaggedOperation<?>> opsQueue = new ConcurrentLinkedQueue<>();
    int sinkFailuresBefore = searchIndexSink.getStats().getFailedRecords();
    String terminalFailure = null;

    try (ExecutorService sourceExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
      this.executor = sourceExecutor;

      String keysetCursor = null;
      while (!stopped) {
        try {
          ResultList<? extends EntityInterface<?>> batch = source.readNextKeyset(keysetCursor);
          keysetCursor = batch.getPaging().getAfter();

          if (batch.getData().isEmpty()) {
            if (!batch.getErrors().isEmpty()) {
              int readErrorCount = batch.getErrors().size();
              source.updateStats(0, readErrorCount);
            }
            if (keysetCursor == null) {
              break;
            }
            continue;
          }

          final TestCaseSnapshotStore.Coverage coverage = loadTestCaseCoverage(source, batch);
          final Map<String, Object> batchContext = new HashMap<>(contextData);
          batchContext.put(PARENT_TABLE_IDS_KEY, testCaseParentIds(source, batch));
          final Map<String, Object> enrichmentContext = Map.copyOf(batchContext);
          extensions.beforeBatch(batch.getData());
          record EntityFuture(EntityInterface<?> entity, Future<Void> future) {}
          List<EntityFuture> entityFutures = new ArrayList<>();
          for (EntityInterface<?> entity : batch.getData()) {
            entityFutures.add(
                new EntityFuture(
                    entity,
                    sourceExecutor.submit(
                        () -> {
                          concurrencyLimit.acquire();
                          try {
                            List<Map<String, Object>> enriched =
                                entityEnricher.enrichSingle(entity, enrichmentContext);
                            if (Entity.TABLE.equals(source.getEntityType())) {
                              enriched.forEach(coverage::enrich);
                            }
                            enriched.forEach(extensions::enrich);
                            List<?> bulkOps =
                                (List<?>) entityProcessor.process(enriched, contextData);
                            EntityReference ref = entity.getEntityReference();
                            bulkOps.forEach(op -> opsQueue.add(new TaggedOperation<>(op, ref)));
                          } finally {
                            concurrencyLimit.release();
                          }
                          return null;
                        })));
          }

          int batchSuccess = 0;
          int batchFailed = 0;
          for (EntityFuture ef : entityFutures) {
            try {
              ef.future().get();
              batchSuccess++;
            } catch (ExecutionException e) {
              batchFailed++;
              LOG.debug(
                  "[DataAssetsWorkflow] Failed to process entity '{}' (type={}): {}",
                  ef.entity().getFullyQualifiedName(),
                  source.getEntityType(),
                  e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
            }
          }

          drainAndFlush(opsQueue);

          batchFailed += batch.getErrors().size();
          source.updateStats(batchSuccess, batchFailed);
          if (batchFailed > 0) {
            workflowStats.addFailure(
                "Failed to snapshot %d entities from %s".formatted(batchFailed, source.getName()));
          }

          if (keysetCursor == null) {
            break;
          }
        } catch (SearchIndexException ex) {
          source.updateStats(
              ex.getIndexingError().getSuccessCount(), ex.getIndexingError().getFailedCount());
          terminalFailure = "search indexing error: " + ex.getMessage();
          break;
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          stopped = true;
          terminalFailure = "asset scan was interrupted";
          break;
        }
      }
    } finally {
      this.executor = null;
    }

    try {
      drainAndFlush(opsQueue);
    } finally {
      recordSourceFailure(source, sinkFailuresBefore, terminalFailure);
      updateWorkflowStats(source.getName(), source.getStats());
      mergeEnricherStepStats();
    }
  }

  private String serviceFilter() {
    return dataAssetsConfig.getServiceFilter() == null
        ? null
        : dataAssetsConfig.getServiceFilter().getServiceName();
  }

  private void beginTestCaseCapture() throws SearchIndexException {
    try {
      testCaseSnapshots.beginCapture(
          snapshotTimestamp, serviceFilter(), dataAssetsConfig.getRetention());
    } catch (IOException e) {
      throw snapshotFailure(e);
    }
  }

  private void completeTestCaseCapture() throws SearchIndexException {
    try {
      testCaseSnapshots.completeCapture(snapshotTimestamp, serviceFilter());
    } catch (IOException e) {
      throw snapshotFailure(e);
    }
  }

  private TestCaseSnapshotStore.Coverage loadTestCaseCoverage(
      PaginatedEntitiesSource source, ResultList<? extends EntityInterface<?>> batch)
      throws SearchIndexException {
    try {
      return Entity.TABLE.equals(source.getEntityType())
          ? testCaseSnapshots.loadCoverage(
              batch.getData().stream().map(Table.class::cast).toList(),
              startTimestamp,
              endTimestamp)
          : new TestCaseSnapshotStore.Coverage(Map.of());
    } catch (IOException e) {
      throw new SearchIndexException(
          snapshotError(e).withSuccessCount(0).withFailedCount(batch.getData().size()));
    }
  }

  private Map<String, UUID> testCaseParentIds(
      PaginatedEntitiesSource source, ResultList<? extends EntityInterface<?>> batch) {
    if (!Entity.TEST_CASE.equals(source.getEntityType())) {
      return Map.of();
    }
    final List<String> fqns =
        batch.getData().stream()
            .map(TestCase.class::cast)
            .map(testCase -> EntityLink.parse(testCase.getEntityLink()).getEntityFQN())
            .distinct()
            .toList();
    return collectionDAO.tableDAO().findReferencesByFqns(fqns, Include.NON_DELETED).stream()
        .collect(
            Collectors.toUnmodifiableMap(
                EntityReference::getFullyQualifiedName, EntityReference::getId));
  }

  private static SearchIndexException snapshotFailure(IOException cause) {
    return new SearchIndexException(snapshotError(cause));
  }

  private static IndexingError snapshotError(IOException cause) {
    return new IndexingError().withMessage("Test case snapshot failed: " + cause.getMessage());
  }

  private void recordSourceFailure(
      PaginatedEntitiesSource source, int sinkFailuresBefore, String terminalFailure) {
    int sourceFailures = source.getStats().getFailedRecords();
    int searchRejections =
        Math.max(0, searchIndexSink.getStats().getFailedRecords() - sinkFailuresBefore);
    if (sourceFailures == 0 && searchRejections == 0 && terminalFailure == null) {
      return;
    }
    String detail = terminalFailure == null ? "" : "; " + terminalFailure;
    workflowStats.addFailure(
        "Data Insights source %s failed (%d source/process errors, %d search rejections%s)"
            .formatted(source.getName(), sourceFailures, searchRejections, detail));
  }

  /**
   * Surface per-step enrichment stats (e.g. {@code [Enricher] team}, {@code [Enricher]
   * descriptionSources}) alongside the per-entity-type source stats. The enricher is shared across
   * all entity types processed in this workflow run, so its counters are cumulative across sources
   * — calling this in each source's finally block keeps the workflow's view of the stats current.
   */
  void mergeEnricherStepStats() {
    if (entityEnricher == null) {
      return;
    }
    final Map<String, StepStats> perStep = entityEnricher.getEntityStats();
    for (final Map.Entry<String, StepStats> entry : perStep.entrySet()) {
      workflowStats.updateWorkflowStepStats(
          WorkflowStats.ENRICHER_STEP_PREFIX + entry.getKey(), entry.getValue());
    }
  }

  @SuppressWarnings("unchecked")
  private void drainAndFlush(ConcurrentLinkedQueue<TaggedOperation<?>> queue)
      throws SearchIndexException {
    List<TaggedOperation<?>> batch = new ArrayList<>();
    TaggedOperation<?> tagged;
    while ((tagged = queue.poll()) != null) {
      batch.add(tagged);
    }
    if (!batch.isEmpty()) {
      int failedBefore = searchIndexSink.getStats().getFailedRecords();
      searchIndexSink.write(batch);
      if (searchIndexSink.getStats().getFailedRecords() > failedBefore) {
        workflowStats.addFailure("Search rejected Data Insights snapshot documents");
      }
    }
  }

  @Override
  public void stop() {
    this.stopped = true;
    ExecutorService exec = this.executor;
    if (exec != null) {
      exec.shutdownNow();
    }
  }

  @VisibleForTesting
  void deletePreviousSnapshots(String retentionStream, String replacementStream)
      throws SearchIndexException {
    deleteBasedOnDataRetentionPolicy(retentionStream);
    deleteDataBeforeInserting(replacementStream);
  }

  private void deleteBasedOnDataRetentionPolicy(String dataStreamName) throws SearchIndexException {
    long retentionLimitTimestamp =
        TimestampUtils.subtractDays(System.currentTimeMillis(), dataAssetsConfig.getRetention());
    try {
      searchRepository
          .getSearchClient()
          .deleteByRangeQuery(
              dataStreamName, "@timestamp", null, null, null, retentionLimitTimestamp);
    } catch (Exception cause) {
      throw deleteFailure("retention delete", dataStreamName, cause);
    }
  }

  private void deleteDataBeforeInserting(String dataStreamName) throws SearchIndexException {
    boolean filterByService = dataAssetsConfig.getServiceFilter() != null;
    try {
      if (!filterByService) {
        searchRepository
            .getSearchClient()
            .deleteByRangeQuery(
                dataStreamName, "@timestamp", null, startTimestamp, null, endTimestamp);
      } else {
        searchRepository
            .getSearchClient()
            .deleteByRangeAndTerm(
                dataStreamName,
                "@timestamp",
                null,
                startTimestamp,
                null,
                endTimestamp,
                "service.name.keyword",
                dataAssetsConfig.getServiceFilter().getServiceName());
      }
    } catch (Exception cause) {
      String operation =
          filterByService ? "service-filtered current-window delete" : "current-window delete";
      throw deleteFailure(operation, dataStreamName, cause);
    }
  }

  private static SearchIndexException deleteFailure(
      String operation, String dataStreamName, Exception cause) {
    List<Throwable> causes =
        Stream.iterate(cause, Objects::nonNull, Throwable::getCause)
            .limit(MAX_LOGGED_CAUSES)
            .toList();
    String status = responseStatus(causes);
    String reason = failureReason(causes);
    LOG.error(
        "Data Insights run {}: {} failed for data stream {} (HTTP status {}): {}",
        MDC.get(MDC_APP_RUN_ID),
        operation,
        dataStreamName,
        status,
        reason,
        safeStack(causes));
    String message =
        "Data Insights %s failed for data stream %s (HTTP status %s)"
            .formatted(operation, dataStreamName, status);
    return new SearchIndexException(
        new IndexingError().withMessage(message).withReason(reason), cause);
  }

  private static String responseStatus(List<Throwable> causes) {
    return causes.stream()
        .mapToInt(DataAssetsWorkflow::responseStatusOf)
        .filter(status -> status >= 100 && status <= 599)
        .mapToObj(String::valueOf)
        .findFirst()
        .orElse("unavailable");
  }

  private static int responseStatusOf(Throwable cause) {
    return switch (cause) {
      case OpenSearchException error -> error.status();
      case ResponseException error -> error.status();
      case ElasticsearchException error -> error.status();
      case TransportException error -> error.statusCode();
      default -> 0;
    };
  }

  private static String failureReason(List<Throwable> causes) {
    boolean headerLimit =
        causes.stream()
            .anyMatch(
                cause ->
                    cause instanceof MessageConstraintException
                        && HEADER_COUNT_MESSAGE.equals(cause.getMessage()));
    return headerLimit ? HEADER_COUNT_MESSAGE : causes.getLast().getClass().getSimpleName();
  }

  private static Throwable safeStack(List<Throwable> causes) {
    // Engine exceptions may embed response contents in their messages.
    Throwable safeCause = null;
    for (Throwable original : causes.reversed()) {
      Throwable sanitized = new Throwable(original.getClass().getName(), safeCause);
      StackTraceElement[] frames = original.getStackTrace();
      sanitized.setStackTrace(Arrays.copyOf(frames, Math.min(frames.length, MAX_FRAMES_PER_CAUSE)));
      safeCause = sanitized;
    }
    return safeCause;
  }

  void updateWorkflowStats(final String stepName, final StepStats newStepStats) {
    workflowStats.updateWorkflowStepStats(stepName, newStepStats);
    final Map<String, StepStats> stepStats = workflowStats.getWorkflowStepStats();
    final StepStats overallStats = workflowStats.getWorkflowStats();
    overallStats.setTotalRecords(WorkflowStats.sumTotalRecords(stepStats));
    overallStats.setSuccessRecords(WorkflowStats.sumSuccessRecords(stepStats));
    overallStats.setFailedRecords(WorkflowStats.sumFailedRecords(stepStats));
  }
}
