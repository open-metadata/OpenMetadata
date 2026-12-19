package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Timer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jdbi.v3.core.ConnectionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedConstruction.Context;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.ElasticSearchBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.IndexingFailureRecorder;
import org.openmetadata.service.apps.bundles.searchIndex.OpenSearchBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexStopSignal;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingConfiguration;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingMetrics;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingProgressListener;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.SearchIndexJobRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO.SearchIndexPartitionRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchReindexLockDAO;
import org.openmetadata.service.search.DefaultRecreateHandler;
import org.openmetadata.service.search.EntityReindexContext;
import org.openmetadata.service.search.RecreateIndexHandler;
import org.openmetadata.service.search.ReindexContext;
import org.openmetadata.service.search.SearchRepository;

class DistributedSearchIndexExecutorTest {

  private static final String SERVER_ID = "server-a";

  private CollectionDAO collectionDAO;
  private SearchIndexJobDAO jobDAO;
  private SearchIndexPartitionDAO partitionDAO;
  private DistributedSearchIndexCoordinator coordinator;
  private JobRecoveryManager recoveryManager;
  private DistributedSearchIndexExecutor executor;
  private MockedStatic<ServerIdentityResolver> serverIdentityMock;

  private static void prepare(IndexingFailureRecorder mock, Context context) {
    when(mock.toString()).thenReturn("failure-recorder");
  }

  @BeforeEach
  void setUp() throws Exception {
    collectionDAO = mock(CollectionDAO.class);
    jobDAO = mock(SearchIndexJobDAO.class);
    partitionDAO = mock(SearchIndexPartitionDAO.class);
    coordinator = mock(DistributedSearchIndexCoordinator.class);
    recoveryManager = mock(JobRecoveryManager.class);

    ServerIdentityResolver resolver = mock(ServerIdentityResolver.class);
    when(resolver.getServerId()).thenReturn(SERVER_ID);
    serverIdentityMock = mockStatic(ServerIdentityResolver.class);
    serverIdentityMock.when(ServerIdentityResolver::getInstance).thenReturn(resolver);

    when(collectionDAO.searchIndexJobDAO()).thenReturn(jobDAO);
    when(collectionDAO.searchIndexPartitionDAO()).thenReturn(partitionDAO);

    executor = new DistributedSearchIndexExecutor(collectionDAO);
    setField("coordinator", coordinator);
    setField("recoveryManager", recoveryManager);
    // Unit tests exercise the force-cancel logic, not the participant-drain grace timing.
    setField("participantDrainTimeoutMs", 0L);
    // The run holds its lock unless a test says otherwise; promotion checks it.
    lenient().when(coordinator.refreshReindexLock(any())).thenReturn(true);
  }

  @AfterEach
  void tearDown() throws Exception {
    clearCoordinatedJobs();
    if (serverIdentityMock != null) {
      serverIdentityMock.close();
    }
  }

  @Test
  void listenerAndStateHelpersExposeConfiguredValues() throws Exception {
    ReindexingProgressListener listener = mock(ReindexingProgressListener.class);
    UUID appId = UUID.randomUUID();
    DistributedJobNotifier notifier = mock(DistributedJobNotifier.class);

    assertEquals(0, executor.getListenerCount());
    assertSame(executor, executor.addListener(listener));
    assertEquals(1, executor.getListenerCount());
    assertSame(executor, executor.removeListener(listener));
    assertEquals(0, executor.getListenerCount());

    executor.setAppContext(appId, 55L);
    executor.setJobNotifier(notifier);
    executor.updateStagedIndexMapping(Map.of("table", "staged-table"));

    assertFalse(executor.isStopped());
    assertNull(executor.getFailureRecorder());
    assertNull(executor.getEntityTracker());
    assertNull(executor.getJobWithFreshStats());
    assertEquals(appId, getField("appId"));
    assertEquals(55L, getField("appStartTime"));
    assertSame(notifier, getField("jobNotifier"));
    verify(coordinator, never()).updateStagedIndexMapping(any(), any());
  }

  @Test
  void createJobReturnsInitializedJobWhenLockTransferSucceeds() {
    SearchIndexJob created =
        SearchIndexJob.builder()
            .id(UUID.randomUUID())
            .status(IndexJobStatus.INITIALIZING)
            .totalRecords(40)
            .build();
    SearchIndexJob initialized = created.withStatus(IndexJobStatus.READY);

    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.tryAcquireReindexLock(any())).thenReturn(true);
    when(coordinator.createJob(any(), any(), eq("admin"), any())).thenReturn(created);
    when(coordinator.initializePartitions(
            created.getId(), ReindexingConfiguration.builder().build()))
        .thenReturn(initialized);
    when(coordinator.transferReindexLock(any(), eq(created.getId()))).thenReturn(true);

    SearchIndexJob result =
        executor.createJob(
            Set.of("table"),
            new EventPublisherJob().withEntities(Set.of("table")),
            "admin",
            ReindexingConfiguration.builder().build());

    assertSame(initialized, result);
    assertSame(initialized, executor.getCurrentJob());
  }

  @Test
  void createJobRejectsBlockingJobBeforeLockAcquisition() {
    SearchIndexJob blocker =
        SearchIndexJob.builder()
            .id(UUID.randomUUID())
            .status(IndexJobStatus.RUNNING)
            .startedAt(123L)
            .build();
    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.of(blocker));

    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.createJob(
                    Set.of("table"),
                    new EventPublisherJob().withEntities(Set.of("table")),
                    "admin",
                    ReindexingConfiguration.builder().build()));

    assertTrue(exception.getMessage().contains(blocker.getId().toString()));
    verifyNoInteractions(coordinator);
  }

  @Test
  void createJobReportsRunningJobWhenLockCannotBeAcquired() {
    SearchIndexJob running =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();

    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.tryAcquireReindexLock(any())).thenReturn(false);
    when(coordinator.getRecentJobs(List.of(IndexJobStatus.RUNNING, IndexJobStatus.READY), 1))
        .thenReturn(List.of(running));

    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.createJob(
                    Set.of("table"),
                    new EventPublisherJob().withEntities(Set.of("table")),
                    "admin",
                    ReindexingConfiguration.builder().build()));

    assertTrue(exception.getMessage().contains(running.getId().toString()));
  }

  @Test
  void createJobReportsGenericLockContentionWhenNoRunningJobIsVisible() {
    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.tryAcquireReindexLock(any())).thenReturn(false);
    when(coordinator.getRecentJobs(List.of(IndexJobStatus.RUNNING, IndexJobStatus.READY), 1))
        .thenReturn(List.of());

    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.createJob(
                    Set.of("table"),
                    new EventPublisherJob().withEntities(Set.of("table")),
                    "admin",
                    ReindexingConfiguration.builder().build()));

    assertTrue(exception.getMessage().contains("another operation may be in progress"));
  }

  /**
   * The orchestrator takes the reindex lock before its preflight, so a second trigger cannot run
   * its preflight against a starting run. The job is created under that lock, not a new one.
   */
  @Test
  void aJobIsCreatedUnderTheLockTakenBeforeThePreflight() {
    UUID startLock = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    SearchIndexJob created =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.INITIALIZING).build();
    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.refreshReindexLock(startLock)).thenReturn(true);
    when(coordinator.createJob(any(), any(), anyString(), any())).thenReturn(created);
    when(coordinator.transferReindexLock(startLock, jobId)).thenReturn(false);
    when(partitionDAO.getAggregatedStats(jobId.toString())).thenReturn(null);
    executor.useStartLock(startLock);

    assertThrows(
        IllegalStateException.class,
        () ->
            executor.createJob(
                Set.of("table"),
                new EventPublisherJob().withEntities(Set.of("table")),
                "admin",
                ReindexingConfiguration.builder().build()));

    verify(coordinator, never()).tryAcquireReindexLock(any());
    verify(coordinator).transferReindexLock(startLock, jobId);
  }

  /**
   * A run stopped before it started released its lock without taking it over. Checking ownership
   * before promotion must not take that free lock back: finishRun would never release it, and new
   * runs would wait for it to expire.
   */
  @Test
  void aRunThatNeverTookTheLockOverLeavesTheFreeLockAlone() throws Exception {
    UUID jobId = UUID.randomUUID();
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.STOPPED).build());

    assertFalse(executor.lostReindexLock());

    verify(coordinator, never()).refreshReindexLock(any());
    verify(coordinator, never()).tryAcquireReindexLock(any());
  }

  @Test
  void createJobMarksJobFailedWhenLockTransferIsLost() {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob created =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.INITIALIZING).build();
    SearchIndexJob initialized =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).totalRecords(20).build();

    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.tryAcquireReindexLock(any())).thenReturn(true);
    when(coordinator.createJob(any(), any(), anyString(), any())).thenReturn(created);
    when(coordinator.initializePartitions(eq(jobId), any())).thenReturn(initialized);
    when(coordinator.transferReindexLock(any(), eq(jobId))).thenReturn(false);
    when(partitionDAO.getAggregatedStats(jobId.toString()))
        .thenReturn(new SearchIndexPartitionDAO.AggregatedStatsRecord(20, 10, 8, 2, 3, 1, 1, 1, 0));

    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.createJob(
                    Set.of("table"),
                    new EventPublisherJob().withEntities(Set.of("table")),
                    "admin",
                    ReindexingConfiguration.builder().build()));

    assertTrue(exception.getMessage().contains("Failed to transfer reindex lock"));

    ArgumentCaptor<UUID> tempJobCaptor = ArgumentCaptor.forClass(UUID.class);
    verify(coordinator).tryAcquireReindexLock(tempJobCaptor.capture());
    verify(coordinator).releaseReindexLock(tempJobCaptor.getValue());
    verify(jobDAO)
        .update(
            eq(jobId.toString()),
            eq(IndexJobStatus.FAILED.name()),
            eq(10L),
            eq(8L),
            eq(2L),
            isNull(),
            isNull(),
            anyLong(),
            anyLong(),
            eq("Failed to acquire lock - another job may be running"));
    verify(partitionDAO).cancelPendingPartitions(jobId.toString());
  }

  /**
   * Regression for #38016: building partitions walks every entity table and can outlast both the
   * lock TTL and the orphan sweep's staleness threshold. The lock used to stay under a placeholder
   * id until it finished, with nothing renewing it, so the sweep failed the live job as "abandoned
   * due to server crash or shutdown". The job's own lock, and its updatedAt, must be renewed the
   * whole time.
   */
  @Test
  void createJobRenewsTheJobsOwnLockWhileItsPartitionsAreBuilt() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob created =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.INITIALIZING).build();
    ReindexLockRow lock = emulateReindexLock();
    CountDownLatch renewals = new CountDownLatch(2);
    AtomicBoolean renewedWhileBuilding = new AtomicBoolean();
    AtomicBoolean registeredWhileBuilding = new AtomicBoolean();
    setField("lockRefreshIntervalMs", 10L);

    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.createJob(any(), any(), eq("admin"), any())).thenReturn(created);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(created));
    when(jobDAO.findById(jobId.toString())).thenReturn(jobRecord(jobId, "INITIALIZING"));
    when(coordinator.refreshReindexLock(jobId))
        .thenAnswer(
            invocation -> {
              boolean renewed = lock.renew(jobId);
              if (renewed) {
                renewals.countDown();
              }
              return renewed;
            });
    when(coordinator.initializePartitions(eq(jobId), any()))
        .thenAnswer(
            invocation -> {
              renewedWhileBuilding.set(renewals.await(5, TimeUnit.SECONDS));
              registeredWhileBuilding.set(LocalReindexRegistry.activity(jobId).isPresent());
              return created.withStatus(IndexJobStatus.READY);
            });

    SearchIndexJob result =
        executor.createJob(
            Set.of("table"),
            new EventPublisherJob().withEntities(Set.of("table")),
            "admin",
            ReindexingConfiguration.builder().build());

    assertEquals(IndexJobStatus.READY, result.getStatus());
    assertTrue(
        renewedWhileBuilding.get(),
        "the job's own lock was not renewed while its partitions were being built");
    verify(jobDAO, atLeastOnce()).touchJob(eq(jobId.toString()), anyLong());
    assertEquals(jobId, lock.holder(), "execute() takes over the lock the job already holds");
    assertTrue(
        registeredWhileBuilding.get(),
        "this server's sweep spares the job while it is still building its partitions");
    executor.finishRun();
    assertTrue(LocalReindexRegistry.activity(jobId).isEmpty(), "finishRun() ends the registration");
  }

  /**
   * The lock renewal kept the job's updatedAt fresh, so a job left INITIALIZING would look alive and
   * block every new run for ten minutes before the orphan sweep failed it as "abandoned".
   */
  @Test
  void createJobFailsTheJobAndFreesItsLockWhenBuildingPartitionsFails() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob created =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.INITIALIZING).build();
    ReindexLockRow lock = emulateReindexLock();

    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.createJob(any(), any(), eq("admin"), any())).thenReturn(created);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(created));
    when(coordinator.initializePartitions(eq(jobId), any()))
        .thenThrow(new IllegalStateException("partition calculation failed"));

    assertThrows(
        IllegalStateException.class,
        () ->
            executor.createJob(
                Set.of("table"),
                new EventPublisherJob().withEntities(Set.of("table")),
                "admin",
                ReindexingConfiguration.builder().build()));

    assertNull(lock.holder(), "a run whose partitions could not be built must free the lock");
    verify(jobDAO)
        .update(
            eq(jobId.toString()),
            eq(IndexJobStatus.FAILED.name()),
            anyLong(),
            anyLong(),
            anyLong(),
            isNull(),
            isNull(),
            anyLong(),
            anyLong(),
            eq("Failed to build partitions: partition calculation failed"));
  }

  @Test
  void createJobKeepsTheOutcomeOfAJobEndedWhileItsPartitionsWereBuilt() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob created =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.INITIALIZING).build();
    emulateReindexLock();

    when(recoveryManager.checkForBlockingJob()).thenReturn(Optional.empty());
    when(coordinator.createJob(any(), any(), eq("admin"), any())).thenReturn(created);
    when(coordinator.getJob(jobId))
        .thenReturn(Optional.of(created.withStatus(IndexJobStatus.FAILED)));
    when(coordinator.initializePartitions(eq(jobId), any()))
        .thenThrow(new IllegalStateException("not marking it READY"));

    assertThrows(
        IllegalStateException.class,
        () ->
            executor.createJob(
                Set.of("table"),
                new EventPublisherJob().withEntities(Set.of("table")),
                "admin",
                ReindexingConfiguration.builder().build()));

    verify(jobDAO, never())
        .update(
            eq(jobId.toString()),
            anyString(),
            anyLong(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            any(),
            anyLong(),
            any());
  }

  @Test
  void performStartupRecoveryDelegatesToRecoveryManager() {
    JobRecoveryManager.RecoveryResult recovery =
        JobRecoveryManager.RecoveryResult.builder()
            .incrementRecovered()
            .incrementRecovered()
            .build();
    when(recoveryManager.performStartupRecovery()).thenReturn(recovery);

    assertSame(recovery, executor.performStartupRecovery());
  }

  @Test
  void joinJobStoresCurrentJobWhenFound() {
    SearchIndexJob job =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();
    when(coordinator.getJob(job.getId())).thenReturn(Optional.of(job));

    Optional<SearchIndexJob> result = executor.joinJob(job.getId());

    assertTrue(result.isPresent());
    assertSame(job, result.get());
    assertSame(job, executor.getCurrentJob());
  }

  @Test
  void stopStopsWorkersAndRequestsCoordinatorStopOnlyOnce() throws Exception {
    SearchIndexJob job =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();
    PartitionWorker worker = mock(PartitionWorker.class);
    @SuppressWarnings("unchecked")
    List<PartitionWorker> activeWorkers = (List<PartitionWorker>) getField("activeWorkers");
    activeWorkers.add(worker);
    setField("currentJob", job);

    executor.stop();
    executor.stop();

    assertTrue(executor.isStopped());
    verify(worker, times(1)).stop();
    verify(coordinator, times(1)).requestStop(job.getId());
  }

  /**
   * Regression: a stop that lands while {@code createJob()} is still building partitions finds no
   * job to stop. {@code execute()} then started the job anyway, leaving it RUNNING with none of our
   * workers on it, so peer servers adopted it as an orphan, reindexed what the user had stopped,
   * and the app run stayed "running" for good.
   */
  @Test
  void executeEndsJobStoppedBeforeItStartedInsteadOfStartingIt() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob readyJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).build();
    ReindexingProgressListener listener = mock(ReindexingProgressListener.class);
    executor.addListener(listener);
    executor.stop();
    setField("currentJob", readyJob);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(readyJob));
    when(coordinator.getJobWithAggregatedStats(jobId))
        .thenReturn(readyJob.withStatus(IndexJobStatus.STOPPED));

    DistributedSearchIndexExecutor.ExecutionResult result =
        executor.execute(
            mock(BulkSink.class),
            stagedContext("table"),
            ReindexingConfiguration.builder().entities(Set.of("table")).build());

    assertEquals(IndexJobStatus.STOPPED, result.status());
    verify(coordinator, never()).startJob(jobId);
    verify(coordinator).requestStop(jobId);
    verify(coordinator).releaseReindexLock(jobId);
    verify(listener, never()).onJobStarted(any());
  }

  @Test
  void executorCreatedForAnAlreadyStoppedRunIsStopped() {
    ReindexStopSignal stopSignal = new ReindexStopSignal();
    stopSignal.requestStop();

    DistributedSearchIndexExecutor lateExecutor =
        new DistributedSearchIndexExecutor(collectionDAO, 10, stopSignal);

    assertTrue(lateExecutor.isStopped());
  }

  @Test
  void stoppingTheRunStopsTheExecutorAndItsJob() throws Exception {
    ReindexStopSignal stopSignal = new ReindexStopSignal();
    executor = new DistributedSearchIndexExecutor(collectionDAO, 10, stopSignal);
    setField("coordinator", coordinator);
    SearchIndexJob job =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();
    setField("currentJob", job);

    stopSignal.requestStop();

    assertTrue(executor.isStopped());
    verify(coordinator).requestStop(job.getId());
  }

  /**
   * Regression: clicking Stop in the UI used to "do nothing" because workers blocked inside the
   * bulk-sink semaphore, slow DB queries, or {@code waitForSinkOperations} (5-min deadline)
   * never observed the {@code stopped} boolean. {@code stop()} must also call
   * {@code workerExecutor.shutdownNow()} so blocked threads get interrupted and exit promptly.
   */
  @Test
  void stopShutsDownWorkerExecutorImmediately() throws Exception {
    SearchIndexJob job =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();
    setField("currentJob", job);
    java.util.concurrent.ExecutorService workerExecutor =
        mock(java.util.concurrent.ExecutorService.class);
    when(workerExecutor.isShutdown()).thenReturn(false);
    setField("workerExecutor", workerExecutor);

    executor.stop();

    verify(workerExecutor, times(1)).shutdownNow();
  }

  @Test
  void stopSkipsShutdownNowIfWorkerExecutorAlreadyShutDown() throws Exception {
    SearchIndexJob job =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();
    setField("currentJob", job);
    java.util.concurrent.ExecutorService workerExecutor =
        mock(java.util.concurrent.ExecutorService.class);
    when(workerExecutor.isShutdown()).thenReturn(true);
    setField("workerExecutor", workerExecutor);

    executor.stop();

    verify(workerExecutor, never()).shutdownNow();
  }

  @Test
  void getFreshStatsAndUpdateStagedIndexMappingUseCurrentJob() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob current =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build();
    SearchIndexJob refreshed = current.withSuccessRecords(12).withFailedRecords(1);
    setField("currentJob", current);
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(refreshed);

    SearchIndexJob job = executor.getJobWithFreshStats();
    executor.updateStagedIndexMapping(Map.of("table", "staged_table"));

    assertSame(refreshed, job);
    verify(coordinator).updateStagedIndexMapping(jobId, Map.of("table", "staged_table"));
  }

  @Test
  void initializeEntityTrackerCountsPartitionsAndWiresPromotionCallback() throws Exception {
    UUID jobId = UUID.randomUUID();
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    SearchRepository searchRepository = mock(SearchRepository.class);
    RecreateIndexHandler recreateHandler = mock(RecreateIndexHandler.class);

    when(coordinator.getPartitions(jobId, null))
        .thenReturn(
            List.of(
                partition(jobId, "table", PartitionStatus.PENDING),
                partition(jobId, "table", PartitionStatus.COMPLETED),
                partition(jobId, "dashboard", PartitionStatus.FAILED)));
    when(stagedIndexContext.getEntities()).thenReturn(Set.of("table", "dashboard"));
    setField("entityTracker", new EntityCompletionTracker(jobId));
    setField("stagedIndexContext", stagedIndexContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.createReindexHandler()).thenReturn(recreateHandler);

      invokePrivate("initializeEntityTracker", new Class<?>[] {UUID.class}, jobId);
    }

    EntityCompletionTracker tracker = executor.getEntityTracker();
    assertNotNull(tracker);
    assertEquals(2, tracker.getStatus("table").totalPartitions());
    assertEquals(1, tracker.getStatus("dashboard").totalPartitions());
    assertSame(recreateHandler, getField("indexPromotionHandler"));
  }

  @Test
  void initializeEntityTrackerCallbackPromotesEntityWhenTrackingCompletes() throws Exception {
    UUID jobId = UUID.randomUUID();
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    DefaultRecreateHandler recreateHandler = mock(DefaultRecreateHandler.class);
    SearchRepository searchRepository = mock(SearchRepository.class);

    when(coordinator.getPartitions(jobId, null))
        .thenReturn(List.of(partition(jobId, "table", PartitionStatus.PENDING)));
    when(stagedIndexContext.getEntities()).thenReturn(Set.of("table"));
    when(stagedIndexContext.getStagedIndex("table")).thenReturn(Optional.of("staged_table"));
    when(stagedIndexContext.getCanonicalIndex("table")).thenReturn(Optional.of("table_search"));
    when(stagedIndexContext.getOriginalIndex("table")).thenReturn(Optional.of("table_current"));
    when(stagedIndexContext.getCanonicalAlias("table")).thenReturn(Optional.of("table_alias"));
    when(stagedIndexContext.getExistingAliases("table")).thenReturn(Set.of("table_existing"));
    when(stagedIndexContext.getParentAliases("table")).thenReturn(List.of("table_parent"));
    setField("entityTracker", new EntityCompletionTracker(jobId));
    setField("stagedIndexContext", stagedIndexContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.createReindexHandler()).thenReturn(recreateHandler);

      invokePrivate("initializeEntityTracker", new Class<?>[] {UUID.class}, jobId);
    }

    executor.getEntityTracker().recordPartitionComplete("table", false);

    verify(recreateHandler).promoteEntityIndex(any(EntityReindexContext.class), eq(true));
  }

  @Test
  void anEntityFinishingAfterAWriteBlockIsPromotedAsStoppedByIt() throws Exception {
    UUID jobId = UUID.randomUUID();
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    DefaultRecreateHandler defaultHandler = mock(DefaultRecreateHandler.class);
    when(stagedIndexContext.getStagedIndex("table")).thenReturn(Optional.of("staged_table"));
    setField("stagedIndexContext", stagedIndexContext);
    setField("indexPromotionHandler", defaultHandler);
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build());
    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(
                SearchIndexJob.builder()
                    .id(jobId)
                    .status(IndexJobStatus.FAILED)
                    .errorMessage(ReindexWriteBlock.jobError("server-b", "blocked"))
                    .build()));

    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);

    ArgumentCaptor<EntityReindexContext> contextCaptor =
        ArgumentCaptor.forClass(EntityReindexContext.class);
    verify(defaultHandler).promoteEntityIndex(contextCaptor.capture(), eq(true));
    assertTrue(contextCaptor.getValue().isStoppedByWriteBlock());
  }

  /**
   * After a stall the lock lapsed and another run took it: an entity finishing here must not be
   * promoted, which would move aliases and delete indexes the new run is building. Its staged index
   * stops receiving this server's live writes but is not deleted.
   */
  @Test
  void anEntityIsNotPromotedOnceAnotherRunHoldsTheLock() throws Exception {
    UUID jobId = UUID.randomUUID();
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    DefaultRecreateHandler defaultHandler = mock(DefaultRecreateHandler.class);
    when(stagedIndexContext.getStagedIndex("table")).thenReturn(Optional.of("staged_table"));
    setField("stagedIndexContext", stagedIndexContext);
    setField("indexPromotionHandler", defaultHandler);
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build());
    ((AtomicBoolean) getField("runHoldsLock")).set(true);
    when(coordinator.refreshReindexLock(jobId)).thenReturn(false);
    when(coordinator.tryAcquireReindexLock(jobId)).thenReturn(false);

    SearchRepository searchRepository = mock(SearchRepository.class);

    Object promoted;
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      promoted =
          invokePrivate(
              "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);
    }

    assertEquals(false, promoted);
    verify(defaultHandler, never()).promoteEntityIndex(any(), anyBoolean());
    verify(searchRepository).unregisterStagedIndex("table", "staged_table");
    verify(searchRepository, never()).getSearchClient();
  }

  @Test
  void aWriteBlockFailsTheJobWithItsCauseAndStopsTheRun() throws Exception {
    UUID jobId = UUID.randomUUID();
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build());

    invokePrivate(
        "stopOnWriteBlock",
        new Class<?>[] {UUID.class, String.class},
        jobId,
        "index [t] blocked by: [TOO_MANY_REQUESTS/12/disk usage exceeded flood-stage watermark]");

    ArgumentCaptor<String> cause = ArgumentCaptor.forClass(String.class);
    verify(coordinator).failJob(eq(jobId), cause.capture());
    assertTrue(cause.getValue().startsWith("Search cluster refused writes on server "));
    assertTrue(cause.getValue().contains("flood-stage"), cause.getValue());
    assertTrue(executor.isStopped());
  }

  @Test
  void promoteEntityIndexUsesDefaultAndGenericHandlers() throws Exception {
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    DefaultRecreateHandler defaultHandler = mock(DefaultRecreateHandler.class);
    RecreateIndexHandler genericHandler = mock(RecreateIndexHandler.class);
    when(stagedIndexContext.getStagedIndex("table")).thenReturn(Optional.of("staged_table"));
    when(stagedIndexContext.getCanonicalIndex("table")).thenReturn(Optional.of("table_search"));
    when(stagedIndexContext.getOriginalIndex("table")).thenReturn(Optional.of("table_current"));
    when(stagedIndexContext.getCanonicalAlias("table")).thenReturn(Optional.of("table_alias"));
    when(stagedIndexContext.getExistingAliases("table")).thenReturn(Set.of("table_existing"));
    when(stagedIndexContext.getParentAliases("table")).thenReturn(List.of("table_parent"));

    setField("stagedIndexContext", stagedIndexContext);
    setField("indexPromotionHandler", defaultHandler);

    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);

    ArgumentCaptor<EntityReindexContext> contextCaptor =
        ArgumentCaptor.forClass(EntityReindexContext.class);
    verify(defaultHandler).promoteEntityIndex(contextCaptor.capture(), eq(true));
    assertEquals("table", contextCaptor.getValue().getEntityType());
    assertEquals("staged_table", contextCaptor.getValue().getStagedIndex());
    assertTrue(contextCaptor.getValue().getParentAliases().contains("table_parent"));

    setField("indexPromotionHandler", genericHandler);
    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);
    verify(genericHandler).finalizeReindex(any(EntityReindexContext.class), eq(true));

    when(stagedIndexContext.getStagedIndex("topic")).thenReturn(Optional.empty());
    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "topic", true);
    verifyNoMoreInteractions(genericHandler);
  }

  @Test
  void anEntityWithFailedRecordsWaitsForTheJobFinalizer() throws Exception {
    DefaultRecreateHandler defaultHandler = mock(DefaultRecreateHandler.class);
    setField("stagedIndexContext", mock(ReindexContext.class));
    setField("indexPromotionHandler", defaultHandler);

    Object promoted =
        invokePrivate(
            "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", false);

    assertEquals(false, promoted);
    verifyNoInteractions(defaultHandler);
  }

  @Test
  void promoteEntityIndexReturnsWithoutContextAndSwallowsHandlerFailures() throws Exception {
    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);

    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    DefaultRecreateHandler defaultHandler = mock(DefaultRecreateHandler.class);
    when(stagedIndexContext.getStagedIndex("table")).thenReturn(Optional.of("staged_table"));
    when(stagedIndexContext.getCanonicalIndex("table")).thenReturn(Optional.of("table_search"));
    when(stagedIndexContext.getOriginalIndex("table")).thenReturn(Optional.of("table_current"));
    when(stagedIndexContext.getCanonicalAlias("table")).thenReturn(Optional.of("table_alias"));
    when(stagedIndexContext.getExistingAliases("table")).thenReturn(Set.of());
    when(stagedIndexContext.getParentAliases("table")).thenReturn(List.of());
    doThrow(new IllegalStateException("promotion failed"))
        .when(defaultHandler)
        .promoteEntityIndex(any(EntityReindexContext.class), eq(true));

    setField("stagedIndexContext", stagedIndexContext);
    setField("indexPromotionHandler", defaultHandler);

    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);

    verify(defaultHandler).promoteEntityIndex(any(EntityReindexContext.class), eq(true));
  }

  @Test
  void applyAndResetPoolSizesRouteToMatchingSinkTypes() throws Exception {
    ReindexingConfiguration config =
        ReindexingConfiguration.builder().fieldFetchThreads(3).docBuildThreads(4).build();
    OpenSearchBulkSink openSearchSink = mock(OpenSearchBulkSink.class);
    ElasticSearchBulkSink elasticSearchSink = mock(ElasticSearchBulkSink.class);

    try (MockedStatic<EntityRepository> entityRepositoryMock = mockStatic(EntityRepository.class);
        MockedStatic<OpenSearchBulkSink> openSearchMock = mockStatic(OpenSearchBulkSink.class);
        MockedStatic<ElasticSearchBulkSink> elasticSearchMock =
            mockStatic(ElasticSearchBulkSink.class)) {

      invokePrivate(
          "applyPoolSizes",
          new Class<?>[] {
            ReindexingConfiguration.class,
            org.openmetadata.service.apps.bundles.searchIndex.BulkSink.class
          },
          config,
          openSearchSink);
      invokePrivate(
          "resetPoolSizes",
          new Class<?>[] {org.openmetadata.service.apps.bundles.searchIndex.BulkSink.class},
          openSearchSink);
      invokePrivate(
          "applyPoolSizes",
          new Class<?>[] {
            ReindexingConfiguration.class,
            org.openmetadata.service.apps.bundles.searchIndex.BulkSink.class
          },
          config,
          elasticSearchSink);
      invokePrivate(
          "resetPoolSizes",
          new Class<?>[] {org.openmetadata.service.apps.bundles.searchIndex.BulkSink.class},
          elasticSearchSink);

      entityRepositoryMock.verify(() -> EntityRepository.setFieldFetchPoolSize(3), times(2));
      entityRepositoryMock.verify(EntityRepository::resetFieldFetchPoolSize, times(2));
      openSearchMock.verify(() -> OpenSearchBulkSink.setDocBuildPoolSize(4));
      openSearchMock.verify(OpenSearchBulkSink::resetDocBuildPoolSize);
      elasticSearchMock.verify(() -> ElasticSearchBulkSink.setDocBuildPoolSize(4));
      elasticSearchMock.verify(ElasticSearchBulkSink::resetDocBuildPoolSize);
    }
  }

  @Test
  void resetPoolSizesSwallowsStaticResetFailures() throws Exception {
    try (MockedStatic<EntityRepository> entityRepositoryMock = mockStatic(EntityRepository.class)) {
      entityRepositoryMock
          .when(EntityRepository::resetFieldFetchPoolSize)
          .thenThrow(new IllegalStateException("reset failed"));

      invokePrivate(
          "resetPoolSizes",
          new Class<?>[] {org.openmetadata.service.apps.bundles.searchIndex.BulkSink.class},
          mock(OpenSearchBulkSink.class));
    }
  }

  @Test
  void executeDoesNotNotifyPeersWhenStartedJobIsNotRunning() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob readyJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).build();
    SearchIndexJob failedStart = readyJob.withStatus(IndexJobStatus.FAILED);
    DistributedJobNotifier notifier = mock(DistributedJobNotifier.class);
    BulkSink bulkSink = mock(BulkSink.class);
    setField("currentJob", readyJob);
    setField("jobNotifier", notifier);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(failedStart));

    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.execute(
                    bulkSink,
                    stagedContext("table"),
                    ReindexingConfiguration.builder().entities(Set.of("table")).build()));

    assertTrue(exception.getMessage().contains(IndexJobStatus.FAILED.name()));
    verify(coordinator).startJob(jobId);
    verify(notifier, never()).notifyJobStarted(any(), anyString());
  }

  @Test
  void executeDoesNotRebroadcastStartWhenJoiningRunningJob() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.RUNNING)
            .startedAt(100L)
            .totalRecords(10)
            .successRecords(10)
            .completedAt(200L)
            .build();
    BulkSink bulkSink = mock(BulkSink.class);
    DistributedJobNotifier notifier = mock(DistributedJobNotifier.class);
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample timerSample = mock(Timer.Sample.class);

    setField("currentJob", runningJob);
    setField("jobNotifier", notifier);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(runningJob), Optional.of(runningJob));
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.empty());
    when(coordinator.getPartitions(eq(jobId), any())).thenReturn(List.of());
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(runningJob);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregatorConstruction =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> failureConstruction =
            mockConstruction(IndexingFailureRecorder.class);
        MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {

      metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);
      when(metrics.startJobTimer()).thenReturn(timerSample);

      DistributedSearchIndexExecutor.ExecutionResult result =
          executor.execute(
              bulkSink,
              stagedContext("table"),
              ReindexingConfiguration.builder()
                  .entities(Set.of("table"))
                  .consumerThreads(1)
                  .build());

      assertEquals(IndexJobStatus.RUNNING, result.status());
      verify(notifier, never()).notifyJobStarted(any(), anyString());
      verify(aggregatorConstruction.constructed().get(0)).start();
      verify(failureConstruction.constructed().get(0)).close();
    }
  }

  @Test
  void executeRequiresCurrentJobBeforeRunning() {
    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.execute(
                    mock(BulkSink.class), null, ReindexingConfiguration.builder().build()));

    assertTrue(exception.getMessage().contains("No job to execute"));
  }

  @Test
  void executeRunsMinimalHappyPathAndCleansUpResources() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob readyJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.READY)
            .createdAt(100L)
            .totalRecords(15)
            .build();
    SearchIndexJob runningJob =
        readyJob
            .withStatus(IndexJobStatus.RUNNING)
            .withStartedAt(200L)
            .withSuccessRecords(0)
            .withFailedRecords(0);
    SearchIndexJob completedJob =
        runningJob
            .withStatus(IndexJobStatus.COMPLETED)
            .withSuccessRecords(15)
            .withFailedRecords(0)
            .withCompletedAt(400L);
    BulkSink bulkSink = mock(BulkSink.class);
    DistributedJobNotifier notifier = mock(DistributedJobNotifier.class);
    DistributedJobStatsAggregator aggregator = mock(DistributedJobStatsAggregator.class);
    IndexingFailureRecorder failureRecorder = mock(IndexingFailureRecorder.class);
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample timerSample = mock(Timer.Sample.class);
    AtomicInteger getJobCalls = new AtomicInteger();

    setField("currentJob", readyJob);
    setField("jobNotifier", notifier);
    when(notifier.getType()).thenReturn("redis");
    when(coordinator.getJob(jobId))
        .thenAnswer(
            invocation -> {
              int call = getJobCalls.getAndIncrement();
              if (call < 2) {
                return Optional.of(runningJob);
              }
              return Optional.of(completedJob);
            });
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.empty());
    when(coordinator.getPartitions(eq(jobId), any())).thenReturn(List.of());
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(completedJob);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregatorConstruction =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> failureConstruction =
            mockConstruction(
                IndexingFailureRecorder.class, DistributedSearchIndexExecutorTest::prepare);
        MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {

      metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);
      when(metrics.startJobTimer()).thenReturn(timerSample);

      DistributedSearchIndexExecutor.ExecutionResult result =
          executor.execute(
              bulkSink,
              stagedContext("table"),
              ReindexingConfiguration.builder()
                  .entities(Set.of("table"))
                  .consumerThreads(1)
                  .statsIntervalMs(1)
                  .build());

      assertEquals(IndexJobStatus.COMPLETED, result.status());
      assertEquals(15, result.successRecords());
      assertFalse(DistributedSearchIndexExecutor.isCoordinatingJob(jobId));
      assertSame(completedJob, executor.getCurrentJob());

      assertEquals(1, aggregatorConstruction.constructed().size());
      assertEquals(1, failureConstruction.constructed().size());
      aggregator = aggregatorConstruction.constructed().get(0);
      failureRecorder = failureConstruction.constructed().get(0);

      verify(coordinator).startJob(jobId);
      verify(notifier).notifyJobStarted(jobId, "SEARCH_INDEX");
      verify(notifier).notifyJobCompleted(jobId);
      verify(aggregator).start();
      verify(aggregator).forceUpdate();
      verify(aggregator).stop();
      verify(failureRecorder).close();
      verify(bulkSink).flushAndAwait(60);
      verify(bulkSink, times(2)).setFailureCallback(any());
      verify(metrics).recordJobStarted();
      verify(metrics).recordJobCompleted(timerSample);
      verify(coordinator, times(2)).checkAndUpdateJobCompletion(jobId);
      // The strategy still promotes after execute() returns; the lock must outlive execute() so
      // the job keeps looking alive to every server's orphan sweep until finishRun().
      verify(coordinator, never()).releaseReindexLock(jobId);

      executor.finishRun();
      executor.finishRun();

      verify(coordinator, times(1)).releaseReindexLock(jobId);
    }
  }

  /**
   * A database timeout in a worker's claim loop is retried; the worker neither fails the run nor
   * gives up and leaves its partitions to nobody.
   */
  @Test
  void aWorkerRetriesADatabaseTimeoutInsteadOfFailingOrLeavingTheRun() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob readyJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.READY)
            .createdAt(100L)
            .totalRecords(15)
            .build();
    SearchIndexJob runningJob =
        readyJob
            .withStatus(IndexJobStatus.RUNNING)
            .withStartedAt(200L)
            .withSuccessRecords(0)
            .withFailedRecords(0);
    SearchIndexJob completedJob =
        runningJob
            .withStatus(IndexJobStatus.COMPLETED)
            .withSuccessRecords(15)
            .withFailedRecords(0)
            .withCompletedAt(400L);
    BulkSink bulkSink = mock(BulkSink.class);
    DistributedJobNotifier notifier = mock(DistributedJobNotifier.class);
    DistributedJobStatsAggregator aggregator = mock(DistributedJobStatsAggregator.class);
    IndexingFailureRecorder failureRecorder = mock(IndexingFailureRecorder.class);
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample timerSample = mock(Timer.Sample.class);
    AtomicInteger getJobCalls = new AtomicInteger();

    setField("currentJob", readyJob);
    setField("jobNotifier", notifier);
    when(notifier.getType()).thenReturn("redis");
    AtomicInteger claims = new AtomicInteger();
    // The job stays RUNNING until the worker has come back for a second claim after the timeout.
    when(coordinator.getJob(jobId))
        .thenAnswer(
            invocation ->
                Optional.of(
                    getJobCalls.getAndIncrement() < 2 || claims.get() < 2
                        ? runningJob
                        : completedJob));
    when(coordinator.claimNextPartition(jobId))
        .thenAnswer(
            invocation -> {
              if (claims.incrementAndGet() == 1) {
                throw new ConnectionException(new SQLException("Connection is not available"));
              }
              return Optional.empty();
            });
    when(coordinator.getPartitions(eq(jobId), any())).thenReturn(List.of());
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(completedJob);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregatorConstruction =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> failureConstruction =
            mockConstruction(
                IndexingFailureRecorder.class, DistributedSearchIndexExecutorTest::prepare);
        MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {

      metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);
      when(metrics.startJobTimer()).thenReturn(timerSample);

      DistributedSearchIndexExecutor.ExecutionResult result =
          executor.execute(
              bulkSink,
              stagedContext("table"),
              ReindexingConfiguration.builder()
                  .entities(Set.of("table"))
                  .consumerThreads(1)
                  .statsIntervalMs(1)
                  .build());

      assertEquals(IndexJobStatus.COMPLETED, result.status());
      assertFalse(executor.isStopped());
      verify(coordinator, times(2)).claimNextPartition(jobId);
      verify(bulkSink).setWriteBlockListener(isNotNull());
      verify(bulkSink).setWriteBlockListener(isNull());
      verify(jobDAO, never())
          .update(
              anyString(),
              eq(IndexJobStatus.FAILED.name()),
              anyLong(),
              anyLong(),
              anyLong(),
              any(),
              any(),
              any(),
              anyLong(),
              any());
    }
  }

  @Test
  void executeRecordsFailuresFromCleanupWithoutAbortingResult() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.RUNNING)
            .createdAt(100L)
            .startedAt(150L)
            .totalRecords(12)
            .build();
    SearchIndexJob failedJob =
        runningJob.withStatus(IndexJobStatus.FAILED).withFailedRecords(2).withCompletedAt(400L);
    BulkSink bulkSink = mock(BulkSink.class);
    ReindexingProgressListener listener = mock(ReindexingProgressListener.class);
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    SearchRepository searchRepository = mock(SearchRepository.class);
    RecreateIndexHandler indexPromotionHandler = mock(RecreateIndexHandler.class);
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample timerSample = mock(Timer.Sample.class);
    AtomicReference<BulkSink.FailureCallback> callbackRef = new AtomicReference<>();

    executor.addListener(listener);
    setField("currentJob", runningJob);
    when(coordinator.getJob(jobId))
        .thenReturn(Optional.of(runningJob), Optional.of(failedJob), Optional.of(failedJob));
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.empty());
    when(coordinator.getPartitions(eq(jobId), isNull()))
        .thenReturn(List.of(partition(jobId, "table", PartitionStatus.COMPLETED)));
    when(coordinator.getPartitions(eq(jobId), eq(PartitionStatus.PENDING))).thenReturn(List.of());
    when(coordinator.getPartitions(eq(jobId), eq(PartitionStatus.PROCESSING)))
        .thenReturn(List.of());
    when(coordinator.getPartitions(eq(jobId), eq(PartitionStatus.COMPLETED)))
        .thenReturn(List.of(partition(jobId, "table", PartitionStatus.COMPLETED)));
    when(coordinator.getPartitions(eq(jobId), eq(PartitionStatus.FAILED))).thenReturn(List.of());
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(failedJob);
    doAnswer(
            invocation -> {
              BulkSink.FailureCallback callback = invocation.getArgument(0);
              if (callback != null) {
                callbackRef.set(callback);
              }
              return null;
            })
        .when(bulkSink)
        .setFailureCallback(any());
    when(bulkSink.flushAndAwait(60)).thenThrow(new IllegalStateException("flush failed"));
    doThrow(new IllegalStateException("clear failed")).when(bulkSink).setFailureCallback(null);
    doThrow(new IllegalStateException("release failed"))
        .when(coordinator)
        .releaseReindexLock(jobId);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregatorConstruction =
            mockConstruction(
                DistributedJobStatsAggregator.class,
                (mock, context) ->
                    doThrow(new IllegalStateException("stats failed")).when(mock).forceUpdate());
        MockedConstruction<IndexingFailureRecorder> failureConstruction =
            mockConstruction(
                IndexingFailureRecorder.class,
                (mock, context) ->
                    doThrow(new IllegalStateException("close failed")).when(mock).close());
        MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.createReindexHandler()).thenReturn(indexPromotionHandler);
      metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);
      when(metrics.startJobTimer()).thenReturn(timerSample);

      DistributedSearchIndexExecutor.ExecutionResult result =
          executor.execute(
              bulkSink,
              stagedIndexContext,
              ReindexingConfiguration.builder()
                  .entities(Set.of("table"))
                  .consumerThreads(1)
                  .build());

      assertEquals(IndexJobStatus.FAILED, result.status());
      assertEquals(failedJob, executor.getCurrentJob());
      assertNotNull(callbackRef.get());

      IndexingFailureRecorder failureRecorder = failureConstruction.constructed().get(0);
      callbackRef
          .get()
          .onFailure(
              "table",
              "1",
              "table.fqn",
              "process failed",
              IndexingFailureRecorder.FailureStage.PROCESS);
      callbackRef
          .get()
          .onFailure(
              "table", "1", "table.fqn", "sink failed", IndexingFailureRecorder.FailureStage.SINK);

      verify(failureRecorder).recordProcessFailure("table", "1", "table.fqn", "process failed");
      verify(failureRecorder).recordSinkFailure("table", "1", "table.fqn", "sink failed");
      verify(aggregatorConstruction.constructed().get(0)).setProgressListener(any(), any());
      verify(metrics).recordJobFailed(timerSample);
    }
  }

  @Test
  void executeHandlesInterruptedAwaitAndStoppedMetricsCleanup() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.RUNNING)
            .startedAt(100L)
            .totalRecords(8)
            .build();
    SearchIndexJob stoppedJob =
        runningJob
            .withStatus(IndexJobStatus.STOPPED)
            .withSuccessRecords(6)
            .withFailedRecords(2)
            .withCompletedAt(200L);
    BulkSink bulkSink = mock(BulkSink.class);
    DistributedJobNotifier notifier = mock(DistributedJobNotifier.class);
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample timerSample = mock(Timer.Sample.class);

    setField("currentJob", runningJob);
    setField("jobNotifier", notifier);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(stoppedJob));
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(stoppedJob);
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.empty());
    when(coordinator.getPartitions(eq(jobId), any())).thenReturn(List.of());
    when(bulkSink.flushAndAwait(60)).thenReturn(false);
    doThrow(new IllegalStateException("metrics failed"))
        .when(metrics)
        .recordJobStopped(timerSample);
    doThrow(new IllegalStateException("notify failed")).when(notifier).notifyJobCompleted(jobId);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregatorConstruction =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> failureConstruction =
            mockConstruction(IndexingFailureRecorder.class);
        MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {

      metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);
      when(metrics.startJobTimer()).thenReturn(timerSample);

      Thread.currentThread().interrupt();
      try {
        DistributedSearchIndexExecutor.ExecutionResult result =
            executor.execute(
                bulkSink,
                stagedContext("table"),
                ReindexingConfiguration.builder()
                    .entities(Set.of("table"))
                    .consumerThreads(1)
                    .build());

        assertEquals(IndexJobStatus.STOPPED, result.status());
        assertSame(stoppedJob, executor.getCurrentJob());
      } finally {
        Thread.interrupted();
      }

      verify(aggregatorConstruction.constructed().get(0)).start();
      verify(aggregatorConstruction.constructed().get(0)).forceUpdate();
      verify(aggregatorConstruction.constructed().get(0)).stop();
      verify(failureConstruction.constructed().get(0)).close();
      verify(bulkSink).flushAndAwait(60);
      verify(metrics).recordJobStopped(timerSample);
      verify(notifier).notifyJobCompleted(jobId);
    }
  }

  @Test
  void executeForceCompletesStoppingJobsDuringCleanupAndRecordsStoppedMetrics() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.RUNNING)
            .startedAt(100L)
            .totalRecords(3)
            .build();
    SearchIndexJob stoppingJob = runningJob.withStatus(IndexJobStatus.STOPPING);
    SearchIndexJob stoppedJob =
        runningJob
            .withStatus(IndexJobStatus.STOPPED)
            .withSuccessRecords(2)
            .withFailedRecords(1)
            .withCompletedAt(200L);
    BulkSink bulkSink = mock(BulkSink.class);
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample timerSample = mock(Timer.Sample.class);

    setField("currentJob", runningJob);
    when(coordinator.getJob(jobId))
        .thenReturn(Optional.of(runningJob), Optional.of(stoppingJob), Optional.of(stoppedJob));
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.empty());
    when(coordinator.getPartitions(jobId, PartitionStatus.PENDING)).thenReturn(List.of());
    when(coordinator.getPartitions(jobId, PartitionStatus.PROCESSING)).thenReturn(List.of());
    when(coordinator.getPartitions(jobId, PartitionStatus.COMPLETED)).thenReturn(List.of());
    when(coordinator.getPartitions(jobId, PartitionStatus.FAILED)).thenReturn(List.of());
    when(coordinator.getJobWithAggregatedStats(jobId)).thenReturn(stoppedJob);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    doThrow(new IllegalStateException("cleanup failed"))
        .when(coordinator)
        .forceCompleteProcessingPartitions(jobId);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregatorConstruction =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> failureConstruction =
            mockConstruction(IndexingFailureRecorder.class);
        MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {

      metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);
      when(metrics.startJobTimer()).thenReturn(timerSample);

      DistributedSearchIndexExecutor.ExecutionResult result =
          executor.execute(
              bulkSink,
              stagedContext("table"),
              ReindexingConfiguration.builder()
                  .entities(Set.of("table"))
                  .consumerThreads(1)
                  .build());

      assertEquals(IndexJobStatus.STOPPED, result.status());
      assertSame(stoppedJob, executor.getCurrentJob());
      verify(aggregatorConstruction.constructed().get(0)).forceUpdate();
      verify(failureConstruction.constructed().get(0)).close();
      verify(coordinator).forceCompleteProcessingPartitions(jobId);
      verify(metrics).recordJobStopped(timerSample);
    }
  }

  @Test
  void driveJobToTerminalStateWaitsForParticipantsInsteadOfForceCancelling() throws Exception {
    UUID jobId = UUID.randomUUID();
    // A non-STOPPING job whose workers drained, but a participant's partition is still PROCESSING
    // and the job has not reached a terminal state yet.
    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build()));
    when(coordinator.getPartitions(jobId, PartitionStatus.PROCESSING))
        .thenReturn(List.of(partition(jobId, "table", PartitionStatus.PROCESSING)));

    invokePrivate(
        "driveJobToTerminalState", new Class<?>[] {UUID.class, boolean.class}, jobId, true);

    // We wait for the participant to finish so the entity is promoted with a fully-built index; the
    // in-flight partition must NOT be force-cancelled (that would promote a partial index). The
    // completion check still runs so the job terminalizes once the partition actually finishes.
    verify(coordinator, never()).forceCompleteProcessingPartitions(jobId);
    verify(coordinator).checkAndUpdateJobCompletion(jobId);
  }

  @Test
  void driveJobToTerminalStateForceCancelsProcessingPartitionsWhenStopping() throws Exception {
    UUID jobId = UUID.randomUUID();
    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(
                SearchIndexJob.builder().id(jobId).status(IndexJobStatus.STOPPING).build()));

    invokePrivate(
        "driveJobToTerminalState", new Class<?>[] {UUID.class, boolean.class}, jobId, true);

    // A user-requested stop force-cancels in-flight partitions so the job can reach STOPPED.
    verify(coordinator).forceCompleteProcessingPartitions(jobId);
    verify(coordinator).checkAndUpdateJobCompletion(jobId);
  }

  @Test
  void driveJobToTerminalStateDoesNotForceCancelWhenNoProcessingPartitionsRemain()
      throws Exception {
    UUID jobId = UUID.randomUUID();
    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build()));
    when(coordinator.getPartitions(jobId, PartitionStatus.PROCESSING)).thenReturn(List.of());

    invokePrivate(
        "driveJobToTerminalState", new Class<?>[] {UUID.class, boolean.class}, jobId, true);

    // Nothing is still processing, so there is nothing to force-cancel; the completion check alone
    // takes the job terminal.
    verify(coordinator, never()).forceCompleteProcessingPartitions(jobId);
    verify(coordinator).checkAndUpdateJobCompletion(jobId);
  }

  @Test
  void runWorkerLoopAggregatesPartitionResults() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build();
    SearchIndexJob completedJob = runningJob.withStatus(IndexJobStatus.COMPLETED);
    SearchIndexPartition partition = partition(jobId, "table", PartitionStatus.PENDING);
    BulkSink bulkSink = mock(BulkSink.class);
    AtomicLong totalSuccess = new AtomicLong();
    AtomicLong totalFailed = new AtomicLong();

    setField("currentJob", runningJob);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(runningJob), Optional.of(completedJob));
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.of(partition));

    try (MockedConstruction<PartitionWorker> workerConstruction =
        mockConstruction(
            PartitionWorker.class,
            (mock, context) ->
                when(mock.processPartition(partition))
                    .thenReturn(new PartitionWorker.PartitionResult(5, 2, false, 1, 1)))) {

      invokePrivate(
          "runWorkerLoop",
          new Class<?>[] {
            int.class,
            BulkSink.class,
            int.class,
            ReindexContext.class,
            AtomicLong.class,
            AtomicLong.class,
            ReindexingConfiguration.class
          },
          0,
          bulkSink,
          100,
          stagedContext("table"),
          totalSuccess,
          totalFailed,
          ReindexingConfiguration.builder().build());

      assertEquals(5L, totalSuccess.get());
      assertEquals(2L, totalFailed.get());
      assertEquals(5L, ((AtomicLong) getField("coordinatorReaderSuccess")).get());
      assertEquals(1L, ((AtomicLong) getField("coordinatorReaderFailed")).get());
      assertEquals(1L, ((AtomicLong) getField("coordinatorReaderWarnings")).get());
      assertEquals(1, ((AtomicInteger) getField("coordinatorPartitionsCompleted")).get());
      assertTrue(((Set<?>) getField("activePartitions")).isEmpty());
      assertTrue(((List<?>) getField("activeWorkers")).isEmpty());
      verify(workerConstruction.constructed().get(0)).processPartition(partition);
    }
  }

  @Test
  void runWorkerLoopRetriesClaimingAndBreaksOnInterruptedSleep() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build();
    SearchIndexPartition pendingPartition = partition(jobId, "table", PartitionStatus.PENDING);
    SearchIndexPartition processingPartition =
        partition(jobId, "table", PartitionStatus.PROCESSING);

    setField("currentJob", runningJob);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(runningJob));
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.empty());
    when(coordinator.getPartitions(jobId, PartitionStatus.PENDING))
        .thenReturn(List.of(pendingPartition));
    when(coordinator.getPartitions(jobId, PartitionStatus.PROCESSING))
        .thenReturn(List.of(processingPartition));

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread workerThread =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    invokePrivate(
                        "runWorkerLoop",
                        new Class<?>[] {
                          int.class,
                          BulkSink.class,
                          int.class,
                          ReindexContext.class,
                          AtomicLong.class,
                          AtomicLong.class,
                          ReindexingConfiguration.class
                        },
                        2,
                        mock(BulkSink.class),
                        100,
                        stagedContext("table"),
                        new AtomicLong(),
                        new AtomicLong(),
                        ReindexingConfiguration.builder().build());
                  } catch (Throwable t) {
                    failure.set(t);
                  }
                });

    Thread.sleep(1100);
    workerThread.interrupt();
    workerThread.join(2000);

    assertFalse(workerThread.isAlive());
    assertNull(failure.get());
    assertTrue(((Set<?>) getField("activePartitions")).isEmpty());
    assertTrue(((List<?>) getField("activeWorkers")).isEmpty());
  }

  @Test
  void runWorkerLoopSwallowsPartitionProcessingErrorsAndCleansUpState() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob runningJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build();
    SearchIndexJob completedJob = runningJob.withStatus(IndexJobStatus.COMPLETED);
    SearchIndexPartition partition = partition(jobId, "table", PartitionStatus.PENDING);

    setField("currentJob", runningJob);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(runningJob), Optional.of(completedJob));
    when(coordinator.claimNextPartition(jobId)).thenReturn(Optional.of(partition));

    try (MockedConstruction<PartitionWorker> workerConstruction =
        mockConstruction(
            PartitionWorker.class,
            (mock, context) ->
                when(mock.processPartition(partition))
                    .thenThrow(new IllegalStateException("boom")))) {

      invokePrivate(
          "runWorkerLoop",
          new Class<?>[] {
            int.class,
            BulkSink.class,
            int.class,
            ReindexContext.class,
            AtomicLong.class,
            AtomicLong.class,
            ReindexingConfiguration.class
          },
          1,
          mock(BulkSink.class),
          100,
          stagedContext("table"),
          new AtomicLong(),
          new AtomicLong(),
          ReindexingConfiguration.builder().build());

      assertTrue(((Set<?>) getField("activePartitions")).isEmpty());
      assertTrue(((List<?>) getField("activeWorkers")).isEmpty());
      assertEquals(0, ((AtomicInteger) getField("coordinatorPartitionsCompleted")).get());
      verify(workerConstruction.constructed().get(0)).processPartition(partition);
    }
  }

  @Test
  void backgroundLoopsExitCleanlyWhenInterrupted() throws Exception {
    SearchIndexJob runningJob =
        SearchIndexJob.builder().id(UUID.randomUUID()).status(IndexJobStatus.RUNNING).build();
    setField("currentJob", runningJob);

    runLoopUntilInterrupted(
        "runStaleReclaimerLoop", new Class<?>[] {UUID.class}, runningJob.getId());
    runLoopUntilInterrupted("runLockRefreshLoop", new Class<?>[] {UUID.class}, runningJob.getId());
    runLoopUntilInterrupted("runPartitionHeartbeatLoop", new Class<?>[] {});
  }

  /**
   * The reindex's own reads can hold every request-pool connection on a saturated database. The
   * loop that shows the job is alive must not wait behind them, or the lock expires and the orphan
   * sweep fails a running job.
   */
  @Test
  void lockRefreshRenewsThroughTheControlPlaneWhileTheRequestPoolIsStuck() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJobDAO controlJobDAO = mock(SearchIndexJobDAO.class);
    when(controlJobDAO.findById(jobId.toString())).thenReturn(jobRecord(jobId, "RUNNING"));
    when(coordinator.refreshReindexLock(jobId)).thenReturn(true);
    doAnswer(blockUntilInterrupted()).when(jobDAO).touchJob(anyString(), anyLong());
    when(coordinator.getJob(jobId)).thenAnswer(blockUntilInterrupted());
    setField("lockRefreshIntervalMs", 10L);

    try (AutoCloseable controlPlane =
        ReindexControlPlane.useForTesting(
            mock(SearchReindexLockDAO.class), controlJobDAO, mock(SearchIndexPartitionDAO.class))) {
      Thread loop = startLoop("runLockRefreshLoop", new Class<?>[] {UUID.class}, jobId);
      try {
        verify(controlJobDAO, timeout(2_000).atLeast(2)).touchJob(eq(jobId.toString()), anyLong());
      } finally {
        loop.interrupt();
        loop.join(2_000);
      }
    }
    verify(jobDAO, never()).touchJob(anyString(), anyLong());
    verify(coordinator, never()).getJob(jobId);
  }

  @Test
  void partitionHeartbeatsGoThroughTheControlPlaneWhileTheRequestPoolIsStuck() throws Exception {
    UUID jobId = UUID.randomUUID();
    UUID partitionId = UUID.randomUUID();
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build());
    @SuppressWarnings("unchecked")
    Set<UUID> activePartitions = (Set<UUID>) getField("activePartitions");
    activePartitions.add(partitionId);
    SearchIndexPartitionDAO controlPartitionDAO = mock(SearchIndexPartitionDAO.class);
    when(controlPartitionDAO.findByJobIdAndStatus(jobId.toString(), "PROCESSING"))
        .thenReturn(List.of(processingPartitionRecord(jobId, partitionId)));
    doAnswer(blockUntilInterrupted()).when(partitionDAO).updateHeartbeat(anyString(), anyLong());
    when(coordinator.getPartitions(eq(jobId), any())).thenAnswer(blockUntilInterrupted());
    setField("partitionHeartbeatIntervalMs", 10L);

    try (AutoCloseable controlPlane =
        ReindexControlPlane.useForTesting(
            mock(SearchReindexLockDAO.class), mock(SearchIndexJobDAO.class), controlPartitionDAO)) {
      Thread loop = startLoop("runPartitionHeartbeatLoop", new Class<?>[] {});
      try {
        verify(controlPartitionDAO, timeout(2_000).atLeast(2))
            .updateHeartbeat(eq(partitionId.toString()), anyLong());
      } finally {
        loop.interrupt();
        loop.join(2_000);
      }
    }
    verify(partitionDAO, never()).updateHeartbeat(anyString(), anyLong());
  }

  private Thread startLoop(String methodName, Class<?>[] parameterTypes, Object... args) {
    return Thread.ofPlatform()
        .start(
            () -> {
              try {
                invokePrivate(methodName, parameterTypes, args);
              } catch (Exception e) {
                // An interrupted loop may surface as a reflective exception; the caller asserts.
              }
            });
  }

  private static Answer<Object> blockUntilInterrupted() {
    return invocation -> {
      new CountDownLatch(1).await();
      return null;
    };
  }

  private static SearchIndexJobRecord jobRecord(UUID jobId, String status) {
    long now = System.currentTimeMillis();
    return new SearchIndexJobRecord(
        jobId.toString(),
        status,
        "{}",
        "staged_",
        null,
        10,
        0,
        0,
        0,
        "{}",
        "admin",
        now,
        now,
        null,
        now,
        null,
        null,
        1);
  }

  private static SearchIndexPartitionRecord processingPartitionRecord(
      UUID jobId, UUID partitionId) {
    long now = System.currentTimeMillis();
    return new SearchIndexPartitionRecord(
        partitionId.toString(),
        jobId.toString(),
        "table",
        0,
        0,
        10,
        10,
        10,
        50,
        "PROCESSING",
        0,
        0,
        0,
        0,
        SERVER_ID,
        now,
        now,
        null,
        now,
        null,
        0,
        0L,
        null);
  }

  /**
   * An OutOfMemoryError in a partition worker ended its task inside an executor whose Future
   * nobody read: nothing was logged and the job stayed RUNNING until the sweep called it
   * abandoned. The first such error fails the job with its cause and stops the run.
   */
  @Test
  void aWorkerKilledByAnErrorFailsTheJobWithItsCause() throws Exception {
    UUID jobId = UUID.randomUUID();
    when(partitionDAO.getAggregatedStats(jobId.toString())).thenReturn(null);

    invokePrivate(
        "onWorkerDied",
        new Class<?>[] {UUID.class, int.class, Error.class},
        jobId,
        2,
        new OutOfMemoryError("Java heap space"));
    invokePrivate(
        "onWorkerDied",
        new Class<?>[] {UUID.class, int.class, Error.class},
        jobId,
        3,
        new OutOfMemoryError("Java heap space"));

    verify(jobDAO, times(1))
        .update(
            eq(jobId.toString()),
            eq(IndexJobStatus.FAILED.name()),
            anyLong(),
            anyLong(),
            anyLong(),
            isNull(),
            isNull(),
            anyLong(),
            anyLong(),
            eq(
                "Reindex worker died on server "
                    + SERVER_ID
                    + ": java.lang.OutOfMemoryError: Java heap space"));
    assertTrue(executor.isStopped());
  }

  /**
   * When preparing the staged indexes fails after createJob(), execute() never runs, so finishRun()
   * has nothing to release. The job sat READY with its lock held and blocked every new run until
   * the lock expired.
   */
  @Test
  void aJobWhoseSetupFailedBeforeExecuteIsFailedAndItsLockFreed() throws Exception {
    UUID jobId = UUID.randomUUID();
    setField("currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).build());
    when(partitionDAO.getAggregatedStats(jobId.toString())).thenReturn(null);

    executor.failIfNotStarted("Reindex setup failed before indexing started: boom");

    verify(jobDAO)
        .update(
            eq(jobId.toString()),
            eq(IndexJobStatus.FAILED.name()),
            anyLong(),
            anyLong(),
            anyLong(),
            isNull(),
            isNull(),
            anyLong(),
            anyLong(),
            eq("Reindex setup failed before indexing started: boom"));
    verify(coordinator).releaseReindexLock(jobId);
  }

  /**
   * Starting the job is the first thing execute() does, and on a saturated database it can time
   * out before execute() owns the lock. The job must still be failed and its lock freed.
   */
  @Test
  void aJobWhoseStartFailedInsideExecuteIsFailedAndItsLockFreed() throws Exception {
    UUID jobId = UUID.randomUUID();
    setField("currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).build());
    doThrow(new ConnectionException(new SQLException("Connection is not available")))
        .when(coordinator)
        .startJob(jobId);

    assertThrows(
        ConnectionException.class,
        () ->
            executor.execute(
                mock(BulkSink.class),
                stagedContext("table"),
                ReindexingConfiguration.builder().entities(Set.of("table")).build()));
    executor.failIfNotStarted("Reindex setup failed before indexing started: timeout");

    verify(jobDAO)
        .update(
            eq(jobId.toString()),
            eq(IndexJobStatus.FAILED.name()),
            anyLong(),
            anyLong(),
            anyLong(),
            isNull(),
            isNull(),
            anyLong(),
            anyLong(),
            eq("Reindex setup failed before indexing started: timeout"));
    verify(coordinator).releaseReindexLock(jobId);
  }

  /**
   * Once execute() owns the lock, failIfNotStarted no longer ends the job. A setup step that
   * throws after that, here reading the partitions on a saturated database, must fail the job
   * itself, or it stays RUNNING with pending partitions other servers could still claim.
   */
  @Test
  void aSetupFailureAfterTheRunOwnsTheLockFailsTheJobAndStopsWhatItStarted() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob readyJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).createdAt(100L).build();
    BulkSink bulkSink = mock(BulkSink.class);
    setField("currentJob", readyJob);
    when(coordinator.getJob(jobId))
        .thenReturn(Optional.of(readyJob.withStatus(IndexJobStatus.RUNNING)));
    when(coordinator.getPartitions(jobId, null))
        .thenThrow(new ConnectionException(new SQLException("Connection is not available")));

    try (MockedConstruction<DistributedJobStatsAggregator> aggregators =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> recorders =
            mockConstruction(
                IndexingFailureRecorder.class, DistributedSearchIndexExecutorTest::prepare)) {
      assertThrows(
          ConnectionException.class,
          () ->
              executor.execute(
                  bulkSink,
                  stagedContext("table"),
                  ReindexingConfiguration.builder()
                      .entities(Set.of("table"))
                      .consumerThreads(1)
                      .statsIntervalMs(1)
                      .build()));
      verify(aggregators.constructed().getFirst()).stop();
    }
    executor.failIfNotStarted("Reindex setup failed before indexing started: timeout");
    executor.finishRun();

    ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(coordinator).failJob(eq(jobId), reason.capture());
    assertTrue(
        reason.getValue().startsWith("Reindex could not start on server " + SERVER_ID + ": "),
        reason.getValue());
    assertFalse(DistributedSearchIndexExecutor.isCoordinatingJob(jobId));
    verify(bulkSink).setWriteBlockListener(isNull());
    verify(coordinator).releaseReindexLock(jobId);
  }

  /**
   * A worker that leaves on an exception stops alone. When every worker has, nothing here will
   * finish the partitions, so the job fails with the cause instead of waiting for ever.
   */
  @Test
  void aJobWhoseWorkersAllFailIsFailedWithTheCauseInsteadOfLeftRunning() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob readyJob =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.READY).createdAt(100L).build();
    SearchIndexJob runningJob = readyJob.withStatus(IndexJobStatus.RUNNING).withStartedAt(200L);
    BulkSink bulkSink = mock(BulkSink.class);
    setField("currentJob", readyJob);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(runningJob));
    when(coordinator.claimNextPartition(jobId))
        .thenThrow(new IllegalStateException("partition row has no entity type"));
    when(coordinator.getPartitions(eq(jobId), any())).thenReturn(List.of());
    when(coordinator.getJobWithAggregatedStats(jobId))
        .thenReturn(runningJob.withStatus(IndexJobStatus.FAILED));
    when(bulkSink.flushAndAwait(60)).thenReturn(true);

    try (MockedConstruction<DistributedJobStatsAggregator> aggregators =
            mockConstruction(DistributedJobStatsAggregator.class);
        MockedConstruction<IndexingFailureRecorder> recorders =
            mockConstruction(
                IndexingFailureRecorder.class, DistributedSearchIndexExecutorTest::prepare)) {
      DistributedSearchIndexExecutor.ExecutionResult result =
          executor.execute(
              bulkSink,
              stagedContext("table"),
              ReindexingConfiguration.builder()
                  .entities(Set.of("table"))
                  .consumerThreads(2)
                  .statsIntervalMs(1)
                  .build());

      assertEquals(IndexJobStatus.FAILED, result.status());
    }

    ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(coordinator).failJob(eq(jobId), reason.capture());
    assertTrue(
        reason.getValue().startsWith("Every reindex worker on server " + SERVER_ID),
        reason.getValue());
    assertTrue(reason.getValue().contains("partition row has no entity type"), reason.getValue());
  }

  /**
   * The coordinator renews the job's lock and heartbeat until the run ends. A run that no server
   * moves any more, its workers gone or wedged, then looked alive to every orphan sweep for ever;
   * the renewal now stops once it has stalled, and starts again when the run moves.
   */
  @Test
  void aRunThatStopsMovingStopsRenewingItsLockUntilItMovesAgain() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJobDAO controlJobDAO = mock(SearchIndexJobDAO.class);
    SearchIndexPartitionDAO controlPartitionDAO = mock(SearchIndexPartitionDAO.class);
    AtomicLong processed = new AtomicLong(5);
    when(controlJobDAO.findById(jobId.toString())).thenReturn(jobRecord(jobId, "RUNNING"));
    when(controlPartitionDAO.getAggregatedStats(jobId.toString()))
        .thenAnswer(
            invocation ->
                new SearchIndexPartitionDAO.AggregatedStatsRecord(
                    10, processed.get(), processed.get(), 0, 2, 0, 0, 2, 0));
    when(coordinator.refreshReindexLock(jobId)).thenReturn(true);
    ((AtomicBoolean) getField("runHoldsLock")).set(true);
    setField("lockRefreshIntervalMs", 10L);
    setField("progressStallMs", 0L);

    try (AutoCloseable controlPlane =
        ReindexControlPlane.useForTesting(
            mock(SearchReindexLockDAO.class), controlJobDAO, controlPartitionDAO)) {
      Thread loop = startLoop("runLockRefreshLoop", new Class<?>[] {UUID.class}, jobId);
      try {
        verify(controlPartitionDAO, timeout(2_000).atLeast(5)).getAggregatedStats(jobId.toString());
        verify(coordinator, times(1)).refreshReindexLock(jobId);
        verify(controlJobDAO, times(1)).touchJob(eq(jobId.toString()), anyLong());

        processed.set(6);
        verify(coordinator, timeout(2_000).times(2)).refreshReindexLock(jobId);
      } finally {
        loop.interrupt();
        loop.join(2_000);
      }
    }
  }

  @Test
  void aPromotedEntityLeavesTheJobsStagedIndexMappingSoOtherServersStopWritingToIt()
      throws Exception {
    UUID jobId = UUID.randomUUID();
    ReindexContext stagedIndexContext = mock(ReindexContext.class);
    DefaultRecreateHandler defaultHandler = mock(DefaultRecreateHandler.class);
    when(stagedIndexContext.getStagedIndex("table")).thenReturn(Optional.of("table_rebuild_1"));
    when(defaultHandler.promoteEntityIndex(any(), eq(true))).thenReturn(true);
    setField("stagedIndexContext", stagedIndexContext);
    setField("indexPromotionHandler", defaultHandler);
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build());
    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build()));
    executor.updateStagedIndexMapping(Map.of("table", "table_rebuild_1", "user", "user_rebuild_1"));

    invokePrivate(
        "promoteEntityIndex", new Class<?>[] {String.class, boolean.class}, "table", true);
    executor.retireStagedIndex("table");

    verify(coordinator).updateStagedIndexMapping(jobId, Map.of("user", "user_rebuild_1"));
    verify(coordinator, times(2)).updateStagedIndexMapping(eq(jobId), any());
  }

  @Test
  void aJobWhoseRunOwnsTheLockIsLeftToExecuteToEnd() throws Exception {
    UUID jobId = UUID.randomUUID();
    setField(
        "currentJob", SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build());
    ((AtomicBoolean) getField("runHoldsLock")).set(true);

    executor.failIfNotStarted("Reindex setup failed before indexing started: boom");

    verify(jobDAO, never())
        .update(
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            any(),
            anyLong(),
            any());
    verify(coordinator, never()).releaseReindexLock(jobId);
  }

  @Test
  void markJobAsFailedDueToLostLockUsesZeroCountsWhenStatsMissing() throws Exception {
    UUID jobId = UUID.randomUUID();
    when(partitionDAO.getAggregatedStats(jobId.toString())).thenReturn(null);

    invokePrivate("markJobAsFailedDueToLostLock", new Class<?>[] {UUID.class}, jobId);

    verify(jobDAO)
        .update(
            eq(jobId.toString()),
            eq(IndexJobStatus.FAILED.name()),
            eq(0L),
            eq(0L),
            eq(0L),
            isNull(),
            isNull(),
            anyLong(),
            anyLong(),
            eq("Lost distributed lock - another server may have taken over or lock expired"));
    verify(partitionDAO).cancelPendingPartitions(jobId.toString());
  }

  @Test
  void markJobAsFailedDueToLostLockSwallowsDaoFailures() throws Exception {
    when(collectionDAO.searchIndexJobDAO())
        .thenThrow(new IllegalStateException("job dao unavailable"));

    invokePrivate("markJobAsFailedDueToLostLock", new Class<?>[] {UUID.class}, UUID.randomUUID());
  }

  @Test
  void markJobAsFailedSwallowsDaoFailures() throws Exception {
    when(collectionDAO.searchIndexJobDAO())
        .thenThrow(new IllegalStateException("job dao unavailable"));

    invokePrivate(
        "markJobAsFailed", new Class<?>[] {UUID.class, String.class}, UUID.randomUUID(), "failed");
  }

  @Test
  void executionResultComputesSuccessRateAndDuration() {
    DistributedSearchIndexExecutor.ExecutionResult result =
        new DistributedSearchIndexExecutor.ExecutionResult(
            IndexJobStatus.COMPLETED, 20, 15, 5, 100L, 145L);

    assertEquals(75.0, result.getSuccessRate());
    assertEquals(45L, result.getDurationMs());
  }

  @Test
  void interruptAndJoinHandlesNullAndInterruptedCaller() throws Exception {
    invokePrivate("interruptAndJoin", new Class<?>[] {Thread.class, String.class}, null, "missing");

    Thread worker =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    Thread.sleep(30_000);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                });

    Thread.currentThread().interrupt();
    invokePrivate(
        "interruptAndJoin", new Class<?>[] {Thread.class, String.class}, worker, "worker");
    assertTrue(Thread.currentThread().isInterrupted());
    Thread.interrupted();
    worker.join(1_000);
    assertFalse(worker.isAlive());
  }

  @Test
  void interruptAndJoinReturnsAfterTimeoutWhenThreadIgnoresInterrupt() throws Exception {
    AtomicReference<Throwable> workerFailure = new AtomicReference<>();
    AtomicReference<Boolean> keepRunning = new AtomicReference<>(true);
    Thread worker =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    while (Boolean.TRUE.equals(keepRunning.get())) {
                      try {
                        Thread.sleep(30_000);
                      } catch (InterruptedException ignored) {
                        // Keep the thread alive so the join timeout branch executes.
                      }
                    }
                  } catch (Throwable t) {
                    workerFailure.set(t);
                  }
                });

    long start = System.nanoTime();
    invokePrivate(
        "interruptAndJoin", new Class<?>[] {Thread.class, String.class}, worker, "stubborn");
    long elapsedMs = (System.nanoTime() - start) / 1_000_000;

    assertTrue(elapsedMs >= 4_500, "join should wait close to the timeout before returning");
    assertTrue(worker.isAlive());
    assertNull(workerFailure.get());

    keepRunning.set(false);
    worker.interrupt();
    worker.join(1_000);
    assertFalse(worker.isAlive());
  }

  @Test
  void awaitWorkersUnwindsWhenJobTerminalEvenIfWorkersNeverFinish() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob failed =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.FAILED).build();
    SearchIndexJob running =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build();
    setField("currentJob", running);
    setField("latchPollIntervalSeconds", 1L);
    when(coordinator.getJob(jobId)).thenReturn(Optional.of(failed));

    CountDownLatch neverDrains = new CountDownLatch(1);

    long start = System.nanoTime();
    invokePrivate(
        "awaitWorkers", new Class<?>[] {CountDownLatch.class, UUID.class}, neverDrains, jobId);
    long elapsedMs = (System.nanoTime() - start) / 1_000_000;

    assertTrue(elapsedMs < 30_000, "orchestrator must unwind, not hang, on a wedged worker");
    assertTrue(executor.isStopped(), "terminal detection must trigger stop()");
    verify(coordinator).requestStop(jobId);
  }

  @Test
  void awaitWorkersKeepsWaitingWhenJobStateUnreadableThenUnwindsOnCleanPoll() throws Exception {
    UUID jobId = UUID.randomUUID();
    SearchIndexJob running =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build();
    SearchIndexJob failed =
        SearchIndexJob.builder().id(jobId).status(IndexJobStatus.FAILED).build();
    setField("currentJob", running);
    setField("latchPollIntervalSeconds", 1L);

    when(coordinator.getJob(jobId))
        .thenThrow(new RuntimeException("transient db error"))
        .thenReturn(Optional.of(failed));

    CountDownLatch neverDrains = new CountDownLatch(1);

    invokePrivate(
        "awaitWorkers", new Class<?>[] {CountDownLatch.class, UUID.class}, neverDrains, jobId);

    assertTrue(
        executor.isStopped(), "a transient read error must not abort; later clean poll unwinds");
    verify(coordinator).requestStop(jobId);
  }

  @Test
  void isJobTerminalOrStoppingReflectsJobState() throws Exception {
    UUID jobId = UUID.randomUUID();

    when(coordinator.getJob(jobId)).thenReturn(Optional.empty());
    assertTrue(
        (boolean) invokePrivate("isJobTerminalOrStopping", new Class<?>[] {UUID.class}, jobId));

    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(SearchIndexJob.builder().id(jobId).status(IndexJobStatus.FAILED).build()));
    assertTrue(
        (boolean) invokePrivate("isJobTerminalOrStopping", new Class<?>[] {UUID.class}, jobId));

    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(
                SearchIndexJob.builder().id(jobId).status(IndexJobStatus.STOPPING).build()));
    assertTrue(
        (boolean) invokePrivate("isJobTerminalOrStopping", new Class<?>[] {UUID.class}, jobId));

    when(coordinator.getJob(jobId))
        .thenReturn(
            Optional.of(SearchIndexJob.builder().id(jobId).status(IndexJobStatus.RUNNING).build()));
    assertFalse(
        (boolean) invokePrivate("isJobTerminalOrStopping", new Class<?>[] {UUID.class}, jobId));

    when(coordinator.getJob(jobId)).thenThrow(new RuntimeException("transient db error"));
    assertFalse(
        (boolean) invokePrivate("isJobTerminalOrStopping", new Class<?>[] {UUID.class}, jobId),
        "an unreadable job state must be treated as non-terminal so the wait continues");
  }

  private SearchIndexPartition partition(UUID jobId, String entityType, PartitionStatus status) {
    return SearchIndexPartition.builder()
        .id(UUID.randomUUID())
        .jobId(jobId)
        .entityType(entityType)
        .partitionIndex(0)
        .rangeStart(0)
        .rangeEnd(10)
        .estimatedCount(10)
        .workUnits(10)
        .priority(50)
        .status(status)
        .cursor(0)
        .assignedServer(SERVER_ID)
        .build();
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

  @Test
  void recordTerminalMetricCountsPromotingAsCompletedNotFailed() throws Exception {
    ReindexingMetrics metrics = mock(ReindexingMetrics.class);
    Timer.Sample sample = mock(Timer.Sample.class);
    Class<?>[] sig = {ReindexingMetrics.class, Timer.Sample.class, IndexJobStatus.class};

    // PROMOTING is the drained hand-off state execute() ends on (the strategy promotes and flips it
    // terminal afterwards). It must record a COMPLETED run — pre-fix it fell through to
    // recordJobFailed, misreporting every successful distributed reindex as a failure.
    invokePrivate("recordTerminalMetric", sig, metrics, sample, IndexJobStatus.PROMOTING);
    verify(metrics).recordJobCompleted(sample);
    verify(metrics, never()).recordJobFailed(sample);

    invokePrivate("recordTerminalMetric", sig, metrics, sample, IndexJobStatus.FAILED);
    verify(metrics).recordJobFailed(sample);
  }

  private Object invokePrivate(String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    Method method =
        DistributedSearchIndexExecutor.class.getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    return method.invoke(executor, args);
  }

  private Object getField(String fieldName) throws Exception {
    Field field = DistributedSearchIndexExecutor.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    return field.get(executor);
  }

  private void setField(String fieldName, Object value) throws Exception {
    Field field = DistributedSearchIndexExecutor.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(executor, value);
  }

  private void runLoopUntilInterrupted(String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread loopThread =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    invokePrivate(methodName, parameterTypes, args);
                  } catch (Throwable t) {
                    failure.set(t);
                  }
                });

    Thread.sleep(100);
    loopThread.interrupt();
    loopThread.join(2_000);

    assertFalse(loopThread.isAlive());
    assertNull(failure.get());
  }

  @SuppressWarnings("unchecked")
  private void clearCoordinatedJobs() throws Exception {
    Field field = DistributedSearchIndexExecutor.class.getDeclaredField("COORDINATED_JOBS");
    field.setAccessible(true);
    ((Set<UUID>) field.get(null)).clear();
  }

  private ReindexLockRow emulateReindexLock() {
    ReindexLockRow lock = new ReindexLockRow();
    when(coordinator.tryAcquireReindexLock(any()))
        .thenAnswer(invocation -> lock.acquire(invocation.getArgument(0)));
    when(coordinator.transferReindexLock(any(), any()))
        .thenAnswer(
            invocation -> lock.transfer(invocation.getArgument(0), invocation.getArgument(1)));
    when(coordinator.refreshReindexLock(any()))
        .thenAnswer(invocation -> lock.renew(invocation.getArgument(0)));
    doAnswer(
            invocation -> {
              lock.release(invocation.getArgument(0));
              return null;
            })
        .when(coordinator)
        .releaseReindexLock(any());
    return lock;
  }

  /** In-memory stand-in for the search_reindex_lock row: which id holds the lock, if any. */
  private static final class ReindexLockRow {
    private UUID holder;

    synchronized boolean acquire(UUID id) {
      boolean acquired = holder == null;
      if (acquired) {
        holder = id;
      }
      return acquired;
    }

    synchronized boolean transfer(UUID from, UUID to) {
      boolean transferred = from.equals(holder);
      if (transferred) {
        holder = to;
      }
      return transferred;
    }

    synchronized boolean renew(UUID id) {
      return id.equals(holder);
    }

    synchronized void release(UUID id) {
      if (id.equals(holder)) {
        holder = null;
      }
    }

    synchronized UUID holder() {
      return holder;
    }
  }
}
