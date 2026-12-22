package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.LogStorageConfiguration;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.LogLevels;
import org.openmetadata.schema.metadataIngestion.MessagingServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.StorageServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.TestSuitePipeline;
import org.openmetadata.schema.security.client.OpenMetadataJWTClientConfig;
import org.openmetadata.schema.security.secrets.SecretsManagerConfiguration;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ClassificationLanguage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.sdk.exception.IngestionRunnerUnavailableException;
import org.openmetadata.sdk.exception.PipelineServiceClientException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.clients.pipeline.MeteredPipelineServiceClient;
import org.openmetadata.service.clients.pipeline.noop.NoopClient;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.logstorage.LogStorageInterface;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;
import org.openmetadata.service.util.RestUtil;
import org.slf4j.LoggerFactory;

class IngestionPipelineRepositoryTest {

  private static IngestionPipelineRepository repository;
  private static SecretsManager previousSecretsManager;

  @BeforeAll
  static void setup() {
    repository = mock(IngestionPipelineRepository.class);
    when(repository.hasScheduleChanged(
            org.mockito.ArgumentMatchers.any(IngestionPipeline.class),
            org.mockito.ArgumentMatchers.any(IngestionPipeline.class)))
        .thenCallRealMethod();
    when(repository.hasSourceConfigChanged(
            org.mockito.ArgumentMatchers.any(IngestionPipeline.class),
            org.mockito.ArgumentMatchers.any(IngestionPipeline.class)))
        .thenCallRealMethod();

    // createSecretsManager returns whatever manager an earlier test in this fork left behind;
    // clear it so these tests run against the DB manager they configure.
    previousSecretsManager = SecretsManagerFactory.getSecretsManager();
    SecretsManagerFactory.setSecretsManager(null);
    SecretsManagerConfiguration smConfig = new SecretsManagerConfiguration();
    smConfig.setSecretsManager(SecretsManagerProvider.DB);
    // createSecretsManager keeps whatever manager an earlier test in this JVM left behind.
    previousSecretsManager = SecretsManagerFactory.getSecretsManager();
    SecretsManagerFactory.setSecretsManager(null);
    SecretsManagerFactory.createSecretsManager(smConfig, "test");
  }

  @AfterAll
  static void restoreSecretsManager() {
    SecretsManagerFactory.setSecretsManager(previousSecretsManager);
  }

  @Test
  void deleteUndeployedPipelineDoesNotRequireRunner() {
    // Direct hard delete of an undeployed pipeline: the runner call is
    // ATTEMPTED (a failed first-deploy can still have left files on the
    // runner) but a resulting IngestionRunnerUnavailableException is
    // swallowed rather than thrown — the pipeline may be metadata-only and
    // never have touched Airflow, so requiring a live runner just to
    // hard-delete it would leave it stuck. Returns false because no cleanup
    // was actually "skipped" from a completed deploy — the caller's intent
    // was metadata-only.
    IngestionPipeline pipeline = createBasicPipeline().withDeployed(false);
    IngestionPipelineRepository cleanupRepository =
        repositoryWithClient(unavailableRunnerClient(pipeline));

    assertFalse(cleanupRepository.deleteDeployedPipeline(pipeline, false));
  }

  @Test
  void deleteDeployedPipelineReportsSkippedCleanupForUnavailableRunner() {
    IngestionPipeline pipeline = createBasicPipeline();
    IngestionPipelineRepository cleanupRepository =
        repositoryWithClient(unavailableRunnerClient(pipeline));

    boolean wasRunnerCleanupSkipped = cleanupRepository.deleteDeployedPipeline(pipeline, true);

    assertTrue(wasRunnerCleanupSkipped);
  }

  @Test
  void deleteDeployedPipelinePreservesUnavailableRunnerFailureByDefault() {
    IngestionPipeline pipeline = createBasicPipeline();
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionRunnerUnavailableException unavailable =
        new IngestionRunnerUnavailableException("runner unavailable");
    doThrow(unavailable).when(pipelineServiceClient).deletePipeline(pipeline);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    IngestionRunnerUnavailableException actual =
        assertThrows(
            IngestionRunnerUnavailableException.class,
            () -> cleanupRepository.deleteDeployedPipeline(pipeline, false));

    assertEquals(unavailable, actual);
  }

  @Test
  void deleteDeployedPipelineDoesNotSuppressOtherPipelineFailures() {
    IngestionPipeline pipeline = createBasicPipeline();
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    PipelineServiceClientException deploymentFailure =
        new PipelineServiceClientException("runner rejected deletion");
    doThrow(deploymentFailure).when(pipelineServiceClient).deletePipeline(pipeline);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    PipelineServiceClientException actual =
        assertThrows(
            PipelineServiceClientException.class,
            () -> cleanupRepository.deleteDeployedPipeline(pipeline, true));

    assertEquals(deploymentFailure, actual);
  }

  @Test
  void deleteDeployedPipelineReportsCompletedCleanup() {
    IngestionPipeline pipeline = createBasicPipeline();
    IngestionPipelineRepository cleanupRepository =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));

    boolean wasRunnerCleanupSkipped = cleanupRepository.deleteDeployedPipeline(pipeline, true);

    assertFalse(wasRunnerCleanupSkipped);
  }

  /**
   * {@code postDelete} reaches the runner only for a cascade's descendants: a direct hard delete
   * already went to the runner in {@code preDelete}, and a soft delete never does.
   */
  @Test
  void postDeleteLeavesTheDeployedPipelineAloneOnSoftDelete() {
    IngestionPipeline pipeline = createBasicPipeline();
    PipelineServiceClientInterface pipelineServiceClient = unavailableRunnerClient(pipeline);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    try (MockedStatic<EntityRepository> cascade = insideHardDeleteCascade()) {
      assertDoesNotThrow(() -> cleanupRepository.postDelete(pipeline, false));
    }

    verify(pipelineServiceClient, never()).deletePipeline(pipeline);
  }

  @Test
  void postDeleteTearsDownACascadeDescendantAndToleratesTheRunnerBeingDown() {
    IngestionPipeline pipeline = createBasicPipeline();
    PipelineServiceClientInterface pipelineServiceClient = unavailableRunnerClient(pipeline);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    try (MockedStatic<EntityRepository> cascade = insideHardDeleteCascade()) {
      assertDoesNotThrow(
          () -> cleanupRepository.postDelete(pipeline, true),
          "A down runner must not abort the service or test suite delete that reached this pipeline");
    }

    verify(pipelineServiceClient, times(1)).deletePipeline(pipeline);
  }

  @Test
  void postDeleteOfADirectHardDeleteLeavesTheRunnerToPreDelete() {
    IngestionPipeline pipeline = createBasicPipeline();
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    cleanupRepository.postDelete(pipeline, true);

    verify(pipelineServiceClient, never()).deletePipeline(pipeline);
  }

  @Test
  void preDeleteLeavesTheRunnerAloneOnSoftDeleteAndInsideACascade() {
    IngestionPipeline pipeline = createBasicPipeline();
    PipelineServiceClientInterface pipelineServiceClient = unavailableRunnerClient(pipeline);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    cleanupRepository.preDelete(pipeline, "admin", false);
    try (MockedStatic<EntityRepository> cascade = insideHardDeleteCascade()) {
      cleanupRepository.preDelete(pipeline, "admin", true);
    }

    verify(pipelineServiceClient, never()).deletePipeline(pipeline);
  }

  private static MockedStatic<EntityRepository> insideHardDeleteCascade() {
    MockedStatic<EntityRepository> cascade =
        Mockito.mockStatic(EntityRepository.class, Mockito.CALLS_REAL_METHODS);
    cascade.when(EntityRepository::isInHardDeleteCascade).thenReturn(true);
    return cascade;
  }

  @Test
  void aDirectHardDeleteWithTheRunnerDownFailsBeforeThePipelineIsRemoved() {
    IngestionPipeline pipeline = createBasicPipeline().withId(UUID.randomUUID());
    IngestionPipelineRepository cleanupRepository =
        repositoryWithClient(unavailableRunnerClient(pipeline));

    assertThrows(
        IngestionRunnerUnavailableException.class,
        () -> cleanupRepository.preDelete(pipeline, "admin", true),
        "The runner goes first so that a failure keeps the pipeline and its delete can be retried");
  }

  @Test
  void aDirectHardDeleteReachesTheRunnerOnce() {
    IngestionPipeline pipeline = createBasicPipeline().withId(UUID.randomUUID());
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);

    cleanupRepository.preDelete(pipeline, "admin", true);
    cleanupRepository.postDelete(pipeline, true);

    verify(pipelineServiceClient, times(1)).deletePipeline(pipeline);
  }

  @Test
  void aForceDeleteWithTheRunnerDownStillDeletesAndReportsTheSkippedCleanup() {
    IngestionPipeline pipeline = createBasicPipeline().withId(UUID.randomUUID());
    PipelineServiceClientInterface pipelineServiceClient = unavailableRunnerClient(pipeline);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);
    doAnswer(
            invocation -> {
              cleanupRepository.preDelete(pipeline, "admin", true);
              return new RestUtil.DeleteResponse<>(pipeline, EventType.ENTITY_DELETED);
            })
        .when(cleanupRepository)
        .deleteInternal(anyString(), any(UUID.class), anyBoolean(), anyBoolean());
    doNothing().when(cleanupRepository).deleteFromSearch(pipeline, true);

    IngestionPipelineRepository.ForcedDeleteResult result =
        cleanupRepository.forceDelete("admin", pipeline.getId());

    assertTrue(result.wasRunnerCleanupSkipped());
    verify(pipelineServiceClient, times(1)).deletePipeline(pipeline);
  }

  @Test
  void aForceDeleteToleratesTheRunnerOnlyForThePipelineItTargets() {
    IngestionPipeline target = createBasicPipeline().withId(UUID.randomUUID());
    IngestionPipeline other = createBasicPipeline().withId(UUID.randomUUID());
    PipelineServiceClientInterface pipelineServiceClient = unavailableRunnerClient(other);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);
    doAnswer(
            invocation -> {
              assertThrows(
                  IngestionRunnerUnavailableException.class,
                  () -> cleanupRepository.preDelete(other, "admin", true));
              return new RestUtil.DeleteResponse<>(target, EventType.ENTITY_DELETED);
            })
        .when(cleanupRepository)
        .deleteInternal(anyString(), any(UUID.class), anyBoolean(), anyBoolean());
    doNothing().when(cleanupRepository).deleteFromSearch(target, true);

    assertFalse(cleanupRepository.forceDelete("admin", target.getId()).wasRunnerCleanupSkipped());
  }

  @Test
  void softDeleteAndRestorePauseAndResumeTheScheduleButKeepTheStoredFlag() {
    final IngestionPipeline pipeline = createBasicPipeline().withEnabled(true).withDeployed(true);
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final ArgumentCaptor<IngestionPipeline> sent = ArgumentCaptor.forClass(IngestionPipeline.class);

    scheduleRepository.setScheduleRunning(pipeline, false);
    scheduleRepository.setScheduleRunning(pipeline, true);

    verify(runner, times(2)).toggleIngestion(sent.capture());
    assertTrue(sent.getAllValues().get(0).getEnabled(), "an enabled copy is what pauses");
    assertFalse(sent.getAllValues().get(1).getEnabled(), "a disabled copy is what resumes");
    assertTrue(pipeline.getEnabled(), "the stored flag still says the user wants it running");
  }

  @Test
  void aSoftDeleteHandsTheRunnerThePipelineWithItsService() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final IngestionPipeline pipeline = pausablePipeline(true);
    stubLoadWithService(scheduleRepository, pipeline);

    scheduleRepository.softDeleteAdditionalChildren(pipeline.getId(), "admin");

    final ArgumentCaptor<IngestionPipeline> sent = ArgumentCaptor.forClass(IngestionPipeline.class);
    verify(runner).toggleIngestion(sent.capture());
    assertNotNull(sent.getValue().getService(), "Argo names the schedule after the service");
  }

  @Test
  void aRestoreHandsTheRunnerThePipelineWithItsService() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final IngestionPipeline pipeline = pausablePipeline(false);
    stubLoadWithService(scheduleRepository, pipeline);

    scheduleRepository.postRestore(new IngestionPipeline().withId(pipeline.getId()));

    final ArgumentCaptor<IngestionPipeline> sent = ArgumentCaptor.forClass(IngestionPipeline.class);
    verify(runner).toggleIngestion(sent.capture());
    assertNotNull(sent.getValue().getService(), "Argo names the schedule after the service");
    assertFalse(sent.getValue().getEnabled(), "a disabled copy is what resumes");
  }

  @Test
  void onlyADeployedEnabledPipelineIsPausedAndARunnerFailureNeverFailsTheDelete() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);

    scheduleRepository.setScheduleRunning(
        createBasicPipeline().withEnabled(false).withDeployed(true), false);
    scheduleRepository.setScheduleRunning(
        createBasicPipeline().withEnabled(true).withDeployed(false), false);
    verify(runner, never()).toggleIngestion(any());

    final IngestionPipeline deployed = createBasicPipeline().withEnabled(true).withDeployed(true);
    doThrow(new IngestionRunnerUnavailableException("runner unavailable"))
        .when(runner)
        .toggleIngestion(any());
    assertDoesNotThrow(() -> scheduleRepository.setScheduleRunning(deployed, false));
  }

  @Test
  void aPauseThatLandsAfterARestoreLeavesTheScheduleRunning() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final IngestionPipeline restored =
        createBasicPipeline()
            .withId(UUID.randomUUID())
            .withEnabled(true)
            .withDeployed(true)
            .withDeleted(false);
    doReturn(restored)
        .when(scheduleRepository)
        .get(isNull(), eq(restored.getId()), any(Fields.class), any(Include.class), anyBoolean());

    scheduleRepository.syncSchedule(restored.getId(), false);

    verify(runner, never()).toggleIngestion(any());
  }

  @Test
  void aPauseThatReachesTheRunnerAfterARestoreHasResumedIsUndone() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, true);
    final UUID id = stored.get().getId();
    final AtomicBoolean scheduleRunning = new AtomicBoolean(true);
    final Runnable restore =
        () -> {
          stored.set(JsonUtils.deepCopy(stored.get(), IngestionPipeline.class).withDeleted(false));
          scheduleRepository.syncSchedule(id, true);
        };
    stubStatefulRunner(runner, scheduleRunning, restore);

    scheduleRepository.syncSchedule(id, false);

    assertTrue(scheduleRunning.get(), "the restored pipeline's schedule ends up running");
  }

  @Test
  void aPipelineFlippedDuringEveryCallStopsAfterTheLastPass() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, true);
    doAnswer(
            invocation -> {
              final IngestionPipeline current = stored.get();
              stored.set(
                  JsonUtils.deepCopy(current, IngestionPipeline.class)
                      .withDeleted(!Boolean.TRUE.equals(current.getDeleted())));
              return new PipelineServiceClientResponse().withCode(500);
            })
        .when(runner)
        .toggleIngestion(any());

    scheduleRepository.syncSchedule(stored.get().getId(), false);

    verify(runner, times(IngestionPipelineRepository.MAX_SCHEDULE_PASSES)).toggleIngestion(any());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("schedulesBeforeDelete")
  void aRestoreResumesOnlyAScheduleTheDeletePaused(
      final String scheduleBeforeDelete,
      final boolean runningBefore,
      final boolean runnerReportsState,
      final boolean runningAfterRestore) {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, false);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(runningBefore);
    stubRunnerReportingState(runner, scheduleRunning, runnerReportsState);

    softDeleteThenRestore(scheduleRepository, stored, 1);

    assertEquals(runningAfterRestore, scheduleRunning.get(), scheduleBeforeDelete);
  }

  static Stream<Arguments> schedulesBeforeDelete() {
    return Stream.of(
        Arguments.of("a running schedule is resumed", true, true, true),
        Arguments.of("a DAG created paused or paused by hand stays paused", false, true, false),
        Arguments.of("a runner that cannot tell resumes it, as before", false, false, true));
  }

  @Test
  void aCascadeRepeatOfThePauseKeepsWhatTheFirstPauseFound() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, false);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(true);
    stubRunnerReportingState(runner, scheduleRunning, true);

    softDeleteThenRestore(scheduleRepository, stored, 2);

    assertTrue(scheduleRunning.get(), "the repeat found it paused by the first pause, not before");
  }

  @Test
  void aRepeatOfTheRestoreKeepsAScheduleThatWasPausedBefore() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, false);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(false);
    stubRunnerReportingState(runner, scheduleRunning, true);

    softDeleteThenRestore(scheduleRepository, stored, 1, 2);

    assertFalse(
        scheduleRunning.get(), "a cascade restore runs the hook again; it must stay paused");
  }

  @Test
  void aFirstPauseThatFailedButWasAppliedStillCountsAsTheFirst() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, false);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(true);
    stubRunnerReportingState(runner, scheduleRunning, true, 500);

    softDeleteThenRestore(scheduleRepository, stored, 2);

    assertTrue(scheduleRunning.get(), "the timed-out first pause, not the repeat, decides");
  }

  @Test
  void aRepeatPauseThatFindsTheScheduleRunningRecordsRunning() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, true);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(false);
    stubRunnerReportingState(runner, scheduleRunning, true);
    final UUID id = stored.get().getId();
    scheduleRepository.syncSchedule(id, false);
    // A slow resume from the previous restore lands after this delete's first pause.
    scheduleRunning.set(true);
    scheduleRepository.syncSchedule(id, false);
    stored.set(JsonUtils.deepCopy(stored.get(), IngestionPipeline.class).withDeleted(false));

    scheduleRepository.syncSchedule(id, true);

    assertTrue(scheduleRunning.get(), "a pause that found it running outranks the first's paused");
  }

  @Test
  void theFirstPauseLandingLastDoesNotHideAConcurrentPauseThatFoundItRunning() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, true);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(true);
    final UUID id = stored.get().getId();
    // While the first pause is at the runner, a cascade's pause of the same delete lands first.
    stubStatefulRunnerReportingState(
        runner, scheduleRunning, () -> scheduleRepository.syncSchedule(id, false));
    scheduleRepository.syncSchedule(id, false);
    stored.set(JsonUtils.deepCopy(stored.get(), IngestionPipeline.class).withDeleted(false));

    scheduleRepository.syncSchedule(id, true);

    assertTrue(scheduleRunning.get(), "the cascade found it running, so the restore resumes it");
  }

  /** Like {@link #stubRunnerReportingState}, running {@code whileFirstPauseIsInFlight} first. */
  private static void stubStatefulRunnerReportingState(
      final PipelineServiceClientInterface runner,
      final AtomicBoolean scheduleRunning,
      final Runnable whileFirstPauseIsInFlight) {
    final AtomicBoolean firstCall = new AtomicBoolean(true);
    doAnswer(
            invocation -> {
              if (firstCall.getAndSet(false)) {
                whileFirstPauseIsInFlight.run();
              }
              final boolean wasRunning = scheduleRunning.get();
              scheduleRunning.set(
                  !Boolean.TRUE.equals(invocation.<IngestionPipeline>getArgument(0).getEnabled()));
              return new PipelineServiceClientResponse().withCode(200).withWasRunning(wasRunning);
            })
        .when(runner)
        .toggleIngestion(any());
  }

  @Test
  void aLaterDeleteReplacesWhatAnEarlierOneFound() {
    final PipelineServiceClientInterface runner = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(runner);
    final AtomicReference<IngestionPipeline> stored = storedPipeline(scheduleRepository, false);
    final AtomicBoolean scheduleRunning = new AtomicBoolean(false);
    stubRunnerReportingState(runner, scheduleRunning, true);
    softDeleteThenRestore(scheduleRepository, stored, 1);
    scheduleRunning.set(true);

    softDeleteThenRestore(scheduleRepository, stored, 1);

    assertTrue(scheduleRunning.get(), "resumed by hand after the first restore, so it runs again");
  }

  /** Soft deletes the stored pipeline, pausing it {@code pauses} times as a cascade can, then restores it. */
  private static void softDeleteThenRestore(
      final IngestionPipelineRepository repository,
      final AtomicReference<IngestionPipeline> stored,
      final int pauses) {
    softDeleteThenRestore(repository, stored, pauses, 1);
  }

  /**
   * Soft deletes the stored pipeline (a new version, as every delete writes), pausing it {@code
   * pauses} times as a cascade can, then restores it {@code restores} times.
   */
  private static void softDeleteThenRestore(
      final IngestionPipelineRepository repository,
      final AtomicReference<IngestionPipeline> stored,
      final int pauses,
      final int restores) {
    final UUID id = stored.get().getId();
    final IngestionPipeline live = stored.get();
    stored.set(
        JsonUtils.deepCopy(live, IngestionPipeline.class)
            .withDeleted(true)
            .withVersion(live.getVersion() + 0.1));
    IntStream.range(0, pauses).forEach(pause -> repository.syncSchedule(id, false));
    stored.set(JsonUtils.deepCopy(stored.get(), IngestionPipeline.class).withDeleted(false));
    IntStream.range(0, restores).forEach(restore -> repository.syncSchedule(id, true));
  }

  private static void stubRunnerReportingState(
      final PipelineServiceClientInterface runner,
      final AtomicBoolean scheduleRunning,
      final boolean reportsState) {
    stubRunnerReportingState(runner, scheduleRunning, reportsState, 200);
  }

  /**
   * A runner holding one schedule, set from the flag it is given, that reports the state it found
   * only when {@code reportsState} (an older Airflow plugin does not). Its first reply carries
   * {@code firstReplyCode}, so a call can fail as a timeout does after the change was applied.
   */
  private static void stubRunnerReportingState(
      final PipelineServiceClientInterface runner,
      final AtomicBoolean scheduleRunning,
      final boolean reportsState,
      final int firstReplyCode) {
    final AtomicBoolean firstCall = new AtomicBoolean(true);
    doAnswer(
            invocation -> {
              final boolean wasRunning = scheduleRunning.get();
              scheduleRunning.set(
                  !Boolean.TRUE.equals(invocation.<IngestionPipeline>getArgument(0).getEnabled()));
              return new PipelineServiceClientResponse()
                  .withCode(firstCall.getAndSet(false) ? firstReplyCode : 200)
                  .withWasRunning(reportsState ? wasRunning : null);
            })
        .when(runner)
        .toggleIngestion(any());
  }

  /** A deployed pipeline the user has enabled, so the schedule is paused and resumed. */
  private static IngestionPipeline pausablePipeline(final boolean deleted) {
    return createBasicPipeline()
        .withId(UUID.randomUUID())
        .withEnabled(true)
        .withDeployed(true)
        .withDeleted(deleted)
        .withVersion(0.1);
  }

  /** Stubs the load the schedule sync makes, answering only one that asks for the service. */
  private static void stubLoadWithService(
      final IngestionPipelineRepository repository, final IngestionPipeline pipeline) {
    doReturn(pipeline)
        .when(repository)
        .get(
            isNull(),
            eq(pipeline.getId()),
            argThat((Fields fields) -> fields.contains(Entity.FIELD_SERVICE)),
            any(Include.class),
            anyBoolean());
  }

  /** Keeps the pipeline the repository loads, so a test can change it between two loads. */
  private static AtomicReference<IngestionPipeline> storedPipeline(
      final IngestionPipelineRepository repository, final boolean deleted) {
    final AtomicReference<IngestionPipeline> stored =
        new AtomicReference<>(pausablePipeline(deleted));
    doAnswer(invocation -> JsonUtils.deepCopy(stored.get(), IngestionPipeline.class))
        .when(repository)
        .get(
            isNull(),
            eq(stored.get().getId()),
            any(Fields.class),
            any(Include.class),
            anyBoolean());
    return stored;
  }

  /**
   * A runner that sets the schedule from the flag it is given, as every runner does, and runs
   * {@code whileFirstPauseIsInFlight} before its first pause takes effect.
   */
  private static void stubStatefulRunner(
      final PipelineServiceClientInterface runner,
      final AtomicBoolean scheduleRunning,
      final Runnable whileFirstPauseIsInFlight) {
    final AtomicBoolean firstPause = new AtomicBoolean(true);
    doAnswer(
            invocation -> {
              final boolean resume =
                  !Boolean.TRUE.equals(invocation.<IngestionPipeline>getArgument(0).getEnabled());
              if (!resume && firstPause.getAndSet(false)) {
                whileFirstPauseIsInFlight.run();
              }
              scheduleRunning.set(resume);
              return new PipelineServiceClientResponse().withCode(200);
            })
        .when(runner)
        .toggleIngestion(any());
  }

  @Test
  void aNoopRunnerBehindTheMeteredClientIsNeverCalled() {
    final NoopClient noRunner = mock(NoopClient.class);
    final IngestionPipelineRepository scheduleRepository =
        repositoryWithClient(new MeteredPipelineServiceClient(noRunner));

    scheduleRepository.setScheduleRunning(
        createBasicPipeline().withEnabled(true).withDeployed(true), false);

    verify(noRunner, never()).toggleIngestion(any());
  }

  @Test
  void aServerWithoutARunnerNeverTriesToPause() {
    final NoopClient noRunner = mock(NoopClient.class);
    final IngestionPipelineRepository scheduleRepository = repositoryWithClient(noRunner);

    scheduleRepository.setScheduleRunning(
        createBasicPipeline().withEnabled(true).withDeployed(true), false);

    verify(noRunner, never()).toggleIngestion(any());
  }

  @Test
  void aNamesakeOfADeployedPipelineIsNeverPaused() {
    final PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    final IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);

    namesakeRepository.setScheduleRunning(
        namesakeOfTheDeployedPipeline().withEnabled(true).withDeployed(true), false);

    verify(airflow, never()).toggleIngestion(any());
  }

  private PipelineServiceClientInterface unavailableRunnerClient(IngestionPipeline pipeline) {
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    doThrow(new IngestionRunnerUnavailableException("runner unavailable"))
        .when(pipelineServiceClient)
        .deletePipeline(pipeline);
    return pipelineServiceClient;
  }

  private IngestionPipelineRepository repositoryWithClient(
      PipelineServiceClientInterface pipelineServiceClient) {
    IngestionPipelineRepository cleanupRepository =
        mock(IngestionPipelineRepository.class, Mockito.CALLS_REAL_METHODS);
    cleanupRepository.setPipelineServiceClient(pipelineServiceClient);
    keepScheduleBeforeDeleteInMemory(cleanupRepository);
    return cleanupRepository;
  }

  /** Keeps what each delete's pause found in a map, standing in for the entity extension rows. */
  private static void keepScheduleBeforeDeleteInMemory(
      final IngestionPipelineRepository repository) {
    final TreeMap<Double, IngestionPipelineRepository.ScheduleState> byDelete = new TreeMap<>();
    doAnswer(
            invocation -> {
              final Double version = invocation.getArgument(1);
              final boolean reserved =
                  byDelete.ceilingKey(version) == null
                      && byDelete.putIfAbsent(
                              version, IngestionPipelineRepository.ScheduleState.UNKNOWN)
                          == null;
              if (reserved) {
                byDelete.headMap(version).clear();
              }
              return reserved;
            })
        .when(repository)
        .reserveScheduleBeforeDelete(any(), anyDouble());
    doAnswer(invocation -> byDelete.put(invocation.getArgument(1), invocation.getArgument(2)))
        .when(repository)
        .recordScheduleBeforeDelete(any(), anyDouble(), any());
    doAnswer(
            invocation ->
                Optional.ofNullable(byDelete.lastEntry()).map(Map.Entry::getValue).orElse(null))
        .when(repository)
        .latestScheduleBeforeDelete(any());
    doAnswer(
            invocation ->
                byDelete.replace(
                    invocation.getArgument(1),
                    IngestionPipelineRepository.ScheduleState.UNKNOWN,
                    IngestionPipelineRepository.ScheduleState.PAUSED))
        .when(repository)
        .recordPausedIfUnknown(any(), anyDouble());
  }

  private static final String DEPLOYED_PIPELINE_FQN = "warehouse.Warehouse Metadata";

  /** A pipeline of another service, named so Airflow would send it to the deployed one's DAG. */
  private static IngestionPipeline namesakeOfTheDeployedPipeline() {
    return pipelineWithConfig(new HashMap<>(Map.of("type", "DatabaseMetadata")))
        .withId(UUID.randomUUID())
        .withName("warehouse_metadata")
        .withFullyQualifiedName("shop.public.scratch.testSuite.warehouse_metadata");
  }

  private static PipelineServiceClientInterface runnerAddressingPipelinesByName(boolean byName) {
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    when(pipelineServiceClient.addressesPipelinesByName()).thenReturn(byName);
    return pipelineServiceClient;
  }

  private IngestionPipelineRepository repositoryWithDeployedPipeline(
      PipelineServiceClientInterface pipelineServiceClient) {
    IngestionPipelineRepository namesakeRepository = repositoryWithClient(pipelineServiceClient);
    EntityReference deployed =
        new EntityReference()
            .withName("Warehouse Metadata")
            .withFullyQualifiedName(DEPLOYED_PIPELINE_FQN);
    doReturn(List.of(deployed))
        .when(namesakeRepository)
        .listOtherDeployedPipelines(any(IngestionPipeline.class));
    return namesakeRepository;
  }

  @Test
  void deployOfANamesakeOfADeployedPipelineNeverReachesTheRunner() {
    PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                namesakeRepository.deployIngestionPipeline(
                    namesakeOfTheDeployedPipeline(), mock(ServiceEntityInterface.class)));

    assertTrue(exception.getMessage().contains("'" + DEPLOYED_PIPELINE_FQN + "'"));
    verify(airflow, never()).deployPipeline(any(), any());
  }

  @Test
  void runOfANamesakeOfADeployedPipelineNeverReachesTheRunner() {
    PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);

    assertThrows(
        BadRequestException.class,
        () ->
            namesakeRepository.runIngestionPipeline(
                null,
                namesakeOfTheDeployedPipeline(),
                mock(ServiceEntityInterface.class),
                RunOptions.NONE));

    verify(airflow, never()).runPipelineWithOptions(any(), any(), any());
  }

  @Test
  void hardDeleteOfANamesakeLeavesTheDeployedPipelineOnTheRunner() {
    PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);

    boolean wasRunnerCleanupSkipped =
        namesakeRepository.deleteDeployedPipeline(namesakeOfTheDeployedPipeline(), false);

    assertFalse(wasRunnerCleanupSkipped);
    verify(airflow, never()).deletePipeline(any());
  }

  @Test
  void hardDeleteOfADeployedNamesakeRedeploysTheSurvivorOverTheSharedDag() {
    PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);
    IngestionPipeline survivor =
        namesakeOfTheDeployedPipeline().withFullyQualifiedName(DEPLOYED_PIPELINE_FQN);
    doReturn(survivor)
        .when(namesakeRepository)
        .findByNameOrNull(DEPLOYED_PIPELINE_FQN, Include.NON_DELETED);
    doNothing().when(namesakeRepository).deployPipelineBeforeUpdate(survivor);

    IngestionPipeline deleted =
        namesakeOfTheDeployedPipeline()
            .withDeployed(true)
            .withService(new EntityReference().withName("shop"));

    namesakeRepository.preDelete(deleted, "admin", true);
    verify(namesakeRepository, never()).deployPipelineBeforeUpdate(survivor);
    namesakeRepository.postDelete(deleted, true);

    verify(namesakeRepository).deployPipelineBeforeUpdate(survivor);
    verify(airflow, never()).deletePipeline(any());
  }

  @Test
  void hardDeleteOfADeployedNamesakeSurvivesAFailedRedeploy() {
    PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);
    IngestionPipeline survivor =
        namesakeOfTheDeployedPipeline().withFullyQualifiedName(DEPLOYED_PIPELINE_FQN);
    doReturn(survivor)
        .when(namesakeRepository)
        .findByNameOrNull(DEPLOYED_PIPELINE_FQN, Include.NON_DELETED);
    doThrow(new IngestionRunnerUnavailableException("runner unavailable"))
        .when(namesakeRepository)
        .deployPipelineBeforeUpdate(survivor);

    IngestionPipeline deleted = namesakeOfTheDeployedPipeline().withDeployed(true);

    assertDoesNotThrow(() -> namesakeRepository.postDelete(deleted, true));
  }

  @Test
  void aDirectHardDeleteGivesTheRunnerThePipelineWithItsService() {
    IngestionPipeline pipeline = createBasicPipeline().withId(UUID.randomUUID()).withService(null);
    EntityReference service = new EntityReference().withId(UUID.randomUUID()).withName("svc");
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository cleanupRepository = repositoryWithClient(pipelineServiceClient);
    doReturn(service).when(cleanupRepository).getContainer(pipeline.getId());

    cleanupRepository.preDelete(pipeline, "admin", true);

    verify(pipelineServiceClient).deletePipeline(argThat(p -> service.equals(p.getService())));
  }

  @Test
  void deployOfANamesakeReachesARunnerThatTellsPipelinesApart() {
    PipelineServiceClientInterface argo = runnerAddressingPipelinesByName(false);
    when(argo.deployPipeline(any(IngestionPipeline.class), any(ServiceEntityInterface.class)))
        .thenReturn(new PipelineServiceClientResponse().withCode(200));
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(argo);

    PipelineServiceClientResponse response =
        namesakeRepository.deployIngestionPipeline(
            namesakeOfTheDeployedPipeline(), mock(ServiceEntityInterface.class));

    assertEquals(200, response.getCode());
  }

  @Test
  void deployOfAnotherNameReachesARunnerThatAddressesPipelinesByName() {
    PipelineServiceClientInterface airflow = runnerAddressingPipelinesByName(true);
    when(airflow.deployPipeline(any(IngestionPipeline.class), any(ServiceEntityInterface.class)))
        .thenReturn(new PipelineServiceClientResponse().withCode(200));
    IngestionPipelineRepository namesakeRepository = repositoryWithDeployedPipeline(airflow);
    IngestionPipeline otherName = namesakeOfTheDeployedPipeline().withName("warehouse_metadata2");

    PipelineServiceClientResponse response =
        namesakeRepository.deployIngestionPipeline(otherName, mock(ServiceEntityInterface.class));

    assertEquals(200, response.getCode());
  }

  @ParameterizedTest(name = "{0} / {1}")
  @MethodSource("namesARunnerCouldConfuse")
  void runnerNamesMatchWhenARunnerCouldConfuseTheNames(String name, String namesake) {
    assertFalse(
        Collections.disjoint(
            IngestionPipelineRepository.runnerNames(name),
            IngestionPipelineRepository.runnerNames(namesake)));
  }

  private static Stream<Arguments> namesARunnerCouldConfuse() {
    return Stream.of(
        Arguments.of("warehouse_metadata", "Warehouse Metadata"),
        Arguments.of("metadata-ingestion", "metadata_ingestion"),
        Arguments.of("Metadata.Ingestion", "metadata ingestion"),
        Arguments.of("_metadata_", "metadata"),
        Arguments.of("\u0130x", "i-x"),
        Arguments.of("\u212Aafka", "kafka"));
  }

  @ParameterizedTest(name = "{0} / {1}")
  @MethodSource("namesNoRunnerConfuses")
  void runnerNamesDifferWhenNoRunnerCouldConfuseTheNames(String name, String other) {
    assertTrue(
        Collections.disjoint(
            IngestionPipelineRepository.runnerNames(name),
            IngestionPipelineRepository.runnerNames(other)));
  }

  private static Stream<Arguments> namesNoRunnerConfuses() {
    return Stream.of(
        Arguments.of("metadata", "metadata2"),
        Arguments.of("ab", "a_b"),
        Arguments.of("snowflake_metadata_Ab12", "snowflake_metadata_Cd34"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("logStorageSettings")
  void deployFollowsTheServerLogStorageSetting(
      String scenario, LogStorageConfiguration logStorage, boolean stored, boolean expected) {
    IngestionPipeline pipeline =
        pipelineWithConfig(new HashMap<>(Map.of("type", "DatabaseMetadata")))
            .withEnableStreamableLogs(stored);
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);
    deploymentRepository.setLogStorage(mock(LogStorageInterface.class));
    deploymentRepository.setLogStorageConfiguration(logStorage);

    deploymentRepository.deployIngestionPipeline(pipeline, mock(ServiceEntityInterface.class));

    assertEquals(expected, pipeline.getEnableStreamableLogs(), scenario);
    verify(pipelineServiceClient).deployPipeline(any(), any());
  }

  private static Stream<Arguments> logStorageSettings() {
    LogStorageConfiguration s3 =
        new LogStorageConfiguration()
            .withType(LogStorageConfiguration.Type.S_3)
            .withBucketName("logs");
    LogStorageConfiguration s3NoBucket =
        new LogStorageConfiguration().withType(LogStorageConfiguration.Type.S_3);
    LogStorageConfiguration defaultStorage =
        new LogStorageConfiguration().withType(LogStorageConfiguration.Type.DEFAULT);
    return Stream.of(
        Arguments.of("S3 turns it on", s3, false, true),
        Arguments.of("S3 keeps it on", s3, true, true),
        Arguments.of("S3 without a bucket leaves it off", s3NoBucket, false, false),
        Arguments.of("default storage leaves it off", defaultStorage, false, false),
        Arguments.of("default storage keeps a pipeline's own value", defaultStorage, true, true));
  }

  @Test
  void deployWithoutLogStorageConfigurationKeepsThePipelinesOwnValue() {
    IngestionPipeline pipeline =
        pipelineWithConfig(new HashMap<>(Map.of("type", "DatabaseMetadata")))
            .withEnableStreamableLogs(true);
    IngestionPipelineRepository deploymentRepository =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));

    deploymentRepository.deployIngestionPipeline(pipeline, mock(ServiceEntityInterface.class));

    assertTrue(pipeline.getEnableStreamableLogs());
  }

  private static final String RUN_ID = "11111111-1111-1111-1111-111111111111";

  @ParameterizedTest(name = "{0}")
  @MethodSource("runsAndWhereTheirLogsAre")
  void runLogsAreReadFromWhereTheRunWroteThem(
      String scenario,
      LogStorageConfiguration.Type storageType,
      String runId,
      boolean runGoing,
      boolean pipelineShipsLogs,
      boolean logsStored,
      boolean expected)
      throws IOException {
    LogStorageInterface storage = mock(LogStorageInterface.class);
    when(storage.logsExist(any(), any())).thenReturn(logsStored);
    IngestionPipelineRepository logRepository =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));
    logRepository.setLogStorage(storage);
    logRepository.setLogStorageConfiguration(
        new LogStorageConfiguration().withType(storageType).withBucketName("logs"));
    IngestionPipeline pipeline =
        new IngestionPipeline()
            .withFullyQualifiedName("svc.agent")
            .withEnableStreamableLogs(pipelineShipsLogs);

    assertEquals(
        expected, logRepository.readsRunLogsFromStorage(pipeline, runId, runGoing), scenario);
  }

  private static Stream<Arguments> runsAndWhereTheirLogsAre() {
    LogStorageConfiguration.Type s3 = LogStorageConfiguration.Type.S_3;
    return Stream.of(
        Arguments.of("finished run with stored logs", s3, RUN_ID, false, true, true, true),
        Arguments.of(
            "finished run whose logs were stored by a flag the pipeline lost",
            s3,
            RUN_ID,
            false,
            false,
            true,
            true),
        Arguments.of(
            "finished run that stored nothing, e.g. one from before S3",
            s3,
            RUN_ID,
            false,
            true,
            false,
            false),
        Arguments.of("going run of a pipeline that ships", s3, RUN_ID, true, true, false, true),
        Arguments.of(
            "going run of a pipeline that does not ship", s3, RUN_ID, true, false, false, false),
        Arguments.of("run not named by a UUID", s3, "scheduled__2026", false, true, true, false),
        Arguments.of("no run", s3, null, true, true, true, false),
        Arguments.of(
            "default storage reads nothing from S3",
            LogStorageConfiguration.Type.DEFAULT,
            RUN_ID,
            true,
            true,
            true,
            false));
  }

  @ParameterizedTest(name = "pipeline ships logs: {0}")
  @ValueSource(booleans = {true, false})
  void withoutS3ThePipelinesFlagDecidesAsBefore(boolean pipelineShipsLogs) {
    IngestionPipelineRepository logRepository =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));
    logRepository.setLogStorage(mock(LogStorageInterface.class));
    logRepository.setLogStorageConfiguration(
        new LogStorageConfiguration().withType(LogStorageConfiguration.Type.DEFAULT));
    IngestionPipeline pipeline =
        new IngestionPipeline()
            .withFullyQualifiedName("svc.agent")
            .withEnableStreamableLogs(pipelineShipsLogs);

    assertEquals(
        pipelineShipsLogs, logRepository.readsRunLogsThroughLogStorage(pipeline, RUN_ID, false));
  }

  @Test
  void aRunWhoseStoredLogsCannotBeCheckedIsReadFromTheRunner() throws IOException {
    LogStorageInterface storage = mock(LogStorageInterface.class);
    when(storage.logsExist(any(), any())).thenThrow(new IOException("S3 unreachable"));
    IngestionPipelineRepository logRepository =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));
    logRepository.setLogStorage(storage);
    logRepository.setLogStorageConfiguration(
        new LogStorageConfiguration()
            .withType(LogStorageConfiguration.Type.S_3)
            .withBucketName("logs"));
    IngestionPipeline pipeline =
        new IngestionPipeline().withFullyQualifiedName("svc.agent").withEnableStreamableLogs(true);

    assertFalse(logRepository.readsRunLogsFromStorage(pipeline, RUN_ID, false));
  }

  private static final String NEWER_RUN_ID = "22222222-2222-2222-2222-222222222222";

  @ParameterizedTest(name = "{0}")
  @MethodSource("runsAndWhetherTheyAreGoing")
  void aRunIsJudgedByItsOwnStatus(
      String scenario, PipelineStatus latestRun, PipelineStatus ownRow, boolean expected) {
    IngestionPipelineRepository logRepository =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));
    doReturn(ownRow).when(logRepository).getPipelineStatus("svc.agent", RUN_ID);

    assertEquals(expected, logRepository.isRunGoing("svc.agent", RUN_ID, latestRun), scenario);
  }

  private static Stream<Arguments> runsAndWhetherTheyAreGoing() {
    return Stream.of(
        Arguments.of(
            "the latest run, going", runStatus(RUN_ID, PipelineStatusType.RUNNING), null, true),
        Arguments.of(
            "the latest run, finished", runStatus(RUN_ID, PipelineStatusType.SUCCESS), null, false),
        Arguments.of(
            "an earlier run still going after a newer one started",
            runStatus(NEWER_RUN_ID, PipelineStatusType.RUNNING),
            runStatus(RUN_ID, PipelineStatusType.RUNNING),
            true),
        Arguments.of(
            "an earlier run that finished",
            runStatus(NEWER_RUN_ID, PipelineStatusType.RUNNING),
            runStatus(RUN_ID, PipelineStatusType.FAILED),
            false),
        Arguments.of("a run just triggered, with no status yet", null, null, true));
  }

  private static PipelineStatus runStatus(String runId, PipelineStatusType state) {
    return new PipelineStatus().withRunId(runId).withPipelineState(state);
  }

  @Test
  void redeployBeforeUpdateKeepsTheFlagTheDeployDecided() {
    IngestionPipeline pipeline = deployedPipelineScheduledAt("0 * * * *");
    IngestionPipelineRepository deploymentRepository = repositoryDeployingWithS3LogStorage();

    runDeploy(() -> deploymentRepository.deployPipelineBeforeUpdate(pipeline));

    assertTrue(pipeline.getEnableStreamableLogs());
  }

  @Test
  void editThatRedeploysRecordsTheFlagTheDeployDecided() {
    IngestionPipeline original = deployedPipelineScheduledAt("0 * * * *");
    IngestionPipeline updated = deployedPipelineScheduledAt("0 0 * * *");
    IngestionPipelineRepository.IngestionPipelineUpdater updater =
        repositoryDeployingWithS3LogStorage()
        .new IngestionPipelineUpdater(original, updated, EntityRepository.Operation.PUT);
    updater.changeDescription = new ChangeDescription();

    runDeploy(() -> updater.entitySpecificUpdate(false));

    assertTrue(updated.getEnableStreamableLogs());
    assertEquals(
        List.of(true),
        updater.changeDescription.getFieldsUpdated().stream()
            .filter(change -> "enableStreamableLogs".equals(change.getName()))
            .map(FieldChange::getNewValue)
            .toList());
  }

  private static IngestionPipeline deployedPipelineScheduledAt(String schedule) {
    return createBasicPipeline()
        .withUpdatedBy("admin")
        .withAirflowConfig(new AirflowConfig().withScheduleInterval(schedule))
        .withSourceConfig(
            new SourceConfig().withConfig(new HashMap<>(Map.of("type", "DatabaseMetadata"))))
        .withEnableStreamableLogs(false);
  }

  private IngestionPipelineRepository repositoryDeployingWithS3LogStorage() {
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    when(pipelineServiceClient.deployPipeline(any(), any()))
        .thenReturn(new PipelineServiceClientResponse().withCode(200));
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);
    deploymentRepository.setLogStorage(mock(LogStorageInterface.class));
    deploymentRepository.setLogStorageConfiguration(
        new LogStorageConfiguration()
            .withType(LogStorageConfiguration.Type.S_3)
            .withBucketName("logs"));
    return deploymentRepository;
  }

  private static void runDeploy(Runnable deploy) {
    try (MockedConstruction<OpenMetadataConnectionBuilder> connectionBuilder =
            Mockito.mockConstruction(
                OpenMetadataConnectionBuilder.class,
                (builder, context) ->
                    when(builder.build()).thenReturn(new OpenMetadataConnection()));
        MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntity(any(EntityReference.class), any(), any(Include.class)))
          .thenReturn(mock(ServiceEntityInterface.class));

      deploy.run();
    }
  }

  // A deployed agent keeps the token of its last deploy, so a new bot token must be redeployed
  @Test
  void aNewBotTokenRedeploysTheDeployedAgentsOfThatBot() {
    List<String> redeployed = new ArrayList<>();
    IngestionPipelineRepository agents =
        repositoryWithAgents(recordingRedeploys(redeployed), agentsOfSeveralBots());

    redeployWithBotToken(agents, Entity.INGESTION_BOT_NAME, CURRENT_BOT_TOKEN);

    assertEquals(
        List.of("metadata-agent=" + CURRENT_BOT_TOKEN, "insights-agent=" + CURRENT_BOT_TOKEN),
        redeployed);
  }

  @Test
  void aNewTokenOfABotWithItsOwnPipelineTypeRedeploysOnlyThatType() {
    List<String> redeployed = new ArrayList<>();
    IngestionPipelineRepository agents =
        repositoryWithAgents(recordingRedeploys(redeployed), agentsOfSeveralBots());

    redeployWithBotToken(agents, USAGE_BOT_NAME, CURRENT_BOT_TOKEN);

    assertEquals(List.of("usage-agent=" + CURRENT_BOT_TOKEN), redeployed);
  }

  @Test
  void aFailedRedeployLogsNoTokenAndStillRedeploysTheOtherAgents() {
    List<String> redeployed = new ArrayList<>();
    PipelineServiceClientInterface client = recordingRedeploys(redeployed);
    doThrow(new PipelineServiceClientException("rejected workflow, config: " + SENTINEL_TOKEN))
        .when(client)
        .deployPipeline(argThat(pipeline -> "metadata-agent".equals(pipeline.getName())), any());
    IngestionPipelineRepository agents = repositoryWithAgents(client, agentsOfSeveralBots());
    ListAppender<ILoggingEvent> logs = captureLogs();

    try {
      redeployWithBotToken(agents, Entity.INGESTION_BOT_NAME, SENTINEL_TOKEN);
    } finally {
      repositoryLogger().detachAppender(logs);
    }

    assertEquals(List.of("insights-agent=" + SENTINEL_TOKEN), redeployed);
    assertTrue(
        logs.list.stream().anyMatch(event -> event.getFormattedMessage().contains("metadata")));
    assertTrue(
        logs.list.stream()
            .noneMatch(event -> event.getFormattedMessage().contains(SENTINEL_TOKEN)));
  }

  // The list is minutes old by its last agent on a large install
  @Test
  void anAgentDeletedOrUndeployedAfterTheListIsNotRedeployed() {
    List<String> redeployed = new ArrayList<>();
    List<IngestionPipeline> listed = agentsOfSeveralBots();
    IngestionPipelineRepository agents =
        repositoryWithAgents(recordingRedeploys(redeployed), listed);
    IngestionPipeline insights = listed.get(3);
    List<IngestionPipeline> current =
        List.of(
            agent(insights.getName(), insights.getPipelineType(), false).withId(insights.getId()));

    withBotToken(
        CURRENT_BOT_TOKEN,
        current,
        () -> agents.redeployDeployedPipelinesOf(Entity.INGESTION_BOT_NAME));

    assertEquals(List.of(), redeployed);
  }

  @Test
  void aNewTokenForABotUserRedeploysTheAgentsOfItsBot() {
    List<String> redeployed = new ArrayList<>();
    List<IngestionPipeline> listed = agentsOfSeveralBots();
    IngestionPipelineRepository agents =
        repositoryWithAgents(recordingRedeploys(redeployed), listed);
    UUID usageBotUser = UUID.randomUUID();
    doReturn(List.of(new EntityReference().withType(Entity.BOT).withName(USAGE_BOT_NAME)))
        .when(agents)
        .findFrom(usageBotUser, Entity.USER, Relationship.CONTAINS, Entity.BOT, Include.ALL);

    withBotToken(
        CURRENT_BOT_TOKEN, listed, () -> agents.redeployDeployedPipelinesOfBotUser(usageBotUser));

    assertEquals(List.of("usage-agent=" + CURRENT_BOT_TOKEN), redeployed);
  }

  // Counted like every other bounded async DB task, so a long fan-out shows in the metrics
  @Test
  void theRedeployOfABotsAgentsRunsAsACountedDatabaseTask() {
    IngestionPipelineRepository agents =
        repositoryWithClient(mock(PipelineServiceClientInterface.class));
    AsyncService async = mock(AsyncService.class);
    UUID botUser = UUID.randomUUID();

    try (MockedStatic<AsyncService> asyncService = Mockito.mockStatic(AsyncService.class)) {
      asyncService.when(AsyncService::getInstance).thenReturn(async);
      agents.redeployPipelinesOfBotUser(botUser);
    }

    verify(async)
        .executeDatabaseTask(
            eq(AsyncService.DatabaseOperation.PIPELINE_REDEPLOY),
            eq(botUser.toString()),
            any(Runnable.class));
  }

  private static final String USAGE_BOT_NAME = "usage-bot";
  private static final String CURRENT_BOT_TOKEN = "eyJhbGciOiJSUzI1NiJ9.current-bot-token.sig";
  private static final String SENTINEL_TOKEN =
      "eyJhbGciOiJSUzI1NiJ9.sentinel-token-that-must-never-be-logged.sig";

  /** Deployed agents of the ingestion and usage bots, one never deployed, one with no bot. */
  private static List<IngestionPipeline> agentsOfSeveralBots() {
    return List.of(
        agent("metadata-agent", PipelineType.METADATA, true),
        agent("never-deployed-agent", PipelineType.METADATA, false),
        agent("usage-agent", PipelineType.USAGE, true),
        agent("insights-agent", PipelineType.DATA_INSIGHT, true));
  }

  private static IngestionPipeline agent(String name, PipelineType type, boolean deployed) {
    return deployedPipelineScheduledAt("0 * * * *")
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("test-service." + name)
        .withPipelineType(type)
        .withDeployed(deployed);
  }

  private static PipelineServiceClientInterface recordingRedeploys(List<String> redeployed) {
    PipelineServiceClientInterface client = mock(PipelineServiceClientInterface.class);
    when(client.deployPipeline(any(), any()))
        .thenAnswer(
            invocation -> {
              IngestionPipeline pipeline = invocation.getArgument(0);
              redeployed.add(
                  pipeline.getName()
                      + "="
                      + pipeline
                          .getOpenMetadataServerConnection()
                          .getSecurityConfig()
                          .getJwtToken());
              return new PipelineServiceClientResponse().withCode(200);
            });
    return client;
  }

  private IngestionPipelineRepository repositoryWithAgents(
      PipelineServiceClientInterface client, List<IngestionPipeline> agents) {
    IngestionPipelineRepository agentRepository = repositoryWithClient(client);
    doReturn(agents).when(agentRepository).listAll(any(), any());
    return agentRepository;
  }

  /** The bot's token as the connection builder reads it when an agent is redeployed. */
  private static void redeployWithBotToken(
      IngestionPipelineRepository agents, String botName, String token) {
    withBotToken(
        token, agents.listAll(null, null), () -> agents.redeployDeployedPipelinesOf(botName));
  }

  /** Runs the redeploy with {@code current} as what each agent reads back as just before it. */
  private static void withBotToken(
      String token, List<IngestionPipeline> current, Runnable redeploy) {
    BotRepository bots = mock(BotRepository.class);
    doReturn(
            List.of(
                new Bot().withName(Entity.INGESTION_BOT_NAME), new Bot().withName(USAGE_BOT_NAME)))
        .when(bots)
        .listAll(any(), any());
    try (MockedConstruction<OpenMetadataConnectionBuilder> connectionBuilder =
            Mockito.mockConstruction(
                OpenMetadataConnectionBuilder.class,
                (builder, context) ->
                    when(builder.build())
                        .thenReturn(
                            new OpenMetadataConnection()
                                .withSecurityConfig(
                                    new OpenMetadataJWTClientConfig().withJwtToken(token))));
        MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(bots);
      entity
          .when(() -> Entity.getEntity(any(EntityReference.class), any(), any(Include.class)))
          .thenReturn(mock(ServiceEntityInterface.class));
      entity
          .when(
              () ->
                  Entity.getEntityOrNull(
                      eq(Entity.INGESTION_PIPELINE),
                      any(UUID.class),
                      eq(Entity.FIELD_SERVICE),
                      eq(Include.NON_DELETED)))
          .thenAnswer(
              invocation ->
                  current.stream()
                      .filter(agent -> agent.getId().equals(invocation.getArgument(1)))
                      .findFirst()
                      .orElse(null));

      redeploy.run();
    }
  }

  private static Logger repositoryLogger() {
    return (Logger) LoggerFactory.getLogger(IngestionPipelineRepository.class);
  }

  private static ListAppender<ILoggingEvent> captureLogs() {
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    repositoryLogger().addAppender(logs);
    return logs;
  }

  @Test
  void deployPipelineWithoutSourceConfigTypeRejectsBeforeCallingRunner() {
    IngestionPipeline pipeline = pipelineWithConfig(Map.of());
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                deploymentRepository.deployIngestionPipeline(
                    pipeline, mock(ServiceEntityInterface.class)));

    assertEquals("sourceConfig.config.type is required", exception.getMessage());
    verifyNoInteractions(pipelineServiceClient);
  }

  @ParameterizedTest
  @ValueSource(strings = {"deploy", "run", "toggle"})
  void testSuiteRunnerRequiresMatchingTable(String action) {
    final TestSuite suite = tableSuite("warehouse.db.schema.orders");
    final IngestionPipeline pipeline =
        pipelineWithConfig(
                new TestSuitePipeline().withEntityFullyQualifiedName("warehouse.db.schema.items"))
            .withPipelineType(PipelineType.TEST_SUITE);
    final PipelineServiceClientInterface runnerClient = mock(PipelineServiceClientInterface.class);
    final IngestionPipelineRepository runnerRepository = repositoryWithClient(runnerClient);

    final BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> {
              switch (action) {
                case "deploy" -> runnerRepository.deployIngestionPipeline(pipeline, suite);
                case "run" -> runnerRepository.runIngestionPipeline(
                    null, pipeline, suite, RunOptions.NONE);
                case "toggle" -> runnerRepository.toggleIngestionPipeline(pipeline, suite);
                default -> throw new IllegalArgumentException("Unexpected action: " + action);
              }
            });
    assertEquals("TestSuite pipeline table must match its test suite", exception.getMessage());
    verifyNoInteractions(runnerClient);
  }

  private static TestSuite tableSuite(String tableFqn) {
    return new TestSuite()
        .withBasic(true)
        .withBasicEntityReference(
            new EntityReference().withType(Entity.TABLE).withFullyQualifiedName(tableFqn));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("testSuiteConfigurations")
  void validatesTestSuiteConfiguration(
      String name, EntityInterface<?> parent, IngestionPipeline pipeline, boolean valid) {
    if (valid) {
      assertDoesNotThrow(
          () -> IngestionPipelineRepository.validateTestSuiteConfig(pipeline, parent));
    } else {
      assertThrows(
          BadRequestException.class,
          () -> IngestionPipelineRepository.validateTestSuiteConfig(pipeline, parent));
    }
  }

  private static Stream<Arguments> testSuiteConfigurations() {
    final String tableFqn = "warehouse.db.\"schema.name\".orders";
    final TestSuite suite = tableSuite(tableFqn);
    final TestSuite logical = new TestSuite().withBasic(false);
    final TestSuitePipeline matching =
        new TestSuitePipeline().withEntityFullyQualifiedName(tableFqn);
    return Stream.of(
        Arguments.of("matching table", suite, suitePipeline(matching), true),
        Arguments.of(
            "matching raw config",
            suite,
            suitePipeline(Map.of("type", "TestSuite", "entityFullyQualifiedName", tableFqn)),
            true),
        Arguments.of("omitted table", suite, suitePipeline(new TestSuitePipeline()), true),
        Arguments.of("logical suite", logical, suitePipeline(new TestSuitePipeline()), true),
        Arguments.of("logical suite with table", logical, suitePipeline(matching), false),
        Arguments.of(
            "missing table reference",
            new TestSuite().withBasic(true),
            suitePipeline(new TestSuitePipeline()),
            false),
        Arguments.of("missing table name", tableSuite(null), suitePipeline(matching), false),
        Arguments.of(
            "blank table",
            suite,
            suitePipeline(new TestSuitePipeline().withEntityFullyQualifiedName(" ")),
            false),
        Arguments.of(
            "different table",
            suite,
            suitePipeline(
                new TestSuitePipeline().withEntityFullyQualifiedName("other.db.schema.table")),
            false),
        Arguments.of(
            "non-string table",
            suite,
            suitePipeline(Map.of("type", "TestSuite", "entityFullyQualifiedName", 42)),
            false),
        Arguments.of("database parent", new DatabaseService(), suitePipeline(matching), false),
        Arguments.of("missing parent", null, suitePipeline(matching), false),
        Arguments.of(
            "different source type",
            suite,
            suitePipeline(new DatabaseServiceMetadataPipeline()),
            false),
        Arguments.of(
            "other pipeline type with suite parent",
            suite,
            suitePipeline(matching).withPipelineType(PipelineType.METADATA),
            true),
        Arguments.of(
            "other pipeline type with suite config",
            new DatabaseService(),
            suitePipeline(matching).withPipelineType(PipelineType.METADATA),
            true),
        Arguments.of(
            "metadata pipeline",
            new DatabaseService(),
            pipelineWithConfig(new DatabaseServiceMetadataPipeline())
                .withPipelineType(PipelineType.METADATA),
            true));
  }

  private static IngestionPipeline suitePipeline(Object config) {
    return pipelineWithConfig(config).withPipelineType(PipelineType.TEST_SUITE);
  }

  @Test
  void deployPipelineRejectsMalformedSourceConfigBeforeCallingRunner() {
    IngestionPipeline pipeline = pipelineWithConfig("not-an-object");
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                deploymentRepository.deployIngestionPipeline(
                    pipeline, mock(ServiceEntityInterface.class)));

    assertEquals("sourceConfig.config must be an object with type", exception.getMessage());
    verifyNoInteractions(pipelineServiceClient);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidExplicitSourceConfigs")
  void deployPipelineRejectsInvalidExplicitSourceConfigTypeBeforeCallingRunner(
      String testCase, Object config) {
    IngestionPipeline pipeline = pipelineWithConfig(config);
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                deploymentRepository.deployIngestionPipeline(
                    pipeline, mock(ServiceEntityInterface.class)));

    assertEquals("sourceConfig.config.type is required", exception.getMessage());
    verifyNoInteractions(pipelineServiceClient);
  }

  @Test
  void deployPipelinePreservesExplicitSourceConfigType() {
    IngestionPipeline pipeline =
        pipelineWithConfig(new HashMap<>(Map.of("type", "DatabaseMetadata")));
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    PipelineServiceClientResponse response = new PipelineServiceClientResponse().withCode(200);
    when(pipelineServiceClient.deployPipeline(
            any(IngestionPipeline.class), any(ServiceEntityInterface.class)))
        .thenReturn(response);
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);
    ServiceEntityInterface service = mock(ServiceEntityInterface.class);

    PipelineServiceClientResponse actual =
        deploymentRepository.deployIngestionPipeline(pipeline, service);

    assertEquals(response, actual);
    assertEquals(
        "DatabaseMetadata", ((Map<?, ?>) pipeline.getSourceConfig().getConfig()).get("type"));
    verify(pipelineServiceClient).deployPipeline(pipeline, service);
  }

  @Test
  void deployPipelineAcceptsTypedConfigWithDefaultEnumType() {
    DatabaseServiceMetadataPipeline sourceConfig = new DatabaseServiceMetadataPipeline();
    IngestionPipeline pipeline = pipelineWithConfig(sourceConfig);
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    PipelineServiceClientResponse response = new PipelineServiceClientResponse().withCode(200);
    when(pipelineServiceClient.deployPipeline(
            any(IngestionPipeline.class), any(ServiceEntityInterface.class)))
        .thenReturn(response);
    IngestionPipelineRepository deploymentRepository = repositoryWithClient(pipelineServiceClient);
    ServiceEntityInterface service = mock(ServiceEntityInterface.class);

    PipelineServiceClientResponse actual =
        deploymentRepository.deployIngestionPipeline(pipeline, service);

    assertEquals(response, actual);
    assertEquals(
        DatabaseServiceMetadataPipeline.DatabaseMetadataConfigType.DATABASE_METADATA,
        sourceConfig.getType());
    verify(pipelineServiceClient).deployPipeline(pipeline, service);
  }

  private static Stream<Arguments> invalidExplicitSourceConfigs() {
    return Stream.of(
        Arguments.of("non-string type", Map.of("type", 42)),
        Arguments.of(
            "raw-map enum type",
            Map.of(
                "type",
                DatabaseServiceMetadataPipeline.DatabaseMetadataConfigType.DATABASE_METADATA)));
  }

  @Test
  @DisplayName("requiresRedeployment should detect schedule changes from Scheduled to On-Demand")
  void testRequiresRedeployment_ScheduleToOnDemand_ShouldReturnTrue() {
    IngestionPipeline original = createPipelineWithSchedule("0 0 * * *");
    IngestionPipeline updated = createPipelineWithSchedule(null);

    boolean requiresRedeployment = repository.hasScheduleChanged(original, updated);

    assertTrue(
        requiresRedeployment, "Changing from Scheduled to On-Demand should require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should detect schedule changes from On-Demand to Scheduled")
  void testRequiresRedeployment_OnDemandToScheduled_ShouldReturnTrue() {
    IngestionPipeline original = createPipelineWithSchedule(null);
    IngestionPipeline updated = createPipelineWithSchedule("0 0 * * *");

    boolean requiresRedeployment = repository.hasScheduleChanged(original, updated);

    assertTrue(
        requiresRedeployment, "Changing from On-Demand to Scheduled should require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should NOT require redeployment when schedule is unchanged")
  void testRequiresRedeployment_NoScheduleChange_ShouldReturnFalse() {
    IngestionPipeline original = createPipelineWithSchedule("0 0 * * *");
    IngestionPipeline updated = createPipelineWithSchedule("0 0 * * *");

    boolean requiresRedeployment = repository.hasScheduleChanged(original, updated);

    assertFalse(requiresRedeployment, "Same schedule should not require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should detect a timezone-only change")
  void testRequiresRedeployment_TimezoneChange_ShouldReturnTrue() {
    IngestionPipeline original = createPipelineWithSchedule("0 0 * * *");
    IngestionPipeline updated = createPipelineWithSchedule("0 0 * * *");
    updated.getAirflowConfig().setPipelineTimezone("Europe/Tallinn");

    assertTrue(
        repository.hasScheduleChanged(original, updated),
        "A new timezone moves every run, so the CronJob must be redeployed");
  }

  @Test
  @DisplayName("hasScheduleChanged should handle both null schedules")
  void testHasScheduleChanged_BothNull_ShouldReturnFalse() {
    IngestionPipeline original = createPipelineWithSchedule(null);
    IngestionPipeline updated = createPipelineWithSchedule(null);

    boolean hasChanged = repository.hasScheduleChanged(original, updated);

    assertFalse(hasChanged, "Both null schedules should not indicate a change");
  }

  @Test
  @DisplayName("hasScheduleChanged should handle null AirflowConfig")
  void testHasScheduleChanged_NullAirflowConfig_ShouldHandleGracefully() {
    IngestionPipeline original = new IngestionPipeline();
    original.setAirflowConfig(null);
    IngestionPipeline updated = createPipelineWithSchedule("0 0 * * *");

    boolean hasChanged = repository.hasScheduleChanged(original, updated);

    assertTrue(hasChanged, "Null to non-null schedule should indicate a change");
  }

  @Test
  @DisplayName("requiresRedeployment should detect enabled changes")
  void testRequiresRedeployment_EnabledChange_ShouldReturnTrue() {
    IngestionPipeline original = createBasicPipeline();
    original.setEnabled(true);
    IngestionPipeline updated = createBasicPipeline();
    updated.setEnabled(false);

    boolean requiresRedeployment = !Objects.equals(original.getEnabled(), updated.getEnabled());

    assertTrue(requiresRedeployment, "Enabled change should require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should NOT require redeployment when enabled is unchanged")
  void testRequiresRedeployment_EnabledUnchanged_ShouldReturnFalse() {
    IngestionPipeline original = createBasicPipeline();
    original.setEnabled(true);
    IngestionPipeline updated = createBasicPipeline();
    updated.setEnabled(true);

    boolean requiresRedeployment = !Objects.equals(original.getEnabled(), updated.getEnabled());

    assertFalse(requiresRedeployment, "Same enabled value should not require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should handle null enabled values")
  void testRequiresRedeployment_NullEnabled_ShouldNotThrowNPE() {
    IngestionPipeline original = createBasicPipeline();
    original.setEnabled(null);
    IngestionPipeline updated = createBasicPipeline();
    updated.setEnabled(true);

    boolean requiresRedeployment = !Objects.equals(original.getEnabled(), updated.getEnabled());

    assertTrue(requiresRedeployment, "Null to non-null enabled should require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should detect loggerLevel changes")
  void testRequiresRedeployment_LoggerLevelChange_ShouldReturnTrue() {
    IngestionPipeline original = createBasicPipeline();
    original.setLoggerLevel(LogLevels.INFO);
    IngestionPipeline updated = createBasicPipeline();
    updated.setLoggerLevel(LogLevels.DEBUG);

    boolean requiresRedeployment =
        !Objects.equals(original.getLoggerLevel(), updated.getLoggerLevel());

    assertTrue(requiresRedeployment, "LoggerLevel change should require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should NOT require redeployment when loggerLevel is unchanged")
  void testRequiresRedeployment_LoggerLevelUnchanged_ShouldReturnFalse() {
    IngestionPipeline original = createBasicPipeline();
    original.setLoggerLevel(LogLevels.INFO);
    IngestionPipeline updated = createBasicPipeline();
    updated.setLoggerLevel(LogLevels.INFO);

    boolean requiresRedeployment =
        !Objects.equals(original.getLoggerLevel(), updated.getLoggerLevel());

    assertFalse(requiresRedeployment, "Same loggerLevel should not require redeployment");
  }

  @Test
  @DisplayName("requiresRedeployment should handle null loggerLevel values")
  void testRequiresRedeployment_NullLoggerLevel_ShouldNotThrowNPE() {
    IngestionPipeline original = createBasicPipeline();
    original.setLoggerLevel(null);
    IngestionPipeline updated = createBasicPipeline();
    updated.setLoggerLevel(LogLevels.DEBUG);

    boolean requiresRedeployment =
        !Objects.equals(original.getLoggerLevel(), updated.getLoggerLevel());

    assertTrue(requiresRedeployment, "Null to non-null loggerLevel should require redeployment");
  }

  @Test
  @DisplayName("hasSourceConfigChanged should detect config changes")
  void testHasSourceConfigChanged_DifferentConfig_ShouldReturnTrue() {
    IngestionPipeline original = createPipelineWithSourceConfig("table1");
    IngestionPipeline updated = createPipelineWithSourceConfig("table2");

    boolean hasChanged = repository.hasSourceConfigChanged(original, updated);

    assertTrue(hasChanged, "Different sourceConfig should indicate a change");
  }

  @Test
  @DisplayName("hasSourceConfigChanged should NOT detect change when config is same")
  void testHasSourceConfigChanged_SameConfig_ShouldReturnFalse() {
    IngestionPipeline original = createPipelineWithSourceConfig("table1");
    IngestionPipeline updated = createPipelineWithSourceConfig("table1");

    boolean hasChanged = repository.hasSourceConfigChanged(original, updated);

    assertFalse(hasChanged, "Same sourceConfig should not indicate a change");
  }

  @Test
  @DisplayName("hasSourceConfigChanged should handle both null configs")
  void testHasSourceConfigChanged_BothNull_ShouldReturnFalse() {
    IngestionPipeline original = new IngestionPipeline();
    original.setSourceConfig(null);
    IngestionPipeline updated = new IngestionPipeline();
    updated.setSourceConfig(null);

    boolean hasChanged = repository.hasSourceConfigChanged(original, updated);

    assertFalse(hasChanged, "Both null sourceConfigs should not indicate a change");
  }

  @Test
  @DisplayName("hasSourceConfigChanged should handle one null config")
  void testHasSourceConfigChanged_OneNull_ShouldReturnTrue() {
    IngestionPipeline original = new IngestionPipeline();
    original.setSourceConfig(null);
    IngestionPipeline updated = createPipelineWithSourceConfig("table1");

    boolean hasChanged = repository.hasSourceConfigChanged(original, updated);

    assertTrue(hasChanged, "Null to non-null sourceConfig should indicate a change");
  }

  @Test
  @DisplayName(
      "buildIngestionPipelineDecrypted with null service should produce decrypted pipeline without service")
  void testBuildIngestionPipelineDecrypted_NullServicePreserved() {
    IngestionPipeline pipeline = createBasicPipeline();
    pipeline.setService(null);

    IngestionPipeline decrypted =
        IngestionPipelineRepository.buildIngestionPipelineDecrypted(pipeline);

    assertNull(
        decrypted.getService(),
        "Decrypted pipeline should have null service when original has null service."
            + " This happens when the pipeline is loaded via findByName (service is a relationship"
            + " field stripped before DB storage). deployPipelineBeforeUpdate must restore it.");
  }

  @Test
  @DisplayName("buildIngestionPipelineDecrypted with service set should preserve it")
  void testBuildIngestionPipelineDecrypted_ServicePreserved() {
    UUID serviceId = UUID.randomUUID();
    EntityReference serviceRef = new EntityReference();
    serviceRef.setId(serviceId);
    serviceRef.setName("OpenMetadata");
    serviceRef.setType("metadataService");

    IngestionPipeline pipeline = createBasicPipeline();
    pipeline.setService(serviceRef);

    IngestionPipeline decrypted =
        IngestionPipelineRepository.buildIngestionPipelineDecrypted(pipeline);

    assertNotNull(decrypted.getService());
    assertEquals("OpenMetadata", decrypted.getService().getName());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidSourceConfigs")
  void validateSourceConfigHasTypeRejectsInvalidConfig(
      String testCase, IngestionPipeline pipeline, String expectedMessage) {
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> IngestionPipelineRepository.validateSourceConfigHasType(pipeline));

    assertEquals(expectedMessage, exception.getMessage());
  }

  @Test
  void validateSourceConfigHasTypeAcceptsRawConfigWithType() {
    IngestionPipeline pipeline = pipelineWithConfig(Map.of("type", "DatabaseMetadata"));

    assertDoesNotThrow(() -> IngestionPipelineRepository.validateSourceConfigHasType(pipeline));
  }

  @Test
  void validateSourceConfigHasTypeAcceptsTypedConfigWithDefaultType() {
    IngestionPipeline pipeline = pipelineWithConfig(new DatabaseServiceMetadataPipeline());

    assertDoesNotThrow(() -> IngestionPipelineRepository.validateSourceConfigHasType(pipeline));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidAutoClassificationSpacyModels")
  void validateAutoClassificationConfigRejectsInvalidSpacyModel(
      String testCase, Object spacyModel) {
    Map<String, Object> config = new HashMap<>();
    config.put("type", "AutoClassification");
    config.put("spacyModel", spacyModel);
    IngestionPipeline pipeline =
        pipelineWithConfig(config).withPipelineType(PipelineType.AUTO_CLASSIFICATION);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> IngestionPipelineRepository.validateAutoClassificationConfig(pipeline));

    assertTrue(exception.getMessage().contains("sourceConfig.config.spacyModel"));
  }

  @Test
  void validateAutoClassificationConfigAcceptsValidAndNormalizesNullSpacyModel() {
    Map<String, Object> nullSpacyModel = new HashMap<>();
    nullSpacyModel.put("type", "AutoClassification");
    nullSpacyModel.put("spacyModel", null);
    IngestionPipeline nullPipeline =
        pipelineWithConfig(Collections.unmodifiableMap(nullSpacyModel))
            .withPipelineType(PipelineType.AUTO_CLASSIFICATION);

    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(Map.of("type", "AutoClassification"))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () -> IngestionPipelineRepository.validateAutoClassificationConfig(nullPipeline));
    Map<?, ?> normalizedConfig = (Map<?, ?>) nullPipeline.getSourceConfig().getConfig();
    assertFalse(normalizedConfig.containsKey("spacyModel"));
    assertEquals("AutoClassification", normalizedConfig.get("type"));
    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(
                        Map.of("type", "AutoClassification", "spacyModel", "a".repeat(128)))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(
                        new DatabaseServiceAutoClassificationPipeline()
                            .withSpacyModel("en_core_web_trf"))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(
                        new StorageServiceAutoClassificationPipeline()
                            .withSpacyModel("en_core_web_trf"))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(
                        new MessagingServiceAutoClassificationPipeline()
                            .withSpacyModel("en_core_web_trf"))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(Map.of("type", "DatabaseMetadata", "spacyModel", "../ignored"))
                    .withPipelineType(PipelineType.METADATA)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("spacyModelWithAnyLanguageConfigs")
  void validateAutoClassificationConfigRejectsSpacyModelWhenClassificationLanguageIsAny(
      String testCase, Object config) {
    IngestionPipeline pipeline =
        pipelineWithConfig(config).withPipelineType(PipelineType.AUTO_CLASSIFICATION);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> IngestionPipelineRepository.validateAutoClassificationConfig(pipeline));

    assertTrue(exception.getMessage().contains("sourceConfig.config.spacyModel"));
    assertTrue(exception.getMessage().contains("classificationLanguage"));
    assertTrue(exception.getMessage().contains("'any'"));
  }

  @Test
  void validateAutoClassificationConfigAllowsAnyLanguageWithoutSpacyModelOrWithNull() {
    Map<String, Object> rawNullWithAny = new HashMap<>();
    rawNullWithAny.put("type", "AutoClassification");
    rawNullWithAny.put("classificationLanguage", "any");
    rawNullWithAny.put("spacyModel", null);
    IngestionPipeline rawNullPipeline =
        pipelineWithConfig(Collections.unmodifiableMap(rawNullWithAny))
            .withPipelineType(PipelineType.AUTO_CLASSIFICATION);

    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(
                        new DatabaseServiceAutoClassificationPipeline()
                            .withClassificationLanguage(ClassificationLanguage.ANY))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () ->
            IngestionPipelineRepository.validateAutoClassificationConfig(
                pipelineWithConfig(
                        Map.of("type", "AutoClassification", "classificationLanguage", "ANY"))
                    .withPipelineType(PipelineType.AUTO_CLASSIFICATION)));
    assertDoesNotThrow(
        () -> IngestionPipelineRepository.validateAutoClassificationConfig(rawNullPipeline));
    Map<?, ?> normalizedConfig = (Map<?, ?>) rawNullPipeline.getSourceConfig().getConfig();
    assertFalse(normalizedConfig.containsKey("spacyModel"));
    assertEquals("any", normalizedConfig.get("classificationLanguage"));
  }

  private static Stream<Arguments> spacyModelWithAnyLanguageConfigs() {
    return Stream.of(
        Arguments.of(
            "database typed ANY",
            new DatabaseServiceAutoClassificationPipeline()
                .withClassificationLanguage(ClassificationLanguage.ANY)
                .withSpacyModel("en_core_web_trf")),
        Arguments.of(
            "storage typed ANY",
            new StorageServiceAutoClassificationPipeline()
                .withClassificationLanguage(ClassificationLanguage.ANY)
                .withSpacyModel("en_core_web_trf")),
        Arguments.of(
            "messaging typed ANY",
            new MessagingServiceAutoClassificationPipeline()
                .withClassificationLanguage(ClassificationLanguage.ANY)
                .withSpacyModel("en_core_web_trf")),
        Arguments.of(
            "raw map ANY case-insensitive with override",
            Map.of(
                "type",
                "AutoClassification",
                "classificationLanguage",
                " ANY ",
                "spacyModel",
                "en_core_web_trf")),
        Arguments.of(
            "raw map any with empty spacyModel string",
            Map.of(
                "type", "AutoClassification", "classificationLanguage", "any", "spacyModel", "")));
  }

  private static Stream<Arguments> invalidAutoClassificationSpacyModels() {
    return Stream.of(
        Arguments.of("empty string", ""),
        Arguments.of("blank whitespace", "   "),
        Arguments.of("leading whitespace", " en_core_web_trf"),
        Arguments.of("relative path", "../etc/passwd"),
        Arguments.of("absolute path", "/opt/models/custom"),
        Arguments.of("blank shortcut", "blank:en"),
        Arguments.of("embedded space", "en core web trf"),
        Arguments.of("exceeds max length", "a".repeat(129)),
        Arguments.of("non-string", 42));
  }

  private static Stream<Arguments> invalidSourceConfigs() {
    Map<String, Object> nullType = new HashMap<>();
    nullType.put("type", null);

    return Stream.of(
        Arguments.of(
            "missing sourceConfig",
            new IngestionPipeline(),
            "sourceConfig.config.type is required"),
        Arguments.of(
            "missing config",
            new IngestionPipeline().withSourceConfig(new SourceConfig()),
            "sourceConfig.config.type is required"),
        Arguments.of(
            "empty config", pipelineWithConfig(Map.of()), "sourceConfig.config.type is required"),
        Arguments.of(
            "null type", pipelineWithConfig(nullType), "sourceConfig.config.type is required"),
        Arguments.of(
            "empty type",
            pipelineWithConfig(Map.of("type", "")),
            "sourceConfig.config.type is required"),
        Arguments.of(
            "blank type",
            pipelineWithConfig(Map.of("type", "   ")),
            "sourceConfig.config.type is required"),
        Arguments.of(
            "non-string type",
            pipelineWithConfig(Map.of("type", 42)),
            "sourceConfig.config.type is required"),
        Arguments.of(
            "raw-map enum type",
            pipelineWithConfig(
                Map.of(
                    "type",
                    DatabaseServiceMetadataPipeline.DatabaseMetadataConfigType.DATABASE_METADATA)),
            "sourceConfig.config.type is required"),
        Arguments.of(
            "scalar config",
            pipelineWithConfig("DatabaseMetadata"),
            "sourceConfig.config must be an object with type"),
        Arguments.of(
            "list config",
            pipelineWithConfig(List.of()),
            "sourceConfig.config must be an object with type"));
  }

  private static IngestionPipeline createPipelineWithSchedule(String schedule) {
    IngestionPipeline pipeline = createBasicPipeline();
    AirflowConfig airflowConfig = new AirflowConfig();
    airflowConfig.setScheduleInterval(schedule);
    pipeline.setAirflowConfig(airflowConfig);
    return pipeline;
  }

  private static IngestionPipeline createPipelineWithSourceConfig(String schemaFilterPattern) {
    IngestionPipeline pipeline = createBasicPipeline();
    SourceConfig sourceConfig = new SourceConfig();
    DatabaseServiceMetadataPipeline metadataConfig = new DatabaseServiceMetadataPipeline();
    metadataConfig.setSchemaFilterPattern(
        new org.openmetadata.schema.metadataIngestion.FilterPattern()
            .withIncludes(java.util.List.of(schemaFilterPattern)));
    sourceConfig.setConfig(metadataConfig);
    pipeline.setSourceConfig(sourceConfig);
    return pipeline;
  }

  @Test
  @DisplayName("closeStream is a no-op when log storage is not configured")
  void testCloseStream_LogStorageNotConfigured_NoOp() {
    IngestionPipelineRepository repo = mock(IngestionPipelineRepository.class);
    when(repo.isLogStorageEnabled()).thenReturn(false);
    doCallRealMethod()
        .when(repo)
        .closeStream(
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(UUID.class));

    assertDoesNotThrow(() -> repo.closeStream("test-service.test-pipeline", UUID.randomUUID()));
  }

  /** A write naming its service by id alone must still find the stored pipeline by its FQN. */
  @Test
  void aServiceReferencedByIdAloneGivesThePipelineItsStoredFqn() {
    IngestionPipelineRepository repo = mock(IngestionPipelineRepository.class);
    doCallRealMethod().when(repo).setFullyQualifiedName(any(IngestionPipeline.class));
    UUID serviceId = UUID.randomUUID();
    EntityReference byIdOnly =
        new EntityReference().withId(serviceId).withType(Entity.DATABASE_SERVICE);
    EntityReference resolved =
        new EntityReference()
            .withId(serviceId)
            .withType(Entity.DATABASE_SERVICE)
            .withName("mysql_prod")
            .withFullyQualifiedName("mysql_prod");
    IngestionPipeline pipeline = new IngestionPipeline().withName("dbt").withService(byIdOnly);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityReference(byIdOnly, Include.ALL)).thenReturn(resolved);

      repo.setFullyQualifiedName(pipeline);
    }

    assertEquals("mysql_prod.dbt", pipeline.getFullyQualifiedName());
    assertEquals(resolved, pipeline.getService());
  }

  @Test
  void aServiceReferenceCarryingItsFqnIsNotLookedUp() {
    IngestionPipelineRepository repo = mock(IngestionPipelineRepository.class);
    doCallRealMethod().when(repo).setFullyQualifiedName(any(IngestionPipeline.class));
    IngestionPipeline pipeline =
        new IngestionPipeline()
            .withName("dbt")
            .withService(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.DATABASE_SERVICE)
                    .withFullyQualifiedName("mysql_prod"));

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      repo.setFullyQualifiedName(pipeline);

      entity.verifyNoInteractions();
    }

    assertEquals("mysql_prod.dbt", pipeline.getFullyQualifiedName());
  }

  private static IngestionPipeline createBasicPipeline() {
    IngestionPipeline pipeline = new IngestionPipeline();
    pipeline.setName("test-pipeline");
    pipeline.setDeployed(true);
    pipeline.setFullyQualifiedName("test-service.test-pipeline");

    EntityReference serviceRef = new EntityReference();
    serviceRef.setName("test-service");
    pipeline.setService(serviceRef);

    return pipeline;
  }

  private static final String KILLED_PIPELINE_FQN = "warehouse.killed-agent";

  private IngestionPipelineRepository repositoryKillingWith(int killResponseCode) {
    PipelineServiceClientInterface pipelineServiceClient =
        mock(PipelineServiceClientInterface.class);
    when(pipelineServiceClient.killIngestion(any()))
        .thenReturn(new PipelineServiceClientResponse().withCode(killResponseCode));
    IngestionPipelineRepository killRepository = repositoryWithClient(pipelineServiceClient);
    doReturn(
            List.of(
                new PipelineStatus()
                    .withRunId("killed-run")
                    .withPipelineState(PipelineStatusType.RUNNING),
                new PipelineStatus()
                    .withRunId("finished-run")
                    .withPipelineState(PipelineStatusType.SUCCESS)))
        .when(killRepository)
        .getRecentPipelineStatuses(KILLED_PIPELINE_FQN);
    doReturn(null).when(killRepository).addPipelineStatus(any(), any(), any());
    return killRepository;
  }

  // #34148: a killed workflow never reports its end, so the kill must end the run.
  @Test
  void killRecordsTheRunStillGoingAsFailed() {
    IngestionPipelineRepository killRepository = repositoryKillingWith(200);

    killRepository.killIngestionPipeline(
        null, pipelineWithConfig(Map.of()).withFullyQualifiedName(KILLED_PIPELINE_FQN));

    ArgumentCaptor<PipelineStatus> written = ArgumentCaptor.forClass(PipelineStatus.class);
    verify(killRepository).addPipelineStatus(any(), eq(KILLED_PIPELINE_FQN), written.capture());
    assertEquals("killed-run", written.getValue().getRunId());
    assertEquals(PipelineStatusType.FAILED, written.getValue().getPipelineState());
    assertNotNull(written.getValue().getEndDate());
  }

  @Test
  void failedKillLeavesTheRunGoing() {
    IngestionPipelineRepository killRepository = repositoryKillingWith(500);

    killRepository.killIngestionPipeline(
        null, pipelineWithConfig(Map.of()).withFullyQualifiedName(KILLED_PIPELINE_FQN));

    verify(killRepository, never()).addPipelineStatus(any(), any(), any());
  }

  @Test
  void killStillSucceedsWhenRecordingARunFails() {
    IngestionPipelineRepository killRepository = repositoryKillingWith(200);
    doThrow(new IllegalStateException("index down"))
        .when(killRepository)
        .addPipelineStatus(any(), any(), any());

    PipelineServiceClientResponse response =
        killRepository.killIngestionPipeline(
            null, pipelineWithConfig(Map.of()).withFullyQualifiedName(KILLED_PIPELINE_FQN));

    assertEquals(200, response.getCode());
  }

  private static IngestionPipeline pipelineWithConfig(Object config) {
    return new IngestionPipeline().withSourceConfig(new SourceConfig().withConfig(config));
  }
}
