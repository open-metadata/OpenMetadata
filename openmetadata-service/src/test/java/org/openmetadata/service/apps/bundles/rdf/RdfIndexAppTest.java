package org.openmetadata.service.apps.bundles.rdf;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.TRIGGER_TYPE_KEY;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.apache.jena.rdf.model.ModelFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.system.EntityError;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.RdfReindexLockDAO;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.RdfReindexLockDAO.RdfReindexLockRecord;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.AppExtensionTimeSeries;
import org.openmetadata.service.rdf.RdfProjectionHealth;
import org.openmetadata.service.rdf.RdfProjectionStateResolver;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.rebuild.RdfDatasetManager.BuildTarget;
import org.openmetadata.service.rdf.storage.CompactionResult;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.storage.RdfStorageLowDiskException;
import org.openmetadata.service.search.SearchRepository;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;

@ExtendWith(MockitoExtension.class)
@DisplayName("RdfIndexApp Tests")
class RdfIndexAppTest {

  @Mock private CollectionDAO collectionDAO;
  @Mock private SearchRepository searchRepository;
  @Mock private EntityRelationshipDAO relationshipDAO;
  @Mock private RdfReindexLockDAO reindexLockDAO;

  private static final CompactionResult COMPACTED =
      new CompactionResult(CompactionResult.Outcome.SUCCEEDED, "1", null, Duration.ZERO);

  private static MockedStatic<RdfRepository> rdfRepositoryMockedStatic;
  private static RdfRepository mockRdfRepository;
  private RdfIndexApp rdfIndexApp;

  private static class TestableRdfIndexApp extends RdfIndexApp {
    private AppRunRecord appRunRecord;
    private JobExecutionContext pushedContext;
    private AppRunRecord pushedRecord;
    private boolean pushedUpdate;

    TestableRdfIndexApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
      super(collectionDAO, searchRepository);
      // The mocked CollectionDAO cannot back the cross-app admission signals; these
      // tests exercise the indexing flow, so the guard always admits.
      admissionGuard =
          new RdfReindexAdmissionGuard(
              collectionDAO, Optional::empty, () -> 0L, waitMs -> {}, 1, 1) {
            @Override
            public Optional<String> currentContention() {
              return Optional.empty();
            }
          };
    }

    @Override
    protected AppRunRecord getJobRecord(JobExecutionContext jobExecutionContext) {
      return appRunRecord;
    }

    @Override
    protected void pushAppStatusUpdates(
        JobExecutionContext jobExecutionContext, AppRunRecord appRecord, boolean update) {
      this.pushedContext = jobExecutionContext;
      this.pushedRecord = appRecord;
      this.pushedUpdate = update;
    }
  }

  @BeforeAll
  static void setUpClass() {
    mockRdfRepository = mock(RdfRepository.class);
    rdfRepositoryMockedStatic = mockStatic(RdfRepository.class);
    rdfRepositoryMockedStatic.when(RdfRepository::getInstance).thenReturn(mockRdfRepository);
    rdfRepositoryMockedStatic.when(RdfRepository::getInstanceOrNull).thenReturn(mockRdfRepository);
  }

  @AfterAll
  static void tearDownClass() {
    if (rdfRepositoryMockedStatic != null) {
      rdfRepositoryMockedStatic.close();
    }
  }

  /** What /rdf/status reports when {@code pushed} is the newest run and a completed run preceded it. */
  private static RdfProjectionState projectionStateAfter(final AppRunRecord pushed) {
    final AppExtensionTimeSeries runStore = mock(AppExtensionTimeSeries.class);
    when(runStore.listAppExtensionByName(eq("RdfIndexApp"), anyInt(), eq(0), eq("status")))
        .thenReturn(
            List.of(
                JsonUtils.pojoToJson(pushed),
                JsonUtils.pojoToJson(
                    new AppRunRecord()
                        .withStatus(AppRunRecord.Status.COMPLETED)
                        .withSuccessContext(
                            RdfProjectionStateResolver.successContextForProjection(null, true)))));
    return new RdfProjectionStateResolver(runStore, () -> false).resolve();
  }

  /** Reads the run history once RDF is on again: the run the app pushed is the only one. */
  private static RdfProjectionStateResolver resolverAfter(final AppRunRecord pushed) {
    final AppExtensionTimeSeries runStore = mock(AppExtensionTimeSeries.class);
    when(runStore.listAppExtensionByName(eq("RdfIndexApp"), anyInt(), eq(0), eq("status")))
        .thenReturn(List.of(JsonUtils.pojoToJson(pushed)));
    return new RdfProjectionStateResolver(runStore, () -> false);
  }

  @AfterEach
  void resetProjectionHealth() {
    RdfProjectionHealth.markReady();
  }

  @BeforeEach
  void setUp() {
    lenient().when(collectionDAO.relationshipDAO()).thenReturn(relationshipDAO);
    lenient().when(collectionDAO.rdfReindexLockDAO()).thenReturn(reindexLockDAO);
    lenient()
        .when(
            reindexLockDAO.tryAcquireLock(
                anyString(), anyString(), anyString(), anyLong(), anyLong()))
        .thenReturn(true);
    lenient().when(mockRdfRepository.isEnabled()).thenReturn(true);
    lenient().when(mockRdfRepository.forRun(null, null, 0)).thenReturn(mockRdfRepository);
    lenient().when(mockRdfRepository.configuredAppendPayloadBytes()).thenReturn(16L << 20);
    // The repository mock is shared by every test, so stub without invoking earlier answers.
    lenient()
        .doAnswer(
            invocation ->
                invocation.<Function<RdfRepository, ?>>getArgument(1).apply(mockRdfRepository))
        .when(mockRdfRepository)
        .withServingWritesPaused(anyString(), any());
    lenient().doReturn(Duration.ofMinutes(5)).when(mockRdfRepository).maintenanceBudget();
    lenient().doReturn(COMPACTED).when(mockRdfRepository).compact(any());
    clearInvocations(mockRdfRepository);
    rdfIndexApp = new RdfIndexApp(collectionDAO, searchRepository);
  }

  @Nested
  @DisplayName("RDF not initialized tests")
  class RdfNotInitializedTests {

    @Test
    @DisplayName("run completes with nothing indexed when RdfRepository was never initialized")
    void runCompletesWhenRepositoryNotInitialized() throws Exception {
      rdfRepositoryMockedStatic.when(RdfRepository::getInstanceOrNull).thenReturn(null);
      rdfRepositoryMockedStatic
          .when(RdfRepository::getInstance)
          .thenThrow(new IllegalStateException("RdfRepository not initialized"));
      try {
        TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
        testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
        EventPublisherJob jobConfig =
            new EventPublisherJob()
                .withEntities(Set.of("table"))
                .withStatus(EventPublisherJob.Status.STARTED);
        var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
        jobDataField.setAccessible(true);
        jobDataField.set(testApp, jobConfig);

        JobExecutionContext context = mock(JobExecutionContext.class);
        JobDetail jobDetail = mock(JobDetail.class);
        lenient().when(context.getJobDetail()).thenReturn(jobDetail);
        lenient().when(jobDetail.getJobDataMap()).thenReturn(new JobDataMap());
        lenient().when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

        assertDoesNotThrow(() -> testApp.execute(context));

        assertEquals(EventPublisherJob.Status.COMPLETED, testApp.getJobData().getStatus());
        assertNull(testApp.getJobData().getFailure());
        assertTrue(testApp.pushedUpdate, "skipped run must push a final status update");
        assertEquals(AppRunRecord.Status.COMPLETED, testApp.pushedRecord.getStatus());
        assertNull(testApp.pushedRecord.getFailureContext());
        assertEquals(
            Boolean.TRUE,
            testApp
                .pushedRecord
                .getSuccessContext()
                .getAdditionalProperties()
                .get("projectionUnchanged"));
        assertEquals(RdfProjectionState.REBUILDING, resolverAfter(testApp.pushedRecord).resolve());
      } finally {
        rdfRepositoryMockedStatic
            .when(RdfRepository::getInstanceOrNull)
            .thenReturn(mockRdfRepository);
        rdfRepositoryMockedStatic.when(RdfRepository::getInstance).thenReturn(mockRdfRepository);
      }
    }
  }

  @Nested
  @DisplayName("Search-reindex admission tests")
  class AdmissionTests {

    private TestableRdfIndexApp appWithContendedGuard(boolean awaitAdmits) {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
      testApp.admissionGuard =
          new RdfReindexAdmissionGuard(
              collectionDAO, Optional::empty, () -> 0L, waitMs -> {}, 1, 1) {
            @Override
            public Optional<String> currentContention() {
              return Optional.of("search reindex lock held by job test-job");
            }

            @Override
            public AdmissionResult awaitAdmission() {
              return new AdmissionResult(
                  awaitAdmits, awaitAdmits ? null : "search reindex lock held by job test-job", 0);
            }
          };
      return testApp;
    }

    private void seedJobData(TestableRdfIndexApp testApp) throws Exception {
      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of("table"));
      jobConfig.setStatus(EventPublisherJob.Status.STARTED);
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);
    }

    private JobExecutionContext contextWithTrigger(String triggerType) {
      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      JobDataMap jobDataMap = new JobDataMap();
      if (triggerType != null) {
        jobDataMap.put(TRIGGER_TYPE_KEY, triggerType);
      }
      when(context.getJobDetail()).thenReturn(jobDetail);
      lenient().when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
      lenient().when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));
      return context;
    }

    @Test
    @DisplayName("cron run that never gets admitted ends STOPPED without indexing")
    void cronRunDeferredPastWindowEndsStopped() throws Exception {
      TestableRdfIndexApp testApp = appWithContendedGuard(false);
      seedJobData(testApp);

      testApp.execute(contextWithTrigger("Weekly"));

      assertEquals(EventPublisherJob.Status.STOPPED, testApp.getJobData().getStatus());
      assertNotNull(testApp.getJobData().getFailure());
      assertTrue(testApp.getJobData().getFailure().getMessage().contains("deferred"));
      assertTrue(testApp.pushedUpdate, "deferred run must push a final status update");
      verify(mockRdfRepository, never()).ensureStorageReady();
      assertEquals(RdfProjectionState.READY, projectionStateAfter(testApp.pushedRecord));
    }

    @Test
    @DisplayName("cron run proceeds once the guard admits after deferral")
    void cronRunProceedsWhenGuardAdmits() throws Exception {
      TestableRdfIndexApp testApp = appWithContendedGuard(true);
      seedJobData(testApp);

      var method =
          RdfIndexApp.class.getDeclaredMethod(
              "admitAgainstSearchReindex", JobExecutionContext.class);
      method.setAccessible(true);

      assertTrue((boolean) method.invoke(testApp, contextWithTrigger(null)));
      assertEquals(EventPublisherJob.Status.STARTED, testApp.getJobData().getStatus());
    }

    @Test
    @DisplayName("on-demand run bypasses the guard despite contention")
    void onDemandRunBypassesGuard() throws Exception {
      TestableRdfIndexApp testApp = appWithContendedGuard(false);
      seedJobData(testApp);

      var method =
          RdfIndexApp.class.getDeclaredMethod(
              "admitAgainstSearchReindex", JobExecutionContext.class);
      method.setAccessible(true);

      assertTrue((boolean) method.invoke(testApp, contextWithTrigger("OnDemandJob")));
      assertEquals(EventPublisherJob.Status.STARTED, testApp.getJobData().getStatus());
    }
  }

  @Nested
  @DisplayName("Blue/green lifecycle tests")
  class BlueGreenLifecycleTests {

    private TestableRdfIndexApp appWith(boolean recreate, boolean blueGreen) throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      EventPublisherJob jobConfig =
          new EventPublisherJob()
              .withEntities(Set.of("table"))
              .withRecreateIndex(recreate)
              .withBlueGreenRebuild(blueGreen);
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);
      return testApp;
    }

    private Object invoke(TestableRdfIndexApp app, String method) throws Exception {
      var m = RdfIndexApp.class.getDeclaredMethod(method);
      m.setAccessible(true);
      return m.invoke(app);
    }

    @Test
    @DisplayName("blue/green is chosen only when recreate, the app flag, and support all agree")
    void buildDatasetRequiresRecreateFlagAndSupport() throws Exception {
      doReturn(true).when(mockRdfRepository).supportsBlueGreenRebuild();
      doReturn(new BuildTarget("run-1", "openmetadata_a"))
          .when(mockRdfRepository)
          .beginBlueGreenRebuild();

      assertEquals("openmetadata_a", invoke(appWith(true, true), "resolveBlueGreenBuildDataset"));
      assertNull(
          invoke(appWith(true, false), "resolveBlueGreenBuildDataset"),
          "the per-run app flag governs; a capable server alone must not opt a run in");
      assertNull(
          invoke(appWith(false, true), "resolveBlueGreenBuildDataset"),
          "an incremental run has no build dataset to promote");
    }

    @Test
    @DisplayName("an unsupported backend fails before clearing serving data")
    void unsupportedBackendFailsBeforeClearing() throws Exception {
      doReturn(false).when(mockRdfRepository).supportsBlueGreenRebuild();

      assertThrows(
          java.lang.reflect.InvocationTargetException.class,
          () -> invoke(appWith(true, true), "resolveBlueGreenBuildDataset"));
      verify(mockRdfRepository, never()).beginBlueGreenRebuild();
    }

    @Test
    @DisplayName("a target resolution failure aborts the requested rebuild")
    void resolutionFailureAbortsRebuild() throws Exception {
      doReturn(true).when(mockRdfRepository).supportsBlueGreenRebuild();
      doThrow(new IllegalStateException("pointer table unreadable"))
          .when(mockRdfRepository)
          .beginBlueGreenRebuild();

      assertThrows(
          java.lang.reflect.InvocationTargetException.class,
          () -> invoke(appWith(true, true), "resolveBlueGreenBuildDataset"));
    }

    @Test
    @DisplayName("preparing a build dataset empties and re-seeds it before any write")
    void prepareBuildDatasetEmptiesAndSeeds() throws Exception {
      TestableRdfIndexApp testApp = appWith(true, true);
      RdfRepository buildRepository = mock(RdfRepository.class);
      var method =
          RdfIndexApp.class.getDeclaredMethod(
              "prepareBuildDataset", RdfRepository.class, String.class);
      method.setAccessible(true);

      method.invoke(testApp, buildRepository, "openmetadata_a");

      // Order matters: an un-cleared reuse would merge the previous rebuild's triples.
      InOrder order = inOrder(mockRdfRepository, buildRepository);
      order.verify(buildRepository).clearAll();
      order.verify(buildRepository).compact(any());
      order.verify(buildRepository).reloadOntologies();
    }

    @Test
    @DisplayName("abandoning a build leaves the serving pointer untouched")
    void abandoningBuildLeavesServingAlone() throws Exception {
      TestableRdfIndexApp testApp = appWith(true, true);
      var buildField = RdfIndexApp.class.getDeclaredField("buildDataset");
      buildField.setAccessible(true);
      buildField.set(testApp, "openmetadata_a");

      invoke(testApp, "abandonBuildDataset");

      assertNull(buildField.get(testApp));
      verify(mockRdfRepository, never()).activateDataset(anyString(), anyString(), anyString());
      verify(mockRdfRepository, never()).clearRetiredDataset(anyString());
    }

    @Test
    @DisplayName(
        "the dataset a promotion retired is emptied; a failure there does not fail the run")
    void retiredDatasetIsEmptiedBestEffort() throws Exception {
      TestableRdfIndexApp testApp = appWith(true, true);
      var method = RdfIndexApp.class.getDeclaredMethod("clearRetiredDataset", String.class);
      method.setAccessible(true);
      doReturn(COMPACTED).when(mockRdfRepository).clearRetiredDataset("openmetadata");

      method.invoke(testApp, "openmetadata");
      verify(mockRdfRepository).clearRetiredDataset("openmetadata");

      doThrow(new IllegalStateException("Fuseki unavailable"))
          .when(mockRdfRepository)
          .clearRetiredDataset("openmetadata");
      assertDoesNotThrow(() -> method.invoke(testApp, "openmetadata"));
    }
  }

  @Nested
  @DisplayName("Promotion ratio gate tests")
  class PromotionRatioGateTests {

    private TestableRdfIndexApp appReadyToPromote(
        long totalRecords, long successRecords, Double minSuccessRatio) throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of("table"));
      jobConfig.setMinSuccessRatio(minSuccessRatio);
      jobConfig.setRdfRebuildId("run-1");
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      var buildDatasetField = RdfIndexApp.class.getDeclaredField("buildDataset");
      buildDatasetField.setAccessible(true);
      buildDatasetField.set(testApp, "openmetadata_a");

      if (totalRecords >= 0) {
        Stats stats =
            new Stats()
                .withJobStats(
                    new StepStats()
                        .withTotalRecords((int) totalRecords)
                        .withSuccessRecords((int) successRecords));
        var statsField = RdfIndexApp.class.getDeclaredField("rdfIndexStats");
        statsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.concurrent.atomic.AtomicReference<Stats> statsRef =
            (java.util.concurrent.atomic.AtomicReference<Stats>) statsField.get(testApp);
        statsRef.set(stats);
      }
      return testApp;
    }

    private void promote(TestableRdfIndexApp testApp) throws Exception {
      var method = RdfIndexApp.class.getDeclaredMethod("promoteBuildDataset", RdfRepository.class);
      method.setAccessible(true);
      try {
        method.invoke(testApp, mockRdfRepository);
      } catch (java.lang.reflect.InvocationTargetException e) {
        if (e.getCause() instanceof RuntimeException runtimeException) {
          throw runtimeException;
        }
        throw e;
      }
    }

    @Test
    @DisplayName("success ratio below threshold refuses promotion; old dataset keeps serving")
    void lowSuccessRatioRefusesPromotion() throws Exception {
      when(mockRdfRepository.getTripleCount()).thenReturn(1000L);
      TestableRdfIndexApp testApp = appReadyToPromote(100, 80, 0.95);

      IllegalStateException refusal =
          assertThrows(IllegalStateException.class, () -> promote(testApp));

      assertTrue(refusal.getMessage().contains("minSuccessRatio"));
      verify(mockRdfRepository, never()).activateDataset(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("success ratio at or above threshold activates the build dataset")
    void sufficientSuccessRatioPromotes() throws Exception {
      when(mockRdfRepository.getTripleCount()).thenReturn(1000L);
      TestableRdfIndexApp testApp = appReadyToPromote(100, 96, 0.95);

      promote(testApp);

      InOrder promotion = inOrder(mockRdfRepository);
      promotion.verify(mockRdfRepository).compact(any());
      promotion
          .verify(mockRdfRepository)
          .activateDataset(eq("openmetadata_a"), eq("run-1"), anyString());
    }

    @Test
    @DisplayName("cancellation during target compaction refuses promotion")
    void cancellationDuringCompactionRefusesPromotion() throws Exception {
      when(mockRdfRepository.getTripleCount()).thenReturn(1000L);
      TestableRdfIndexApp testApp = appReadyToPromote(100, 100, 0.95);
      doAnswer(
              invocation -> {
                testApp.stop();
                return null;
              })
          .when(mockRdfRepository)
          .compact(any());

      assertThrows(java.util.concurrent.CancellationException.class, () -> promote(testApp));

      verify(mockRdfRepository, never()).activateDataset(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("missing totals do not veto promotion")
    void missingTotalsDoNotVeto() throws Exception {
      when(mockRdfRepository.getTripleCount()).thenReturn(1000L);
      TestableRdfIndexApp testApp = appReadyToPromote(-1, 0, 0.95);

      promote(testApp);

      verify(mockRdfRepository).activateDataset(eq("openmetadata_a"), eq("run-1"), anyString());
    }
  }

  @Nested
  @DisplayName("Initialization Tests")
  class InitializationTests {

    @Test
    @DisplayName("Should initialize jobData from app configuration")
    void testInitWithAppConfig() throws Exception {
      // Directly set jobData to test parsing without full init
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of("table"));
      jobConfig.setBatchSize(50);
      jobDataField.set(rdfIndexApp, jobConfig);

      EventPublisherJob jobData = rdfIndexApp.getJobData();
      assertNotNull(jobData);
      assertEquals(50, jobData.getBatchSize());
      assertTrue(jobData.getEntities().contains("table"));
    }

    @Test
    @DisplayName("Should handle null jobData gracefully")
    void testInitWithNullConfig() throws Exception {
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);

      // jobData is null by default
      assertNull(rdfIndexApp.getJobData());
    }
  }

  @Nested
  @DisplayName("Entity Relationship Conversion Tests")
  class EntityRelationshipConversionTests {
    private RdfBatchProcessor batchProcessor() {
      return new RdfBatchProcessor(collectionDAO, mockRdfRepository);
    }

    @Test
    @DisplayName("Should convert EntityRelationshipObject to EntityRelationship")
    void testConvertToEntityRelationship() throws Exception {
      UUID fromId = UUID.randomUUID();
      UUID toId = UUID.randomUUID();

      EntityRelationshipObject relObj =
          EntityRelationshipObject.builder()
              .fromId(fromId.toString())
              .toId(toId.toString())
              .fromEntity("table")
              .toEntity("database")
              .relation(Relationship.CONTAINS.ordinal())
              .build();

      org.openmetadata.schema.type.EntityRelationship result =
          batchProcessor().convertToEntityRelationship(relObj);

      assertNotNull(result);
      assertEquals(fromId, result.getFromId());
      assertEquals(toId, result.getToId());
      assertEquals("table", result.getFromEntity());
      assertEquals("database", result.getToEntity());
      assertEquals(Relationship.CONTAINS.ordinal(), result.getRelation());
      assertEquals(Relationship.CONTAINS, result.getRelationshipType());
    }

    @Test
    @DisplayName("Should handle UUID conversion for relationship objects")
    void testUuidConversion() throws Exception {
      String fromIdStr = "123e4567-e89b-12d3-a456-426614174000";
      String toIdStr = "123e4567-e89b-12d3-a456-426614174001";

      EntityRelationshipObject relObj =
          EntityRelationshipObject.builder()
              .fromId(fromIdStr)
              .toId(toIdStr)
              .fromEntity("table")
              .toEntity("column")
              .relation(Relationship.HAS.ordinal())
              .build();

      org.openmetadata.schema.type.EntityRelationship result =
          batchProcessor().convertToEntityRelationship(relObj);

      assertEquals(UUID.fromString(fromIdStr), result.getFromId());
      assertEquals(UUID.fromString(toIdStr), result.getToId());
    }

    @Test
    @DisplayName("Should handle all relationship types correctly")
    void testAllRelationshipTypes() throws Exception {
      for (Relationship relationship : Relationship.values()) {
        UUID fromId = UUID.randomUUID();
        UUID toId = UUID.randomUUID();

        EntityRelationshipObject relObj =
            EntityRelationshipObject.builder()
                .fromId(fromId.toString())
                .toId(toId.toString())
                .fromEntity("entity1")
                .toEntity("entity2")
                .relation(relationship.ordinal())
                .build();

        org.openmetadata.schema.type.EntityRelationship result =
            batchProcessor().convertToEntityRelationship(relObj);

        assertEquals(relationship, result.getRelationshipType());
        assertEquals(relationship.ordinal(), result.getRelation());
      }
    }
  }

  @Nested
  @DisplayName("Run lock tests")
  class RunLockTests {
    @Test
    @DisplayName("A lock another run took over stops indexing and fails the run")
    void lockTakenOverStopsIndexingAndFailsTheRun() throws Exception {
      when(reindexLockDAO.updateHeartbeat(anyString(), anyString(), anyLong(), anyLong()))
          .thenReturn(0);
      final RdfReindexRunLock lock = lock();
      setField("runLock", lock);

      renewLeases(lock);

      assertTrue((boolean) invoke("isStopRequestedOrLockLost"));
      var failure =
          assertThrows(
              java.lang.reflect.InvocationTargetException.class, () -> invoke("requireRunLock"));
      assertTrue(
          failure.getCause().getMessage().contains("another run took it over"),
          failure.getCause().getMessage());
    }

    @Test
    @DisplayName("A renewal landing after the run released its lock is not a loss")
    void renewalAfterReleaseIsNotALoss() throws Exception {
      when(reindexLockDAO.updateHeartbeat(anyString(), anyString(), anyLong(), anyLong()))
          .thenReturn(0);

      renewLeases(lock());

      assertFalse((boolean) invoke("isStopRequestedOrLockLost"));
    }

    @Test
    @DisplayName("Renewals pick up the build dataset a run chose after its heartbeat started")
    void renewalsPickUpTheBuildDatasetChosenAfterTheHeartbeatStarted() throws Exception {
      when(reindexLockDAO.updateHeartbeat(anyString(), anyString(), anyLong(), anyLong()))
          .thenReturn(1);
      final RdfReindexRunLock lock = lock();
      setField("runLock", lock);

      renewLeases(lock);
      verify(mockRdfRepository, never()).renewBuild(any());

      setField("jobData", new EventPublisherJob().withRdfRebuildId("rebuild-1"));
      setField("buildDataset", "openmetadata_b");
      renewLeases(lock);

      verify(mockRdfRepository).renewBuild(new BuildTarget("rebuild-1", "openmetadata_b"));
    }

    @Test
    @DisplayName("A run that finds another run holding the lock is skipped, not failed")
    void runFindingTheLockHeldEndsStoppedNamingTheHolder() throws Exception {
      givenLockHeldByAnotherRun();
      final TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
      final EventPublisherJob jobConfig = startedJob(testApp);

      testApp.execute(jobContext());

      assertEquals(EventPublisherJob.Status.STOPPED, jobConfig.getStatus());
      assertEquals(AppRunRecord.Status.STOPPED, testApp.pushedRecord.getStatus());
      final String reason = jobConfig.getFailure().getMessage();
      assertTrue(reason.contains("server 'server-b' (run run-9)"), reason);
      verify(mockRdfRepository, never()).ensureStorageReady();
      verify(reindexLockDAO, never()).releaseLock(anyString(), anyString());
      assertEquals(RdfProjectionState.READY, projectionStateAfter(testApp.pushedRecord));
    }

    @Test
    @DisplayName("A run that cannot take the lock fails but leaves the projection state alone")
    void runThatCannotTakeTheLockLeavesTheProjectionStateAlone() throws Exception {
      when(reindexLockDAO.tryAcquireLock(
              anyString(), anyString(), anyString(), anyLong(), anyLong()))
          .thenThrow(new IllegalStateException("lock table unavailable"));
      final TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
      startedJob(testApp);

      testApp.execute(jobContext());

      assertEquals(AppRunRecord.Status.FAILED, testApp.pushedRecord.getStatus());
      assertEquals(RdfProjectionState.READY, projectionStateAfter(testApp.pushedRecord));
    }

    @Test
    @DisplayName("A real failure after a skipped run still marks the projection degraded")
    void realFailureAfterASkippedRunStillMarksTheProjectionDegraded() throws Exception {
      givenLockHeldByAnotherRun();
      final TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
      startedJob(testApp);
      testApp.execute(jobContext());
      assertEquals(AppRunRecord.Status.STOPPED, testApp.pushedRecord.getStatus());
      assertEquals(RdfProjectionState.READY, projectionStateAfter(testApp.pushedRecord));

      when(reindexLockDAO.tryAcquireLock(
              anyString(), anyString(), anyString(), anyLong(), anyLong()))
          .thenReturn(true);
      final String failure = "Fuseki unreachable";
      doThrow(new IllegalStateException(failure)).when(mockRdfRepository).ensureStorageReady();
      try {
        testApp.execute(jobContext());
      } finally {
        doNothing().when(mockRdfRepository).ensureStorageReady();
      }

      assertEquals(AppRunRecord.Status.FAILED, testApp.pushedRecord.getStatus());
      assertTrue(testApp.getJobData().getFailure().getMessage().contains(failure));
      assertEquals(RdfProjectionState.DEGRADED, projectionStateAfter(testApp.pushedRecord));
    }

    private void givenLockHeldByAnotherRun() {
      when(reindexLockDAO.tryAcquireLock(
              anyString(), anyString(), anyString(), anyLong(), anyLong()))
          .thenReturn(false);
      when(reindexLockDAO.findByKey("RDF_REINDEX_LOCK"))
          .thenReturn(
              new RdfReindexLockRecord(
                  "RDF_REINDEX_LOCK", "run-9", "server-b", 1L, 1L, Long.MAX_VALUE));
    }

    private EventPublisherJob startedJob(final TestableRdfIndexApp testApp) throws Exception {
      final EventPublisherJob jobConfig =
          new EventPublisherJob()
              .withEntities(Set.of("table"))
              .withStatus(EventPublisherJob.Status.STARTED);
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);
      return jobConfig;
    }

    private JobExecutionContext jobContext() {
      final JobExecutionContext context = mock(JobExecutionContext.class);
      final JobDetail jobDetail = mock(JobDetail.class);
      lenient().when(context.getJobDetail()).thenReturn(jobDetail);
      lenient().when(jobDetail.getJobDataMap()).thenReturn(new JobDataMap());
      lenient().when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));
      return context;
    }

    private RdfReindexRunLock lock() {
      return new RdfReindexRunLock(reindexLockDAO, "RDF_REINDEX_LOCK", "run-1", "server-a");
    }

    private void renewLeases(RdfReindexRunLock lock) throws Exception {
      var method = RdfIndexApp.class.getDeclaredMethod("renewLeases", RdfReindexRunLock.class);
      method.setAccessible(true);
      method.invoke(rdfIndexApp, lock);
    }

    private Object invoke(String name) throws Exception {
      var method = RdfIndexApp.class.getDeclaredMethod(name);
      method.setAccessible(true);
      return method.invoke(rdfIndexApp);
    }

    private void setField(String name, Object value) throws Exception {
      var field = RdfIndexApp.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(rdfIndexApp, value);
    }
  }

  @Nested
  @DisplayName("Stop Functionality Tests")
  class StopFunctionalityTests {

    @Test
    @DisplayName("Should set stopped flag when stop is called")
    void testStopSetsStopped() throws Exception {
      // Initialize just the jobData without calling init() to avoid Entity repository lookup
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setStatus(EventPublisherJob.Status.RUNNING);
      jobDataField.set(rdfIndexApp, jobConfig);

      rdfIndexApp.stop();

      var stoppedField = RdfIndexApp.class.getDeclaredField("stopped");
      stoppedField.setAccessible(true);
      assertTrue((boolean) stoppedField.get(rdfIndexApp));
    }

    @Test
    @DisplayName("Should update job status to STOP_IN_PROGRESS")
    void testStopUpdatesJobStatus() throws Exception {
      // Initialize just the jobData without calling init() to avoid Entity repository lookup
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setStatus(EventPublisherJob.Status.RUNNING);
      jobDataField.set(rdfIndexApp, jobConfig);

      rdfIndexApp.stop();

      assertEquals(EventPublisherJob.Status.STOP_IN_PROGRESS, rdfIndexApp.getJobData().getStatus());
    }
  }

  @Nested
  @DisplayName("Validation Tests")
  class ValidationTests {

    @Test
    @DisplayName("Should validate valid configuration")
    void testValidateValidConfig() {
      EventPublisherJob validConfig = new EventPublisherJob();
      validConfig.setEntities(Set.of("table"));
      validConfig.setBatchSize(100);

      assertDoesNotThrow(
          () ->
              rdfIndexApp.validateConfig(
                  org.openmetadata.schema.utils.JsonUtils.convertValue(
                      validConfig, java.util.Map.class)));
    }
  }

  @Nested
  @DisplayName("Entity Selection Tests")
  class EntitySelectionTests {

    @Test
    @DisplayName("Should skip entity types without repositories")
    void testResolveEntityTypesSkipsUnsupportedEntities() throws Exception {
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        EntityRepository<?> mockRepository = mock(EntityRepository.class);
        entityMock.when(() -> Entity.getEntityRepository("table")).thenReturn(mockRepository);
        entityMock
            .when(() -> Entity.getEntityRepository("queryCostRecord"))
            .thenThrow(new IllegalStateException("Unsupported entity"));

        var method = RdfIndexApp.class.getDeclaredMethod("resolveEntityTypes", Set.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<String> result =
            (Set<String>) method.invoke(rdfIndexApp, Set.of("table", "queryCostRecord"));

        assertEquals(Set.of("table"), result);
      }
    }

    @Test
    @DisplayName(
        "Should treat null or empty entity selection as all supported repository-backed entities")
    void testResolveEntityTypesDefaultsEmptySelectionToAllSupportedEntities() throws Exception {
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        EntityRepository<?> mockRepository = mock(EntityRepository.class);
        entityMock.when(Entity::getEntityList).thenReturn(Set.of("table", "queryCostRecord"));
        entityMock.when(() -> Entity.getEntityRepository("table")).thenReturn(mockRepository);
        entityMock
            .when(() -> Entity.getEntityRepository("queryCostRecord"))
            .thenThrow(new IllegalStateException("Unsupported entity"));

        var method = RdfIndexApp.class.getDeclaredMethod("resolveEntityTypes", Set.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<String> nullSelection = (Set<String>) method.invoke(rdfIndexApp, new Object[] {null});
        @SuppressWarnings("unchecked")
        Set<String> emptySelection = (Set<String>) method.invoke(rdfIndexApp, Set.of());

        assertEquals(Set.of("table"), nullSelection);
        assertEquals(Set.of("table"), emptySelection);
      }
    }

    @Test
    @DisplayName("Should never index entity types excluded from RDF even when repository-backed")
    void testResolveEntityTypesSkipsExcludedEntities() throws Exception {
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        EntityRepository<?> mockRepository = mock(EntityRepository.class);
        entityMock.when(() -> Entity.getEntityRepository("table")).thenReturn(mockRepository);

        var method = RdfIndexApp.class.getDeclaredMethod("resolveEntityTypes", Set.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<String> result = (Set<String>) method.invoke(rdfIndexApp, Set.of("table", "aiChart"));

        assertEquals(Set.of("table"), result);
      }
    }

    @Test
    @DisplayName("Should exclude RDF-excluded entity types when expanding the full entity list")
    void testResolveEntityTypesExcludesExcludedEntitiesFromAll() throws Exception {
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        EntityRepository<?> mockRepository = mock(EntityRepository.class);
        entityMock.when(Entity::getEntityList).thenReturn(Set.of("table", "aiChart"));
        entityMock.when(() -> Entity.getEntityRepository("table")).thenReturn(mockRepository);

        var method = RdfIndexApp.class.getDeclaredMethod("resolveEntityTypes", Set.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<String> result = (Set<String>) method.invoke(rdfIndexApp, Set.of());

        assertEquals(Set.of("table"), result);
      }
    }

    @Test
    @DisplayName("Should exclude every time-series entity when expanding all entities")
    void testResolveEntityTypesExcludesTimeSeriesEntitiesFromAll() throws Exception {
      Set<String> timeSeriesEntities =
          Set.of(
              Entity.TEST_CASE_RESULT,
              Entity.TEST_CASE_RESOLUTION_STATUS,
              Entity.QUERY_COST_RECORD,
              Entity.ENTITY_REPORT_DATA,
              Entity.WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA,
              Entity.WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA,
              Entity.RAW_COST_ANALYSIS_REPORT_DATA,
              Entity.AGGREGATED_COST_ANALYSIS_REPORT_DATA);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        EntityRepository<?> mockRepository = mock(EntityRepository.class);
        Set<String> allEntities = new java.util.HashSet<>(timeSeriesEntities);
        allEntities.add("table");
        entityMock.when(Entity::getEntityList).thenReturn(allEntities);
        entityMock.when(() -> Entity.getEntityRepository("table")).thenReturn(mockRepository);
        for (String timeSeriesEntity : timeSeriesEntities) {
          entityMock
              .when(() -> Entity.getEntityRepository(timeSeriesEntity))
              .thenThrow(new IllegalStateException("Time-series entity"));
        }

        var method = RdfIndexApp.class.getDeclaredMethod("resolveEntityTypes", Set.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<String> result = (Set<String>) method.invoke(rdfIndexApp, Set.of("all"));

        assertEquals(Set.of("table"), result);
      }
    }
  }

  @Nested
  @DisplayName("Run Record Update Tests")
  class RunRecordUpdateTests {

    @Test
    @DisplayName("Should persist updated app run record state during execution")
    void testUpdateRecordToDbAndNotifyPersistsRunRecord() throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setStatus(EventPublisherJob.Status.FAILED);
      jobConfig.setFailure(new IndexingError().withMessage("rdf job initialization failed"));
      Stats stats = new Stats();
      stats.setJobStats(new StepStats().withTotalRecords(5).withFailedRecords(5));
      jobConfig.setStats(stats);

      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      JobExecutionContext context = mock(JobExecutionContext.class);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);

      testApp.updateRecordToDbAndNotify(context);

      assertEquals(AppRunRecord.Status.FAILED, testApp.appRunRecord.getStatus());
      assertNotNull(testApp.appRunRecord.getFailureContext());
      assertNotNull(testApp.appRunRecord.getSuccessContext());
      assertSame(context, testApp.pushedContext);
      assertSame(testApp.appRunRecord, testApp.pushedRecord);
      assertTrue(testApp.pushedUpdate);
    }

    @Test
    @DisplayName("Should clear RDF data when recreateIndex is enabled before indexing")
    void testExecuteClearsRdfDataWhenRecreateIndexEnabled() throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of("table"));
      jobConfig.setRecreateIndex(true);
      jobConfig.setStatus(EventPublisherJob.Status.STARTED);

      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      @SuppressWarnings("unchecked")
      EntityDAO<EntityInterface<?>> entityDAO = mock(EntityDAO.class);
      when(repository.getDao()).thenReturn(entityDAO);
      when(entityDAO.listTotalCount()).thenReturn(0);

      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      JobDataMap jobDataMap = new JobDataMap();
      when(context.getJobDetail()).thenReturn(jobDetail);
      when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
      when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

      RdfProjectionHealth.markDegraded();

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(() -> Entity.getEntityRepository("table")).thenReturn(repository);

        testApp.execute(context);
      }

      // TDB2 copies index pages even for append-only transactions. Reclaim both the old
      // generation before loading and the intermediate pages produced by the new load, each with
      // live writes paused, because Fuseki blocks writers for the whole operation.
      InOrder recreateFlow = inOrder(mockRdfRepository);
      recreateFlow.verify(mockRdfRepository).withServingWritesPaused(anyString(), any());
      recreateFlow.verify(mockRdfRepository).clearAllAsMaintenance(Duration.ofMinutes(5));
      recreateFlow.verify(mockRdfRepository).compact(Duration.ofMinutes(5));
      recreateFlow.verify(mockRdfRepository).reloadOntologies();
      recreateFlow.verify(mockRdfRepository).withServingWritesPaused(anyString(), any());
      recreateFlow.verify(mockRdfRepository).compact(Duration.ofMinutes(5));
      verify(mockRdfRepository, never()).clearAll();
      assertEquals(EventPublisherJob.Status.COMPLETED, jobConfig.getStatus());
      assertFalse(RdfProjectionHealth.isDegraded());
    }

    @Test
    @DisplayName("A clear that fails still compacts, then fails the run without reloading")
    void clearThatFailsStillCompactsAndFailsTheRun() throws Exception {
      doThrow(new IllegalStateException("Fuseki refused the update"))
          .when(mockRdfRepository)
          .clearAllAsMaintenance(any());
      try {
        final EventPublisherJob jobConfig = executeInPlaceRebuild();

        verify(mockRdfRepository).compact(any());
        verify(mockRdfRepository, never()).reloadOntologies();
        assertEquals(EventPublisherJob.Status.FAILED, jobConfig.getStatus());
        assertTrue(
            jobConfig.getFailure().getMessage().contains("Fuseki refused the update"),
            jobConfig.getFailure().getMessage());
      } finally {
        doNothing().when(mockRdfRepository).clearAllAsMaintenance(any());
      }
    }

    @Test
    @DisplayName("A clear the disk guard refuses compacts to make room, then clears and succeeds")
    void clearRefusedForLowDiskCompactsThenRetries() throws Exception {
      doThrow(new RdfStorageLowDiskException("maintenanceUpdate"))
          .doNothing()
          .when(mockRdfRepository)
          .clearAllAsMaintenance(any());
      try {
        final EventPublisherJob jobConfig = executeInPlaceRebuild();

        final InOrder reset = inOrder(mockRdfRepository);
        reset.verify(mockRdfRepository).clearAllAsMaintenance(any());
        reset.verify(mockRdfRepository).compact(any());
        reset.verify(mockRdfRepository).clearAllAsMaintenance(any());
        reset.verify(mockRdfRepository).compact(any());
        reset.verify(mockRdfRepository).reloadOntologies();
        assertEquals(EventPublisherJob.Status.COMPLETED, jobConfig.getStatus());
      } finally {
        doNothing().when(mockRdfRepository).clearAllAsMaintenance(any());
      }
    }

    @Test
    @DisplayName("A clear refused again after making room fails the run after a final compaction")
    void clearRefusedTwiceFailsTheRunAfterCompacting() throws Exception {
      doThrow(new RdfStorageLowDiskException("maintenanceUpdate"))
          .when(mockRdfRepository)
          .clearAllAsMaintenance(any());
      try {
        final EventPublisherJob jobConfig = executeInPlaceRebuild();

        verify(mockRdfRepository, times(2)).clearAllAsMaintenance(any());
        verify(mockRdfRepository, times(2)).compact(any());
        verify(mockRdfRepository, never()).reloadOntologies();
        assertEquals(EventPublisherJob.Status.FAILED, jobConfig.getStatus());
      } finally {
        doNothing().when(mockRdfRepository).clearAllAsMaintenance(any());
      }
    }

    @Test
    @DisplayName(
        "An in-place rebuild reports the graph incomplete from the clear until it completes")
    void inPlaceRebuildReportsTheGraphIncompleteUntilItCompletes() throws Exception {
      final AtomicBoolean degradedWhileClearing = new AtomicBoolean();
      doAnswer(
              invocation -> {
                degradedWhileClearing.set(RdfProjectionHealth.isDegraded());
                return null;
              })
          .when(mockRdfRepository)
          .clearAllAsMaintenance(any());
      try {
        final EventPublisherJob jobConfig = executeInPlaceRebuild();

        assertTrue(degradedWhileClearing.get(), "the cleared graph must be reported incomplete");
        assertEquals(EventPublisherJob.Status.COMPLETED, jobConfig.getStatus());
        assertFalse(RdfProjectionHealth.isDegraded());
      } finally {
        doNothing().when(mockRdfRepository).clearAllAsMaintenance(any());
      }
    }

    @Test
    @DisplayName(
        "An in-place rebuild that stops after the clear leaves the graph reported incomplete")
    void inPlaceRebuildThatFailsAfterTheClearLeavesTheGraphReportedIncomplete() throws Exception {
      doThrow(new IllegalStateException("Fuseki went away"))
          .when(mockRdfRepository)
          .reloadOntologies();
      try {
        final EventPublisherJob jobConfig = executeInPlaceRebuild();

        assertEquals(EventPublisherJob.Status.FAILED, jobConfig.getStatus());
        assertTrue(RdfProjectionHealth.isDegraded());
      } finally {
        doNothing().when(mockRdfRepository).reloadOntologies();
      }
    }

    private EventPublisherJob executeInPlaceRebuild() throws Exception {
      return executeTableRun(true, Set.of());
    }

    @Test
    @DisplayName("A completed recreate of some entity types leaves the projection degraded")
    void aRecreateOfSomeEntityTypesDoesNotRepairTheProjection() throws Exception {
      RdfProjectionHealth.markDegraded();

      final EventPublisherJob job = executeTableRun(true, Set.of("table", "dashboard"));

      assertEquals(EventPublisherJob.Status.COMPLETED, job.getStatus());
      assertTrue(RdfProjectionHealth.isDegraded());
    }

    @Test
    @DisplayName("A completed incremental run leaves the projection degraded")
    void anIncrementalRunDoesNotRepairTheProjection() throws Exception {
      RdfProjectionHealth.markDegraded();

      final EventPublisherJob job = executeTableRun(false, Set.of("table"));

      assertEquals(EventPublisherJob.Status.COMPLETED, job.getStatus());
      assertTrue(RdfProjectionHealth.isDegraded());
    }

    /** Runs the app over tables on an installation that has the given entity types. */
    private EventPublisherJob executeTableRun(
        final boolean recreateIndex, final Set<String> installedEntityTypes) throws Exception {
      return runEntities("table", recreateIndex, installedEntityTypes, (repository, dao) -> {})
          .getJobData();
    }

    /** Runs the app over one entity type whose repository {@code rows} sets up. */
    private TestableRdfIndexApp runEntities(
        final String entityType,
        final boolean recreateIndex,
        final Set<String> installedEntityTypes,
        final BiConsumer<EntityRepository<EntityInterface<?>>, EntityDAO<EntityInterface<?>>> rows)
        throws Exception {
      final TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
      final EventPublisherJob jobConfig =
          new EventPublisherJob()
              .withEntities(Set.of(entityType))
              .withRecreateIndex(recreateIndex)
              .withStatus(EventPublisherJob.Status.STARTED);
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      @SuppressWarnings("unchecked")
      EntityDAO<EntityInterface<?>> entityDAO = mock(EntityDAO.class);
      lenient().when(repository.getDao()).thenReturn(entityDAO);
      lenient().when(entityDAO.listTotalCount()).thenReturn(0);
      rows.accept(repository, entityDAO);

      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      lenient().when(context.getJobDetail()).thenReturn(jobDetail);
      lenient().when(jobDetail.getJobDataMap()).thenReturn(new JobDataMap());
      lenient().when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getEntityList).thenReturn(installedEntityTypes);
        entityMock.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);

        testApp.execute(context);
      }
      return testApp;
    }

    @Test
    @DisplayName("A full rebuild that loads every entity cleanly stamps the projection current")
    void aCleanFullRebuildStampsTheProjectionCurrent() throws Exception {
      final Dashboard dashboard = revenue();
      final TestableRdfIndexApp app =
          runEntities(
              "dashboard",
              true,
              Set.of("dashboard"),
              (repository, dao) ->
                  onePage(repository, dao, dashboard, new ResultList<>(List.of(dashboard))));

      assertEquals(AppRunRecord.Status.COMPLETED, app.pushedRecord.getStatus());
      assertEquals(RdfProjectionState.READY, resolverAfter(app.pushedRecord).resolve());
    }

    @Test
    @DisplayName(
        "A full rebuild that indexed an entity from stored data only leaves the projection"
            + " degraded")
    void aRebuildWithAStoredDataOnlyEntityIsNotStampedCurrent() throws Exception {
      final Dashboard dashboard = revenue();
      final EntityError storedOnly =
          new EntityError().withMessage("owners could not be loaded").withEntity(dashboard);
      final TestableRdfIndexApp app =
          runEntities(
              "dashboard",
              true,
              Set.of("dashboard"),
              (repository, dao) ->
                  onePage(
                      repository,
                      dao,
                      dashboard,
                      new ResultList<>(List.of(), List.of(storedOnly), null, null, 1)));

      assertEquals(AppRunRecord.Status.COMPLETED, app.pushedRecord.getStatus());
      assertEquals(RdfProjectionState.DEGRADED, resolverAfter(app.pushedRecord).resolve());
    }

    private static Dashboard revenue() {
      return new Dashboard()
          .withId(UUID.randomUUID())
          .withName("revenue")
          .withFullyQualifiedName("looker.revenue");
    }

    /** One page holding {@code dashboard}, which loads as {@code loaded} and translates. */
    private void onePage(
        final EntityRepository<EntityInterface<?>> repository,
        final EntityDAO<EntityInterface<?>> dao,
        final Dashboard dashboard,
        final ResultList<EntityInterface<?>> loaded) {
      final String row = JsonUtils.pojoToJson(dashboard);
      lenient().when(dao.listTotalCount()).thenReturn(1);
      lenient()
          .when(dao.listAfter(any(), anyInt(), anyString(), anyString()))
          .thenReturn(List.of(row), List.of());
      lenient().when(repository.hydrate(eq(List.of(row)), any(), any())).thenReturn(loaded);
      lenient()
          .when(mockRdfRepository.translateEntities(any()))
          .thenReturn(
              List.of(
                  new RdfStorageInterface.EntityWriteRequest(
                      "dashboard", dashboard.getId(), ModelFactory.createDefaultModel())));
      lenient().when(repository.getEntityType()).thenReturn("dashboard");
      lenient().doReturn(Dashboard.class).when(repository).getEntityClass();
      lenient()
          .when(repository.getCursorValue(any(), any()))
          .thenReturn(
              JsonUtils.pojoToJson(
                  Map.of("name", dashboard.getName(), "id", dashboard.getId().toString())));
    }

    @Test
    @DisplayName("Should still compact at the end of an incremental run (free-space hygiene)")
    void testCompactStorageStillFiresOnIncrementalIndex() throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of("table"));
      jobConfig.setRecreateIndex(false);
      jobConfig.setStatus(EventPublisherJob.Status.STARTED);

      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      @SuppressWarnings("unchecked")
      EntityDAO<EntityInterface<?>> entityDAO = mock(EntityDAO.class);
      lenient().when(repository.getDao()).thenReturn(entityDAO);
      lenient().when(entityDAO.listTotalCount()).thenReturn(0);

      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      JobDataMap jobDataMap = new JobDataMap();
      when(context.getJobDetail()).thenReturn(jobDetail);
      when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
      when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);

        testApp.execute(context);
      }

      verify(mockRdfRepository, never()).clearAllAsMaintenance(any());
      verify(mockRdfRepository, never()).reloadOntologies();
      verify(mockRdfRepository).withServingWritesPaused(anyString(), any());
      verify(mockRdfRepository).compact(Duration.ofMinutes(5));
    }

    @Test
    @DisplayName(
        "Should call clearAllGlossaryTermRelations when glossaryTerm in entities and recreateIndex=false")
    void testInitializeJobClearsGlossaryRelationsWhenIncremental() throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of(Entity.GLOSSARY_TERM, "table"));
      jobConfig.setRecreateIndex(false);
      jobConfig.setStatus(EventPublisherJob.Status.STARTED);

      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      @SuppressWarnings("unchecked")
      EntityDAO<EntityInterface<?>> entityDAO = mock(EntityDAO.class);
      lenient().when(repository.getDao()).thenReturn(entityDAO);
      lenient().when(entityDAO.listTotalCount()).thenReturn(0);

      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      JobDataMap jobDataMap = new JobDataMap();
      when(context.getJobDetail()).thenReturn(jobDetail);
      when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
      when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);

        testApp.execute(context);
      }

      // bulkAddGlossaryTermRelations has no per-batch DELETE side, so stale
      // glossary-term relations would accumulate forever across reindex runs
      // unless we explicitly clear them first. Verify the indexer wires that
      // cleanup when recreateIndex=false (the case where clearAll wouldn't run).
      verify(mockRdfRepository).clearAllGlossaryTermRelations();
      // clearAll path should NOT run when recreateIndex=false
      verify(mockRdfRepository, never()).clearAll();
    }

    @Test
    @DisplayName("Should not call clearAllGlossaryTermRelations when glossaryTerm not in entities")
    void testInitializeJobSkipsGlossaryClearWhenNoGlossaryEntity() throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);

      EventPublisherJob jobConfig = new EventPublisherJob();
      jobConfig.setEntities(Set.of("table", "dashboard"));
      jobConfig.setRecreateIndex(false);
      jobConfig.setStatus(EventPublisherJob.Status.STARTED);

      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      @SuppressWarnings("unchecked")
      EntityDAO<EntityInterface<?>> entityDAO = mock(EntityDAO.class);
      lenient().when(repository.getDao()).thenReturn(entityDAO);
      lenient().when(entityDAO.listTotalCount()).thenReturn(0);

      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      JobDataMap jobDataMap = new JobDataMap();
      when(context.getJobDetail()).thenReturn(jobDetail);
      when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
      when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);

        testApp.execute(context);
      }

      verify(mockRdfRepository, never()).clearAllGlossaryTermRelations();
    }

    @Test
    @DisplayName(
        "Non-destructive partial reindex after versioned full rebuild preserves READY;"
            + " destructive or pre-upgrade partial runs stay DEGRADED")
    void testPartialReindexAuthProjectionVersionPreservation() throws Exception {
      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      @SuppressWarnings("unchecked")
      EntityDAO<EntityInterface<?>> entityDAO = mock(EntityDAO.class);
      lenient().when(repository.getDao()).thenReturn(entityDAO);
      lenient().when(entityDAO.listTotalCount()).thenReturn(0);

      AppExtensionTimeSeries runStore = mock(AppExtensionTimeSeries.class);
      when(collectionDAO.appExtensionTimeSeriesDao()).thenReturn(runStore);

      String currentRunning =
          JsonUtils.pojoToJson(
              new AppRunRecord().withStartTime(200L).withStatus(AppRunRecord.Status.RUNNING));
      String fullVersionedPrior =
          JsonUtils.pojoToJson(
              new AppRunRecord()
                  .withStartTime(100L)
                  .withStatus(AppRunRecord.Status.COMPLETED)
                  .withSuccessContext(
                      RdfProjectionStateResolver.successContextForProjection(null, true)));
      String preUpgradePrior =
          JsonUtils.pojoToJson(
              new AppRunRecord().withStartTime(100L).withStatus(AppRunRecord.Status.COMPLETED));

      // 1. Full versioned rebuild -> non-destructive partial reindex (recreateIndex=false): READY
      when(runStore.listAppExtensionByName(eq("RdfIndexApp"), anyInt(), eq(0), eq("status")))
          .thenReturn(List.of(currentRunning, fullVersionedPrior));
      AppRunRecord incrementalAfterFull = runPartialReindex(repository, false, 200L);
      assertEquals(RdfProjectionState.READY, resolverAfter(incrementalAfterFull).resolve());

      // 2. Full versioned rebuild -> destructive partial rebuild (recreateIndex=true): DEGRADED
      AppRunRecord destructivePartial = runPartialReindex(repository, true, 200L);
      assertEquals(RdfProjectionState.DEGRADED, resolverAfter(destructivePartial).resolve());

      // 3. Pre-upgrade graph -> non-destructive partial reindex (recreateIndex=false): DEGRADED
      when(runStore.listAppExtensionByName(eq("RdfIndexApp"), anyInt(), eq(0), eq("status")))
          .thenReturn(List.of(currentRunning, preUpgradePrior));
      AppRunRecord partialOnPreUpgrade = runPartialReindex(repository, false, 200L);
      assertEquals(RdfProjectionState.DEGRADED, resolverAfter(partialOnPreUpgrade).resolve());
    }

    @Test
    @DisplayName(
        "Only a full rebuild, or a non-destructive partial run over a current graph, keeps the"
            + " authorization projection version")
    void theAuthProjectionVersionFollowsTheRunsScope() throws Exception {
      @SuppressWarnings("unchecked")
      EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getEntityList).thenReturn(Set.of("table", "dashboard"));
        entityMock.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);
        Set<String> all = Set.of("table", "dashboard");
        Set<String> partial = Set.of("table");

        // A full rebuild stamps the version; a non-destructive partial run over a current graph
        // keeps it.
        assertTrue(appAfterRun(all, true, false).authProjectionCurrentAfterRun());
        assertTrue(appAfterRun(partial, false, true).authProjectionCurrentAfterRun());
        // A destructive partial run, or one over a pre-upgrade graph, never does.
        assertFalse(appAfterRun(partial, true, true).authProjectionCurrentAfterRun());
        assertFalse(appAfterRun(partial, false, false).authProjectionCurrentAfterRun());
      }
    }

    private RdfIndexApp appAfterRun(
        Set<String> entities, boolean recreateIndex, boolean priorProjectionCurrent)
        throws Exception {
      RdfIndexApp app = new TestableRdfIndexApp(collectionDAO, searchRepository);
      setField(
          app,
          "jobData",
          new EventPublisherJob()
              .withEntities(entities)
              .withRecreateIndex(recreateIndex)
              .withStatus(EventPublisherJob.Status.COMPLETED));
      setField(app, "priorAuthProjectionCurrent", priorProjectionCurrent);
      return app;
    }

    private static void setField(RdfIndexApp app, String name, Object value) throws Exception {
      var field = RdfIndexApp.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(app, value);
    }

    private AppRunRecord runPartialReindex(
        EntityRepository<EntityInterface<?>> repository, boolean recreateIndex, long startTime)
        throws Exception {
      TestableRdfIndexApp testApp = new TestableRdfIndexApp(collectionDAO, searchRepository);
      testApp.appRunRecord =
          new AppRunRecord().withStartTime(startTime).withStatus(AppRunRecord.Status.RUNNING);

      EventPublisherJob jobConfig =
          new EventPublisherJob()
              .withEntities(Set.of("table"))
              .withRecreateIndex(recreateIndex)
              .withStatus(EventPublisherJob.Status.STARTED);
      var jobDataField = RdfIndexApp.class.getDeclaredField("jobData");
      jobDataField.setAccessible(true);
      jobDataField.set(testApp, jobConfig);

      JobExecutionContext context = mock(JobExecutionContext.class);
      JobDetail jobDetail = mock(JobDetail.class);
      when(context.getJobDetail()).thenReturn(jobDetail);
      when(jobDetail.getJobDataMap()).thenReturn(new JobDataMap());
      when(jobDetail.getKey()).thenReturn(JobKey.jobKey("rdf-index-test"));

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getEntityList).thenReturn(Set.of("table", "dashboard"));
        entityMock.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);
        testApp.execute(context);
      }
      return testApp.pushedRecord;
    }
  }
}
