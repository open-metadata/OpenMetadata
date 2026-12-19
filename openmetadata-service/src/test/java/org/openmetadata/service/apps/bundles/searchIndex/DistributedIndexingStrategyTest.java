package org.openmetadata.service.apps.bundles.searchIndex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.openmetadata.schema.analytics.ReportData;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexModePlanner.Mode;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.DistributedSearchIndexExecutor;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.EntityCompletionTracker;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.IndexJobStatus;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.LocalReindexRegistry;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ReindexWriteBlock;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.SearchIndexJob;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO;
import org.openmetadata.service.jdbi3.EntityTimeSeriesRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.search.EntityReindexContext;
import org.openmetadata.service.search.RecreateIndexHandler;
import org.openmetadata.service.search.ReindexContext;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.FullyQualifiedName;

class DistributedIndexingStrategyTest {

  private static final UUID APP_ID = UUID.fromString("00000000-0000-0000-0000-000000000011");

  private CollectionDAO collectionDAO;
  private SearchRepository searchRepository;
  private ReindexStopSignal stopSignal;
  private DistributedIndexingStrategy strategy;
  private AutoCloseable noRoutingSettle;

  @BeforeEach
  void setUp() {
    noRoutingSettle = DistributedIndexingStrategy.useRoutingSettleForTesting(Duration.ZERO);
    collectionDAO = mock(CollectionDAO.class);
    searchRepository = mock(SearchRepository.class);
    stopSignal = new ReindexStopSignal();
    strategy =
        new DistributedIndexingStrategy(
            collectionDAO,
            searchRepository,
            new EventPublisherJob(),
            APP_ID,
            1234L,
            "admin",
            stopSignal) {
          // The search cluster is stubbed, so plan what every run did before in-place rewrites.
          @Override
          ReindexTargets planTargets(Set<String> requestedTypes, boolean forceRecreate) {
            return new ReindexTargets(
                searchRepository,
                requestedTypes,
                requestedTypes.stream()
                    .collect(Collectors.toMap(Function.identity(), type -> Mode.NEW_INDEX)));
          }
        };
  }

  @AfterEach
  void restoreRoutingSettle() throws Exception {
    noRoutingSettle.close();
  }

  @Test
  void lifecycleHelpersExposeInjectedStateAndReadTheRunStopSignal() throws Exception {
    ReindexingProgressListener listener = mock(ReindexingProgressListener.class);
    DistributedSearchIndexExecutor executor = mock(DistributedSearchIndexExecutor.class);

    strategy.addListener(listener);

    assertTrue(strategy.getStats().isEmpty());
    assertFalse(strategy.isStopped());
    assertNull(strategy.getDistributedExecutor());
    assertEquals(1, ((CompositeProgressListener) getField("listeners")).getListenerCount());

    setField("distributedExecutor", executor);
    stopSignal.requestStop();

    assertTrue(strategy.isStopped());
    assertNotNull(strategy.getStats());
    assertEquals(executor, strategy.getDistributedExecutor());
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void initializeTotalRecordsBuildsTotalsForRegularAndTimeSeriesEntities() {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    @SuppressWarnings("unchecked")
    EntityTimeSeriesRepository<?> timeSeriesRepository = mock(EntityTimeSeriesRepository.class);
    EntityTimeSeriesDAO timeSeriesDao = mock(EntityTimeSeriesDAO.class);
    String reportDataType = ReportData.ReportDataType.ENTITY_REPORT_DATA.value();

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(7);
    when(timeSeriesRepository.getTimeSeriesDao()).thenReturn(timeSeriesDao);
    when(timeSeriesDao.listCount(any(ListFilter.class))).thenReturn(3);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);
      entityMock
          .when(() -> Entity.getEntityTimeSeriesRepository(Entity.ENTITY_REPORT_DATA))
          .thenReturn(timeSeriesRepository);

      Stats stats = strategy.initializeTotalRecords(Set.of(Entity.TABLE, reportDataType));

      assertEquals(10, stats.getJobStats().getTotalRecords());
      assertEquals(10, stats.getReaderStats().getTotalRecords());
      assertEquals(0, stats.getJobStats().getSuccessRecords());
      assertEquals(0, stats.getSinkStats().getSuccessRecords());
      assertEquals(
          7, stats.getEntityStats().getAdditionalProperties().get(Entity.TABLE).getTotalRecords());
      assertEquals(
          3,
          stats.getEntityStats().getAdditionalProperties().get(reportDataType).getTotalRecords());

      ArgumentCaptor<ListFilter> filterCaptor = ArgumentCaptor.forClass(ListFilter.class);
      verify(timeSeriesDao).listCount(filterCaptor.capture());
      assertEquals(
          FullyQualifiedName.buildHash(reportDataType),
          filterCaptor.getValue().getQueryParams().get("entityFQNHash"));
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void initializeTotalRecordsTracksColumnsWithTablesOnlyWhileColumnIndexingIsOn() {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(7);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);

      when(searchRepository.isColumnIndexingEnabled()).thenReturn(true);
      Stats withColumns = strategy.initializeTotalRecords(Set.of(Entity.TABLE));
      when(searchRepository.isColumnIndexingEnabled()).thenReturn(false);
      Stats withoutColumns = strategy.initializeTotalRecords(Set.of(Entity.TABLE));

      assertNotNull(
          withColumns.getEntityStats().getAdditionalProperties().get(Entity.TABLE_COLUMN));
      assertNull(
          withoutColumns.getEntityStats().getAdditionalProperties().get(Entity.TABLE_COLUMN));
    }
  }

  @Test
  void getEntityTotalUsesConfiguredTimeSeriesWindowAndReturnsZeroOnLookupErrors() throws Exception {
    @SuppressWarnings("unchecked")
    EntityTimeSeriesRepository<?> timeSeriesRepository = mock(EntityTimeSeriesRepository.class);
    EntityTimeSeriesDAO timeSeriesDao = mock(EntityTimeSeriesDAO.class);
    String reportDataType = ReportData.ReportDataType.ENTITY_REPORT_DATA.value();

    when(timeSeriesRepository.getTimeSeriesDao()).thenReturn(timeSeriesDao);
    when(timeSeriesDao.listCount(any(ListFilter.class), anyLong(), anyLong(), eq(false)))
        .thenReturn(4);

    setField(
        "config",
        ReindexingConfiguration.builder().timeSeriesEntityDays(Map.of(reportDataType, 1)).build());

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntityTimeSeriesRepository(Entity.ENTITY_REPORT_DATA))
          .thenReturn(timeSeriesRepository);

      int total =
          (Integer) invokePrivate("getEntityTotal", new Class<?>[] {String.class}, reportDataType);

      assertEquals(4, total);

      @SuppressWarnings("unchecked")
      ArgumentCaptor<ListFilter> filterCaptor = ArgumentCaptor.forClass(ListFilter.class);
      ArgumentCaptor<Long> startCaptor = ArgumentCaptor.forClass(Long.class);
      ArgumentCaptor<Long> endCaptor = ArgumentCaptor.forClass(Long.class);
      verify(timeSeriesDao)
          .listCount(filterCaptor.capture(), startCaptor.capture(), endCaptor.capture(), eq(false));
      assertEquals(
          FullyQualifiedName.buildHash(reportDataType),
          filterCaptor.getValue().getQueryParams().get("entityFQNHash"));
      assertTrue(startCaptor.getValue() > 0);
      assertTrue(endCaptor.getValue() >= startCaptor.getValue());
    }

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntityRepository(Entity.TABLE))
          .thenThrow(new RuntimeException("db unavailable"));

      assertEquals(0, invokePrivate("getEntityTotal", new Class<?>[] {String.class}, Entity.TABLE));
    }
  }

  @Test
  void updateStatsFromDistributedJobPrefersAggregatedServerStats() throws Exception {
    CollectionDAO.SearchIndexServerStatsDAO serverStatsDao =
        mock(CollectionDAO.SearchIndexServerStatsDAO.class);
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000021");
    Stats stats = createBaseStats("table", 20);
    SearchIndexJob distributedJob =
        SearchIndexJob.builder()
            .id(jobId)
            .totalRecords(20)
            .successRecords(14)
            .failedRecords(6)
            .entityStats(
                Map.of(
                    "table",
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType("table")
                        .totalRecords(20)
                        .successRecords(17)
                        .failedRecords(3)
                        .build()))
            .build();

    when(collectionDAO.searchIndexServerStatsDAO()).thenReturn(serverStatsDao);
    when(serverStatsDao.getAggregatedStats(jobId.toString()))
        .thenReturn(
            // 9 counts + 4 timing (reader/process/sink/vector) + 2 partitions
            new CollectionDAO.SearchIndexServerStatsDAO.AggregatedServerStats(
                18, 1, 1, 15, 2, 14, 3, 5, 1, 0, 0, 0, 0, 2, 1));

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      invokePrivate(
          "updateStatsFromDistributedJob",
          new Class<?>[] {Stats.class, SearchIndexJob.class, StepStats.class},
          stats,
          distributedJob,
          new StepStats().withSuccessRecords(8).withFailedRecords(2));
    }

    assertEquals(15, stats.getJobStats().getSuccessRecords());
    assertEquals(6, stats.getJobStats().getFailedRecords());
    assertEquals(20, stats.getReaderStats().getTotalRecords());
    assertEquals(18, stats.getReaderStats().getSuccessRecords());
    assertEquals(1, stats.getReaderStats().getFailedRecords());
    assertEquals(1, stats.getReaderStats().getWarningRecords());
    // 18 rows reached the doc build: 14 indexed, 3 failed, and the remaining one warned
    assertEquals(18, stats.getProcessStats().getTotalRecords());
    assertEquals(14, stats.getProcessStats().getSuccessRecords());
    assertEquals(3, stats.getProcessStats().getFailedRecords());
    assertEquals(1, stats.getProcessStats().getWarningRecords());
    assertEquals(17, stats.getSinkStats().getTotalRecords());
    assertEquals(15, stats.getSinkStats().getSuccessRecords());
    assertEquals(2, stats.getSinkStats().getFailedRecords());
    assertEquals(6, stats.getVectorStats().getTotalRecords());
    assertEquals(5, stats.getVectorStats().getSuccessRecords());
    assertEquals(1, stats.getVectorStats().getFailedRecords());
    assertEquals(
        17, stats.getEntityStats().getAdditionalProperties().get("table").getSuccessRecords());
    assertEquals(
        3, stats.getEntityStats().getAdditionalProperties().get("table").getFailedRecords());
  }

  @Test
  void updateStatsFromDistributedJobFallsBackToLocalSinkAndPartitionStats() throws Exception {
    CollectionDAO.SearchIndexServerStatsDAO serverStatsDao =
        mock(CollectionDAO.SearchIndexServerStatsDAO.class);
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000022");
    SearchIndexJob distributedJob =
        SearchIndexJob.builder()
            .id(jobId)
            .totalRecords(10)
            .successRecords(6)
            .failedRecords(4)
            .entityStats(
                Map.of(
                    "table",
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType("table")
                        .totalRecords(10)
                        .successRecords(6)
                        .failedRecords(4)
                        .build()))
            .build();

    when(collectionDAO.searchIndexServerStatsDAO()).thenReturn(serverStatsDao);
    when(serverStatsDao.getAggregatedStats(jobId.toString())).thenReturn(null);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      Stats withLocalSink = createBaseStats("table", 10);
      invokePrivate(
          "updateStatsFromDistributedJob",
          new Class<?>[] {Stats.class, SearchIndexJob.class, StepStats.class},
          withLocalSink,
          distributedJob,
          new StepStats().withSuccessRecords(8).withFailedRecords(2));

      assertEquals(8, withLocalSink.getJobStats().getSuccessRecords());
      assertEquals(2, withLocalSink.getJobStats().getFailedRecords());
      assertEquals(10, withLocalSink.getReaderStats().getSuccessRecords());
      assertEquals(10, withLocalSink.getSinkStats().getTotalRecords());

      Stats withPartitionStats = createBaseStats("table", 10);
      invokePrivate(
          "updateStatsFromDistributedJob",
          new Class<?>[] {Stats.class, SearchIndexJob.class, StepStats.class},
          withPartitionStats,
          distributedJob,
          null);

      assertEquals(6, withPartitionStats.getJobStats().getSuccessRecords());
      assertEquals(4, withPartitionStats.getJobStats().getFailedRecords());
      assertEquals(10, withPartitionStats.getSinkStats().getTotalRecords());
      assertEquals(
          6,
          withPartitionStats
              .getEntityStats()
              .getAdditionalProperties()
              .get("table")
              .getSuccessRecords());
    }
  }

  @Test
  void updateStatsFromDistributedJobUsesAggregatedServerStatsWhenOnlySinkFailures()
      throws Exception {
    CollectionDAO.SearchIndexServerStatsDAO serverStatsDao =
        mock(CollectionDAO.SearchIndexServerStatsDAO.class);
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000023");
    Stats stats = createBaseStats("table", 10);
    SearchIndexJob distributedJob =
        SearchIndexJob.builder()
            .id(jobId)
            .totalRecords(10)
            .successRecords(8)
            .failedRecords(2)
            .entityStats(
                Map.of(
                    "table",
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType("table")
                        .totalRecords(10)
                        .successRecords(0)
                        .failedRecords(10)
                        .build()))
            .build();

    when(collectionDAO.searchIndexServerStatsDAO()).thenReturn(serverStatsDao);
    when(serverStatsDao.getAggregatedStats(jobId.toString()))
        .thenReturn(
            new CollectionDAO.SearchIndexServerStatsDAO.AggregatedServerStats(
                10, 0, 0, 0, 10, 10, 0, 0, 0, 0, 0, 0, 0, 0, 1));

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      invokePrivate(
          "updateStatsFromDistributedJob",
          new Class<?>[] {Stats.class, SearchIndexJob.class, StepStats.class},
          stats,
          distributedJob,
          new StepStats().withSuccessRecords(8).withFailedRecords(2));
    }

    assertEquals(0, stats.getJobStats().getSuccessRecords());
    assertEquals(10, stats.getJobStats().getFailedRecords());
    assertEquals(10, stats.getSinkStats().getTotalRecords());
    assertEquals(0, stats.getSinkStats().getSuccessRecords());
    assertEquals(10, stats.getSinkStats().getFailedRecords());
  }

  @Test
  void updateStatsFromDistributedJobReconcilesEntityTotalToPartitionPlan() throws Exception {
    // Reproduces the count-discrepancy bug: getEntityTotal() pre-counted 11
    // testCaseResolutionStatus
    // rows, but PartitionCalculator planned partitions for only 9. All 9 indexed cleanly.
    Stats stats = createBaseStats("testCaseResolutionStatus", 11);
    SearchIndexJob distributedJob =
        SearchIndexJob.builder()
            .id(UUID.fromString("00000000-0000-0000-0000-000000000041"))
            .totalRecords(9)
            .successRecords(9)
            .failedRecords(0)
            .entityStats(
                Map.of(
                    "testCaseResolutionStatus",
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType("testCaseResolutionStatus")
                        .totalRecords(9)
                        .successRecords(9)
                        .failedRecords(0)
                        .build()))
            .build();

    invokePrivate(
        "updateStatsFromDistributedJob",
        new Class<?>[] {Stats.class, SearchIndexJob.class, StepStats.class},
        stats,
        distributedJob,
        new StepStats().withSuccessRecords(9).withFailedRecords(0));

    StepStats entity =
        stats.getEntityStats().getAdditionalProperties().get("testCaseResolutionStatus");
    assertEquals(
        9,
        entity.getTotalRecords(),
        "entity total reconciled to the partition plan, not the stale getEntityTotal pre-count");
    assertEquals(9, entity.getSuccessRecords());
    assertEquals(
        9,
        stats.getJobStats().getTotalRecords(),
        "job total no longer carries the phantom 2-record gap");
    assertEquals(9, stats.getJobStats().getSuccessRecords());
    assertEquals(0, stats.getJobStats().getFailedRecords());
  }

  @Test
  void updateStatsFromDistributedJobPropagatesEntityWarnings() throws Exception {
    Stats stats = createBaseStats("testCaseResolutionStatus", 11);
    SearchIndexJob distributedJob =
        SearchIndexJob.builder()
            .id(UUID.fromString("00000000-0000-0000-0000-000000000042"))
            .totalRecords(11)
            .successRecords(9)
            .failedRecords(0)
            .entityStats(
                Map.of(
                    "testCaseResolutionStatus",
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType("testCaseResolutionStatus")
                        .totalRecords(11)
                        .successRecords(9)
                        .failedRecords(0)
                        .warningRecords(2)
                        .build()))
            .build();

    invokePrivate(
        "updateStatsFromDistributedJob",
        new Class<?>[] {Stats.class, SearchIndexJob.class, StepStats.class},
        stats,
        distributedJob,
        new StepStats().withSuccessRecords(9).withFailedRecords(0));

    StepStats entity =
        stats.getEntityStats().getAdditionalProperties().get("testCaseResolutionStatus");
    assertEquals(
        2, entity.getWarningRecords(), "stale-relationship warnings reach the entity stats");
    assertEquals(9, entity.getSuccessRecords());
    assertEquals(
        11,
        entity.getTotalRecords(),
        "total = success + failed + warnings when warnings genuinely occur");
  }

  @Test
  void statusHelpersReportStoppedIncompleteAndCompleteJobs() throws Exception {
    Stats complete = createBaseStats("table", 10);
    complete.getJobStats().setTotalRecords(10);
    complete.getJobStats().setSuccessRecords(10);
    complete.getJobStats().setFailedRecords(0);

    assertEquals(
        ExecutionResult.Status.COMPLETED,
        invokePrivate("determineStatus", new Class<?>[] {Stats.class}, complete));
    assertFalse(
        (Boolean) invokePrivate("hasIncompleteProcessing", new Class<?>[] {Stats.class}, complete));

    Stats warningGap = createBaseStats("table", 10);
    warningGap.getJobStats().setTotalRecords(10);
    warningGap.getJobStats().setSuccessRecords(9);
    warningGap.getJobStats().setFailedRecords(0);

    assertEquals(
        ExecutionResult.Status.COMPLETED,
        invokePrivate("determineStatus", new Class<?>[] {Stats.class}, warningGap),
        "successRecords < totalRecords with zero failures is a warning/orphan gap, not an error");
    assertFalse(
        (Boolean)
            invokePrivate("hasIncompleteProcessing", new Class<?>[] {Stats.class}, warningGap));

    Stats withFailures = createBaseStats("table", 10);
    withFailures.getJobStats().setTotalRecords(10);
    withFailures.getJobStats().setSuccessRecords(8);
    withFailures.getJobStats().setFailedRecords(2);

    assertEquals(
        ExecutionResult.Status.COMPLETED_WITH_ERRORS,
        invokePrivate("determineStatus", new Class<?>[] {Stats.class}, withFailures));
    assertTrue(
        (Boolean)
            invokePrivate("hasIncompleteProcessing", new Class<?>[] {Stats.class}, withFailures));

    stopSignal.requestStop();
    assertEquals(
        ExecutionResult.Status.STOPPED,
        invokePrivate("determineStatus", new Class<?>[] {Stats.class}, complete));
  }

  @Test
  @SuppressWarnings("unchecked")
  void finalizeAllEntityReindexPromotesZeroRecordEntityFromInitializedStats() throws Exception {
    DistributedSearchIndexExecutor executor = mock(DistributedSearchIndexExecutor.class);
    EntityCompletionTracker tracker = mock(EntityCompletionTracker.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = stagedContext("user");

    when(tracker.getPromotedEntities()).thenReturn(Set.of());
    when(executor.getEntityTracker()).thenReturn(tracker);
    when(executor.getJobWithFreshStats())
        .thenReturn(SearchIndexJob.builder().entityStats(Map.of()).build());
    setField("distributedExecutor", executor);
    ((AtomicReference<Stats>) getField("currentStats")).set(createBaseStats("user", 0));

    boolean result =
        (Boolean)
            invokePrivate(
                "finalizeAllEntityReindex",
                new Class<?>[] {
                  UUID.class,
                  RecreateIndexHandler.class,
                  ReindexContext.class,
                  boolean.class,
                  boolean.class
                },
                UUID.randomUUID(),
                indexPromotionHandler,
                stagedIndexContext,
                true,
                false);

    assertTrue(result);
    ArgumentCaptor<EntityReindexContext> contextCaptor =
        ArgumentCaptor.forClass(EntityReindexContext.class);
    ArgumentCaptor<Boolean> successCaptor = ArgumentCaptor.forClass(Boolean.class);
    verify(indexPromotionHandler).finalizeReindex(contextCaptor.capture(), successCaptor.capture());
    assertEquals("user", contextCaptor.getValue().getEntityType());
    assertEquals(Boolean.TRUE, successCaptor.getValue());
  }

  @Test
  void finalizeAllEntityReindexSkipsPromotedEntitiesAndPromotesMissingEntityStats()
      throws Exception {
    DistributedSearchIndexExecutor executor = mock(DistributedSearchIndexExecutor.class);
    EntityCompletionTracker tracker = mock(EntityCompletionTracker.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = new ReindexContext();
    stagedIndexContext.add(
        "table", "table_index", "table_original", "table_staged", Set.of(), "table", List.of());
    stagedIndexContext.add(
        "user",
        "user_index",
        "user_original",
        "user_staged",
        Set.of("user"),
        "user",
        List.of("parent"));
    stagedIndexContext.add(
        "dashboard",
        "dash_index",
        "dash_original",
        "dash_staged",
        Set.of(),
        "dashboard",
        List.of());

    when(tracker.getPromotedEntities()).thenReturn(Set.of("table"));
    when(executor.getEntityTracker()).thenReturn(tracker);
    when(executor.getJobWithFreshStats())
        .thenReturn(
            SearchIndexJob.builder()
                .entityStats(
                    Map.of(
                        "dashboard",
                        SearchIndexJob.EntityTypeStats.builder()
                            .entityType("dashboard")
                            .totalRecords(5)
                            .successRecords(4)
                            .failedRecords(1)
                            .build()))
                .build());
    setField("distributedExecutor", executor);

    boolean result =
        (Boolean)
            invokePrivate(
                "finalizeAllEntityReindex",
                new Class<?>[] {
                  UUID.class,
                  RecreateIndexHandler.class,
                  ReindexContext.class,
                  boolean.class,
                  boolean.class
                },
                UUID.randomUUID(),
                indexPromotionHandler,
                stagedIndexContext,
                true,
                false);

    assertTrue(result);

    ArgumentCaptor<EntityReindexContext> contextCaptor =
        ArgumentCaptor.forClass(EntityReindexContext.class);
    ArgumentCaptor<Boolean> successCaptor = ArgumentCaptor.forClass(Boolean.class);
    verify(indexPromotionHandler, times(2))
        .finalizeReindex(contextCaptor.capture(), successCaptor.capture());

    Map<String, Boolean> outcomes = new java.util.HashMap<>();
    for (int i = 0; i < contextCaptor.getAllValues().size(); i++) {
      outcomes.put(
          contextCaptor.getAllValues().get(i).getEntityType(), successCaptor.getAllValues().get(i));
    }

    // 084c5c2205 flipped the contract: an entity with no stats recorded means the reader
    // did zero work (source had 0 rows, or the entity is driven by a parallel pipeline like
    // vectorEmbedding/RecreateWithEmbeddings). Such entities are now promoted as success so
    // the staged index gets swapped in instead of the job rolling up to FAILED on something
    // that had nothing to fail on. `dashboard` still fails because PromotionPolicy reports its
    // 4/5 (ratio 0.80) below the 0.95 threshold.
    assertEquals(Boolean.TRUE, outcomes.get("user"));
    assertEquals(Boolean.FALSE, outcomes.get("dashboard"));
  }

  @Test
  void flushAndAwaitSinkWaitsForVectorsFlushesAndCloses() throws Exception {
    BulkSink bulkSink = mock(BulkSink.class);
    when(bulkSink.getPendingVectorTaskCount()).thenReturn(2);
    when(bulkSink.awaitVectorCompletion(120)).thenReturn(false);
    when(bulkSink.flushAndAwait(60)).thenReturn(false);

    setField("searchIndexSink", bulkSink);

    invokePrivate("flushAndAwaitSink", new Class<?>[0]);

    verify(bulkSink).awaitVectorCompletion(120);
    verify(bulkSink).flushAndAwait(60);
    verify(bulkSink).close();
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void executeReturnsCompletedResultForSuccessfulSinglePassDistributedRun() throws Exception {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    BulkSink bulkSink = mock(BulkSink.class);
    CollectionDAO.SearchIndexServerStatsDAO serverStatsDao =
        mock(CollectionDAO.SearchIndexServerStatsDAO.class);
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000031");
    SearchIndexJob completedJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.COMPLETED)
            .totalRecords(5)
            .successRecords(5)
            .failedRecords(0)
            .entityStats(
                Map.of(
                    Entity.TABLE,
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType(Entity.TABLE)
                        .totalRecords(5)
                        .successRecords(5)
                        .failedRecords(0)
                        .build()))
            .serverStats(
                Map.of(
                    "server-1",
                    SearchIndexJob.ServerStats.builder()
                        .serverId("server-1")
                        .successRecords(5)
                        .failedRecords(0)
                        .build()))
            .build();
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    AtomicBoolean registeredWhilePromoting = new AtomicBoolean();
    AtomicLong mappedAt = new AtomicLong();
    AtomicLong executedAt = new AtomicLong();
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean()))
        .thenAnswer(
            invocation -> {
              registeredWhilePromoting.set(LocalReindexRegistry.activity(jobId).isPresent());
              return true;
            });
    ReindexContext stagedIndexContext = stagedContext(Entity.TABLE);
    ReindexingConfiguration reindexConfig =
        ReindexingConfiguration.builder()
            .entities(Set.of(Entity.TABLE))
            .batchSize(25)
            .maxConcurrentRequests(3)
            .payloadSize(1024L)
            .build();

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(reindexConfig.entities()))
        .thenReturn(stagedIndexContext);
    when(bulkSink.getPendingVectorTaskCount()).thenReturn(0);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    when(bulkSink.getStats())
        .thenReturn(new StepStats().withSuccessRecords(5).withFailedRecords(0));
    when(bulkSink.getVectorStats()).thenReturn(new StepStats().withTotalRecords(0));
    when(collectionDAO.searchIndexServerStatsDAO()).thenReturn(serverStatsDao);
    when(serverStatsDao.getAggregatedStats(jobId.toString())).thenReturn(null);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) -> {
                  when(mock.createJob(
                          any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                      .thenReturn(completedJob);
                  when(mock.getJobWithFreshStats()).thenReturn(completedJob);
                  doAnswer(invocation -> mappedAt.compareAndSet(0, System.nanoTime()))
                      .when(mock)
                      .updateStagedIndexMapping(any());
                  doAnswer(
                          invocation -> {
                            executedAt.compareAndSet(0, System.nanoTime());
                            return null;
                          })
                      .when(mock)
                      .execute(any(), any(), any());
                });
        AutoCloseable settle =
            DistributedIndexingStrategy.useRoutingSettleForTesting(Duration.ofMillis(150))) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      ExecutionResult result = strategy.execute(reindexConfig, context(jobId));

      assertTrue(
          executedAt.get() - mappedAt.get() >= Duration.ofMillis(150).toNanos(),
          "indexing starts only after every server has had time to route to the staged indexes");
      assertEquals(ExecutionResult.Status.COMPLETED, result.status());
      assertEquals(5, result.totalRecords());
      assertEquals(5, result.successRecords());
      assertEquals(0, result.failedRecords());
      assertEquals(1, result.metadata().get("serverCount"));
      assertEquals(jobId.toString(), result.metadata().get("distributedJobId"));

      DistributedSearchIndexExecutor constructed = executorConstruction.constructed().getFirst();
      verify(constructed).performStartupRecovery();
      verify(constructed).setAppContext(APP_ID, 1234L);
      verify(constructed).execute(bulkSink, stagedIndexContext, reindexConfig);

      // The job counts as running on this server until promotion is done, and the coordinator
      // keeps its lock until then too, so no server's orphan sweep can end it mid-promotion.
      assertTrue(registeredWhilePromoting.get());
      assertTrue(LocalReindexRegistry.activity(jobId).isEmpty());
      InOrder promotionThenRelease = inOrder(constructed);
      promotionThenRelease.verify(constructed).markPromotionComplete(jobId, true, Set.of());
      promotionThenRelease.verify(constructed).finishRun();
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void aRunStoppedByAWriteBlockFailsWithTheBlockAndKeepsLiveIndexes() {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    BulkSink bulkSink = mock(BulkSink.class);
    CollectionDAO.SearchIndexServerStatsDAO serverStatsDao =
        mock(CollectionDAO.SearchIndexServerStatsDAO.class);
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000034");
    String cause =
        ReindexWriteBlock.jobError(
            "server-2", "index [t] blocked by: [TOO_MANY_REQUESTS/12/disk usage exceeded]");
    SearchIndexJob failedJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.FAILED)
            .errorMessage(cause)
            .totalRecords(5)
            .successRecords(2)
            .failedRecords(3)
            .entityStats(
                Map.of(
                    Entity.TABLE,
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType(Entity.TABLE)
                        .totalRecords(5)
                        .successRecords(2)
                        .failedRecords(3)
                        .build()))
            .build();
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = stagedContext(Entity.TABLE);
    ReindexingConfiguration reindexConfig =
        ReindexingConfiguration.builder()
            .entities(Set.of(Entity.TABLE))
            .batchSize(25)
            .maxConcurrentRequests(3)
            .payloadSize(1024L)
            .build();

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(reindexConfig.entities()))
        .thenReturn(stagedIndexContext);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    when(bulkSink.getStats())
        .thenReturn(new StepStats().withSuccessRecords(2).withFailedRecords(3));
    when(collectionDAO.searchIndexServerStatsDAO()).thenReturn(serverStatsDao);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) -> {
                  when(mock.createJob(
                          any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                      .thenReturn(failedJob);
                  when(mock.getJobWithFreshStats()).thenReturn(failedJob);
                })) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      ExecutionResult result = strategy.execute(reindexConfig, context(jobId));

      assertEquals(ExecutionResult.Status.FAILED, result.status());
      assertEquals(cause, result.metadata().get(ExecutionResult.FAILURE_REASON_KEY));
      ArgumentCaptor<EntityReindexContext> promoted =
          ArgumentCaptor.forClass(EntityReindexContext.class);
      verify(indexPromotionHandler).finalizeReindex(promoted.capture(), eq(false));
      assertTrue(promoted.getValue().isStoppedByWriteBlock());
    }
  }

  /**
   * A job failed by its workers has no failed records when they failed before writing any. The
   * run used to report it completed; it reports the job's failure and its cause.
   */
  @Test
  void aJobItsWorkersFailedIsReportedFailedWithTheirCause() {
    String cause =
        "Every reindex worker on server server-1 stopped on an error; the last one: boom";
    FinishedRun run = runEndingWith(failedTableJob(cause, 0), false);

    assertEquals(ExecutionResult.Status.FAILED, run.result().status());
    assertEquals(cause, run.result().metadata().get(ExecutionResult.FAILURE_REASON_KEY));
  }

  /**
   * After a stall the lock lapsed, the sweep failed the job and another run took the lock. This
   * run's promotion would move aliases and delete indexes by name, which the new run is building,
   * so it leaves every index alone, and stops routing this server's live writes to its own staged
   * indexes, which would otherwise outrank the new run's.
   */
  @Test
  void aRunThatLostItsLockToAnotherRunLeavesTheIndexesAlone() {
    FinishedRun run =
        runEndingWith(
            failedTableJob("Job abandoned: no heartbeat for 12 min (a stalled database)", 0), true);

    assertEquals(ExecutionResult.Status.FAILED, run.result().status());
    assertEquals(
        DistributedIndexingStrategy.LOST_LOCK_FAILURE,
        run.result().metadata().get(ExecutionResult.FAILURE_REASON_KEY));
    verify(run.promotionHandler(), never()).finalizeReindex(any(), anyBoolean());
    verify(run.promotionHandler(), never()).discardStagedIndexes(any(ReindexContext.class));
    verify(run.executor()).failRun(DistributedIndexingStrategy.LOST_LOCK_FAILURE);
    verify(searchRepository).unregisterStagedIndex(Entity.TABLE, Entity.TABLE + "_staged");
  }

  /**
   * A run that fails before its workers start never promotes. Its staged indexes are deleted and
   * unregistered; this server's own routing to them never expires, so live writes kept reaching
   * indexes nothing would promote.
   */
  @Test
  void aRunThatFailsBeforeItsWorkersStartDiscardsItsStagedIndexes() {
    FinishedRun run =
        runWith(
            failedTableJob("Reindex could not start on server server-1: timeout", 0),
            mock ->
                doThrow(new IllegalStateException("partitions could not be read"))
                    .when(mock)
                    .execute(any(), any(), any()));

    verify(run.promotionHandler()).discardStagedIndexes(any(ReindexContext.class));
    verify(run.promotionHandler(), never()).finalizeReindex(any(), anyBoolean());
  }

  @Test
  void aSetupInterruptedAfterTheStagedIndexesExistDiscardsThem() {
    FinishedRun run =
        runWith(
            failedTableJob("Reindex setup failed before indexing started: interrupted", 0),
            mock ->
                doThrow(new IllegalStateException("Interrupted before indexing started"))
                    .when(mock)
                    .updateStagedIndexMapping(any()));

    verify(run.promotionHandler()).discardStagedIndexes(any(ReindexContext.class));
  }

  /**
   * Workers ran, so entities may already be live from their staged indexes: none is dropped. This
   * server stops writing to them, as nothing will promote them.
   */
  @Test
  void aRunThatFailsAfterItsWorkersStartedKeepsItsStagedIndexes() {
    FinishedRun run =
        runWith(
            failedTableJob("boom", 0),
            mock -> {
              doThrow(new IllegalStateException("monitor failed"))
                  .when(mock)
                  .execute(any(), any(), any());
              when(mock.indexingStarted()).thenReturn(true);
            });

    verify(run.promotionHandler(), never()).discardStagedIndexes(any(ReindexContext.class));
    verify(searchRepository).unregisterStagedIndex(eq(Entity.TABLE), anyString());
  }

  private record FinishedRun(
      ExecutionResult result,
      RecreateIndexHandler promotionHandler,
      DistributedSearchIndexExecutor executor) {}

  private static SearchIndexJob failedTableJob(String cause, int failedRecords) {
    return SearchIndexJob.builder()
        .id(UUID.fromString("00000000-0000-0000-0000-000000000035"))
        .status(IndexJobStatus.FAILED)
        .errorMessage(cause)
        .totalRecords(5)
        .successRecords(0)
        .failedRecords(failedRecords)
        .build();
  }

  private FinishedRun runEndingWith(SearchIndexJob finalJob, boolean lostLock) {
    return runWith(
        finalJob,
        mock -> {
          when(mock.getJobWithFreshStats()).thenReturn(finalJob);
          when(mock.lostReindexLock()).thenReturn(lostLock);
        });
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private FinishedRun runWith(
      SearchIndexJob finalJob, Consumer<DistributedSearchIndexExecutor> stubs) {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    BulkSink bulkSink = mock(BulkSink.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    lenient().when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = stagedContext(Entity.TABLE);
    ReindexingConfiguration reindexConfig =
        ReindexingConfiguration.builder()
            .entities(Set.of(Entity.TABLE))
            .batchSize(25)
            .maxConcurrentRequests(3)
            .payloadSize(1024L)
            .build();
    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(reindexConfig.entities()))
        .thenReturn(stagedIndexContext);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    lenient().when(bulkSink.getStats()).thenReturn(new StepStats());
    lenient()
        .when(collectionDAO.searchIndexServerStatsDAO())
        .thenReturn(mock(CollectionDAO.SearchIndexServerStatsDAO.class));

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) -> {
                  when(mock.createJob(
                          any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                      .thenReturn(finalJob);
                  stubs.accept(mock);
                })) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      ExecutionResult result = strategy.execute(reindexConfig, context(finalJob.getId()));
      return new FinishedRun(
          result, indexPromotionHandler, executorConstruction.constructed().getFirst());
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void aStagedIndexSetupFailureFailsTheCreatedJobAndEndsTheRun() {
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000033");
    SearchIndexJob createdJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).totalRecords(5).build();
    BulkSink bulkSink = mock(BulkSink.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    ReindexingConfiguration reindexConfig =
        ReindexingConfiguration.builder().entities(Set.of(Entity.TABLE)).build();
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(any()))
        .thenThrow(new IllegalStateException("staged index setup failed"));

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) ->
                    when(mock.createJob(
                            any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                        .thenReturn(createdJob))) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      ExecutionResult result = strategy.execute(reindexConfig, context(jobId));

      assertEquals(ExecutionResult.Status.FAILED, result.status());
      DistributedSearchIndexExecutor constructed = executorConstruction.constructed().getFirst();
      verify(constructed)
          .failIfNotStarted(
              "Reindex setup failed before indexing started: staged index setup failed");
      verify(constructed).finishRun();
      assertTrue(LocalReindexRegistry.activity(jobId).isEmpty());
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void executeNormalizesLegacyEntityAliasesBeforeDistributedSetup() {
    @SuppressWarnings("unchecked")
    EntityTimeSeriesRepository<?> timeSeriesRepository = mock(EntityTimeSeriesRepository.class);
    EntityTimeSeriesDAO timeSeriesDao = mock(EntityTimeSeriesDAO.class);
    BulkSink bulkSink = mock(BulkSink.class);
    UUID jobId = UUID.fromString("00000000-0000-0000-0000-000000000032");
    SearchIndexJob completedJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.COMPLETED)
            .totalRecords(5)
            .successRecords(5)
            .failedRecords(0)
            .entityStats(
                Map.of(
                    Entity.QUERY_COST_RECORD,
                    SearchIndexJob.EntityTypeStats.builder()
                        .entityType(Entity.QUERY_COST_RECORD)
                        .totalRecords(5)
                        .successRecords(5)
                        .failedRecords(0)
                        .build()))
            .build();
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = stagedContext(Entity.QUERY_COST_RECORD);
    ReindexingConfiguration reindexConfig =
        ReindexingConfiguration.builder()
            .entities(Set.of(SearchIndexEntityTypes.QUERY_COST_RESULT))
            .build();

    when(timeSeriesRepository.getTimeSeriesDao()).thenReturn(timeSeriesDao);
    when(timeSeriesDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(Set.of(Entity.QUERY_COST_RECORD)))
        .thenReturn(stagedIndexContext);
    when(bulkSink.getPendingVectorTaskCount()).thenReturn(0);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    when(bulkSink.getStats())
        .thenReturn(new StepStats().withSuccessRecords(5).withFailedRecords(0));
    when(bulkSink.getVectorStats()).thenReturn(new StepStats().withTotalRecords(0));

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) -> {
                  when(mock.createJob(
                          any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                      .thenReturn(completedJob);
                  when(mock.getJobWithFreshStats()).thenReturn(completedJob);
                })) {
      entityMock
          .when(() -> Entity.getEntityTimeSeriesRepository(Entity.QUERY_COST_RECORD))
          .thenReturn(timeSeriesRepository);

      ExecutionResult result = strategy.execute(reindexConfig, context(jobId));

      assertEquals(ExecutionResult.Status.COMPLETED, result.status());
      DistributedSearchIndexExecutor constructed = executorConstruction.constructed().getFirst();
      ArgumentCaptor<Set> entityTypesCaptor = ArgumentCaptor.forClass(Set.class);
      verify(constructed)
          .createJob(
              entityTypesCaptor.capture(),
              any(EventPublisherJob.class),
              eq("admin"),
              eq(reindexConfig));
      assertEquals(Set.of(Entity.QUERY_COST_RECORD), entityTypesCaptor.getValue());
      verify(indexPromotionHandler).reCreateIndexes(Set.of(Entity.QUERY_COST_RECORD));
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void executeReturnsFailedResultWhenDistributedExecutorStartupFails() {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) ->
                    org.mockito.Mockito.doThrow(new RuntimeException("startup failed"))
                        .when(mock)
                        .performStartupRecovery())) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);

      ExecutionResult result =
          strategy.execute(
              ReindexingConfiguration.builder().entities(Set.of(Entity.TABLE)).build(),
              context(APP_ID));

      assertEquals(ExecutionResult.Status.FAILED, result.status());
      assertEquals(5, result.totalRecords());
      assertNotNull(result.finalStats());
      assertEquals(1, executorConstruction.constructed().size());
    }
  }

  /**
   * Regression: a stop that landed before the executor existed had no executor to reach, so it
   * created and started the job the user had stopped. The executor now joins the run's stop signal.
   */
  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void executorJoinsTheRunStopSignal() {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);

    List<Object> executorArguments = new ArrayList<>();
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> ignoredExecutor =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, construction) -> {
                  executorArguments.addAll(construction.arguments());
                  doThrow(new RuntimeException("end the run before job creation"))
                      .when(mock)
                      .performStartupRecovery();
                })) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);

      strategy.execute(
          ReindexingConfiguration.builder().entities(Set.of(Entity.TABLE)).build(),
          context(APP_ID));

      assertTrue(executorArguments.contains(stopSignal));
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void executeClosesSinkAndReturnsFailedWhenDoExecuteThrowsAndSinkCloseAlsoFails()
      throws Exception {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    BulkSink bulkSink = mock(BulkSink.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = stagedContext(Entity.TABLE);

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(Set.of(Entity.TABLE)))
        .thenReturn(stagedIndexContext);
    doThrow(new RuntimeException("close failed")).when(bulkSink).close();

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) -> {
                  when(mock.createJob(
                          any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                      .thenReturn(
                          SearchIndexJob.builder().id(UUID.randomUUID()).totalRecords(5).build());
                  org.mockito.Mockito.doThrow(new RuntimeException("execute failed"))
                      .when(mock)
                      .execute(
                          any(BulkSink.class),
                          any(ReindexContext.class),
                          any(ReindexingConfiguration.class));
                })) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);

      ExecutionResult result =
          strategy.execute(
              ReindexingConfiguration.builder()
                  .entities(Set.of(Entity.TABLE))
                  .batchSize(10)
                  .maxConcurrentRequests(1)
                  .payloadSize(512L)
                  .build(),
              context(APP_ID));

      assertEquals(ExecutionResult.Status.FAILED, result.status());
      verify(bulkSink).close();
    }
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void executeClosesSinkSuccessfullyWhenDoExecuteThrows() throws Exception {
    EntityRepository entityRepository = mock(EntityRepository.class);
    EntityDAO entityDao = mock(EntityDAO.class);
    BulkSink bulkSink = mock(BulkSink.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    when(indexPromotionHandler.finalizeReindex(any(), anyBoolean())).thenReturn(true);
    ReindexContext stagedIndexContext = stagedContext(Entity.TABLE);

    when(entityRepository.getDao()).thenReturn(entityDao);
    when(entityRepository.getReindexFilter()).thenReturn(new ListFilter(Include.ALL));
    when(entityDao.listCount(any(ListFilter.class))).thenReturn(5);
    when(searchRepository.createBulkSink(anyInt(), anyInt(), anyLong(), any(BulkRetryPolicy.class)))
        .thenReturn(bulkSink);
    when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
    when(indexPromotionHandler.reCreateIndexes(Set.of(Entity.TABLE)))
        .thenReturn(stagedIndexContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<DistributedSearchIndexExecutor> executorConstruction =
            mockConstruction(
                DistributedSearchIndexExecutor.class,
                (mock, context) -> {
                  when(mock.createJob(
                          any(Set.class), any(EventPublisherJob.class), eq("admin"), any()))
                      .thenReturn(
                          SearchIndexJob.builder().id(UUID.randomUUID()).totalRecords(5).build());
                  org.mockito.Mockito.doThrow(new RuntimeException("execute failed"))
                      .when(mock)
                      .execute(
                          any(BulkSink.class),
                          any(ReindexContext.class),
                          any(ReindexingConfiguration.class));
                })) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);

      ExecutionResult result =
          strategy.execute(
              ReindexingConfiguration.builder()
                  .entities(Set.of(Entity.TABLE))
                  .batchSize(10)
                  .maxConcurrentRequests(1)
                  .payloadSize(512L)
                  .build(),
              context(APP_ID));

      assertEquals(ExecutionResult.Status.FAILED, result.status());
      verify(bulkSink).close();
      assertNull(getField("searchIndexSink"));
    }
  }

  private Stats createBaseStats(String entityType, int totalRecords) {
    Stats stats = new Stats();
    stats.setEntityStats(
        new org.openmetadata.schema.system.EntityStats()
            .withAdditionalProperty(entityType, new StepStats().withTotalRecords(totalRecords)));
    stats.setJobStats(new StepStats().withTotalRecords(totalRecords));
    stats.setReaderStats(new StepStats().withTotalRecords(totalRecords));
    stats.setProcessStats(new StepStats());
    stats.setSinkStats(new StepStats());
    stats.setVectorStats(new StepStats());
    return stats;
  }

  private ReindexContext stagedContext(String entityType) {
    ReindexContext context = new ReindexContext();
    context.add(
        entityType,
        entityType + "_index",
        entityType + "_original",
        entityType + "_staged",
        Set.of(),
        entityType,
        List.of());
    return context;
  }

  private Object invokePrivate(String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    Method method = DistributedIndexingStrategy.class.getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    return method.invoke(strategy, args);
  }

  private void setField(String fieldName, Object value) throws Exception {
    Field field = DistributedIndexingStrategy.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(strategy, value);
  }

  private Object getField(String fieldName) throws Exception {
    Field field = DistributedIndexingStrategy.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    return field.get(strategy);
  }

  private ReindexingJobContext context(UUID jobId) {
    return new ReindexingJobContext() {
      @Override
      public UUID getJobId() {
        return jobId;
      }

      @Override
      public String getJobName() {
        return "distributed-test";
      }

      @Override
      public Long getStartTime() {
        return 1234L;
      }

      @Override
      public UUID getAppId() {
        return APP_ID;
      }

      @Override
      public String getSource() {
        return "UNIT_TEST";
      }
    };
  }
}
