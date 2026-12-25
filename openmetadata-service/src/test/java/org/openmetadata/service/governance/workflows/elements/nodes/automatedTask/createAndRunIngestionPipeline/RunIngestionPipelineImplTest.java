package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun.IngestionRun;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;

@ExtendWith(MockitoExtension.class)
class RunIngestionPipelineImplTest {
  private static final String PIPELINE = "test.pipeline";
  private static final String RUN_ID = "0b7e5c0a-1111-2222-3333-444455556666";
  private static final IngestionRun RUN = new IngestionRun(PIPELINE, RUN_ID);

  @Mock private PipelineServiceClientInterface mockPipelineServiceClient;
  @Mock private IngestionPipelineRepository mockRepository;
  @Mock private ServiceEntityInterface mockService;

  private RunIngestionPipelineImpl runIngestionPipelineImpl;
  private IngestionPipeline testPipeline;
  private final IngestionPipeline storedPipeline = new IngestionPipeline();
  private MockedStatic<Entity> mockedEntity;

  @BeforeEach
  void setUp() {
    // Mock Entity static methods
    mockedEntity = mockStatic(Entity.class);
    mockedEntity
        .when(() -> Entity.getEntity((EntityReference) any(), anyString(), any()))
        .thenReturn(mockService);

    runIngestionPipelineImpl =
        new RunIngestionPipelineImpl(mockPipelineServiceClient, mockRepository);
    testPipeline = createTestPipeline();
  }

  @AfterEach
  void tearDown() {
    if (mockedEntity != null) {
      mockedEntity.close();
    }
  }

  private IngestionPipeline createTestPipeline() {
    IngestionPipeline pipeline = new IngestionPipeline();
    pipeline.setId(UUID.randomUUID());
    pipeline.setDisplayName("Test Pipeline");
    pipeline.setFullyQualifiedName(PIPELINE);

    EntityReference service = new EntityReference();
    service.setName("test-service");
    pipeline.setService(service);

    return pipeline;
  }

  private PipelineStatus createPipelineStatus(PipelineStatusType state) {
    PipelineStatus status = new PipelineStatus();
    status.setPipelineState(state);
    status.setTimestamp(System.currentTimeMillis());
    return status;
  }

  private ResultList<PipelineStatus> createStatusResult(PipelineStatus... statuses) {
    ResultList<PipelineStatus> result = new ResultList<>();
    result.setData(List.of(statuses));
    return result;
  }

  @Test
  void theNodeDeploysThenRunsThenWrites() {
    givenADeployAnswering(200);
    givenTheRunIsTakenAs(RUN_ID);

    assertEquals(RUN, runIngestionPipelineImpl.deployAndRun(testPipeline, RUN_ID));

    InOrder order = inOrder(mockRepository, mockPipelineServiceClient);
    order.verify(mockRepository).deployIngestionPipeline(testPipeline, mockService);
    order
        .verify(mockPipelineServiceClient)
        .runPipelineWithOptions(testPipeline, mockService, RunOptions.NONE.withRunId(RUN_ID));
    order.verify(mockRepository).createOrUpdate(any(), eq(storedPipeline), any());
    order.verify(mockRepository).recordQueuedPipelineStatus(any(), eq(PIPELINE), eq(RUN_ID));
    assertTrue(storedPipeline.getDeployed());
    assertTrue(storedPipeline.getEnableStreamableLogs());
    assertNull(storedPipeline.getOpenMetadataServerConnection(), "the deployed copy has secrets");
  }

  @Test
  void aRunAskedForAgainKeepsWhatItAlreadyReported() {
    givenADeployAnswering(200);
    givenTheRunIsTakenAs(RUN_ID);
    givenTheRunReported(PipelineStatusType.SUCCESS);

    assertEquals(RUN, runIngestionPipelineImpl.deployAndRun(testPipeline, RUN_ID));

    verify(mockRepository, never()).recordQueuedPipelineStatus(any(), anyString(), anyString());
    assertEquals(Optional.of(true), outcome());
  }

  @Test
  void aRunThatIsNotTakenLeavesThePipelineDeployed() {
    givenADeployAnswering(200);
    IngestionPipelineDeploymentException refused =
        IngestionPipelineDeploymentException.triggerFailed(
            "test", "Airflow answered the trigger with HTTP 404", Response.Status.NOT_FOUND);
    doThrow(refused).when(mockPipelineServiceClient).runPipelineWithOptions(any(), any(), any());

    assertSame(
        refused,
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> runIngestionPipelineImpl.deployAndRun(testPipeline, RUN_ID)));
    assertTrue(storedPipeline.getDeployed());
    verify(mockRepository, never()).recordQueuedPipelineStatus(any(), anyString(), anyString());
  }

  @ParameterizedTest
  @CsvSource({"500, 400", "503, 503"})
  void aFailedDeployStartsNoRunAndSaysWhetherToTryAgain(int answered, int status) {
    givenADeployAnswering(answered);

    IngestionPipelineDeploymentException failed =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> runIngestionPipelineImpl.deployAndRun(testPipeline, RUN_ID));

    assertEquals(status, failed.getResponse().getStatus());
    assertNotEquals(Boolean.TRUE, storedPipeline.getDeployed());
    verifyNoInteractions(mockPipelineServiceClient);
  }

  @Test
  void aRunThatSucceededOrPartlySucceededIsASuccess() {
    givenTheRunReported(PipelineStatusType.SUCCESS);
    assertEquals(Optional.of(true), outcome());

    givenTheRunReported(PipelineStatusType.PARTIAL_SUCCESS);
    assertEquals(Optional.of(true), outcome());
  }

  @Test
  void aRunThatFailedOrWasStoppedIsAFailure() {
    givenTheRunReported(PipelineStatusType.FAILED);
    assertEquals(Optional.of(false), outcome());

    givenTheRunReported(PipelineStatusType.STOPPED);
    assertEquals(Optional.of(false), outcome());
  }

  @Test
  void aRunQueuedRunningOrNotReportedYetIsStillGoing() {
    givenTheRunReported(PipelineStatusType.QUEUED);
    assertEquals(Optional.empty(), outcome());

    givenTheRunReported(PipelineStatusType.RUNNING);
    assertEquals(Optional.empty(), outcome());

    when(mockRepository.getPipelineStatus(PIPELINE, RUN_ID)).thenReturn(null);
    assertEquals(Optional.empty(), outcome());
  }

  @Test
  void aRunWithoutAnIdIsTheLatestSinceItStarted() {
    when(mockRepository.listPipelineStatus(PIPELINE, 1_000L, 61_000L))
        .thenReturn(
            createStatusResult(
                createPipelineStatus(PipelineStatusType.RUNNING),
                createPipelineStatus(PipelineStatusType.SUCCESS)));

    assertEquals(
        Optional.of(true),
        runIngestionPipelineImpl.outcome(new IngestionRun(PIPELINE, null), 1_000L, 60_000L));
  }

  @Test
  void aStatusReadThatFailsFailsTheCheck() {
    IllegalStateException readFailure = new IllegalStateException("status read failed");
    when(mockRepository.getPipelineStatus(PIPELINE, RUN_ID)).thenThrow(readFailure);

    assertSame(readFailure, assertThrows(IllegalStateException.class, this::outcome));
  }

  private void givenADeployAnswering(int code) {
    when(mockRepository.deployIngestionPipeline(testPipeline, mockService))
        .thenAnswer(
            deploy -> {
              testPipeline.setEnableStreamableLogs(true);
              return new PipelineServiceClientResponse().withCode(code);
            });
    lenient()
        .when(mockRepository.get(any(), eq(testPipeline.getId()), any()))
        .thenReturn(storedPipeline);
  }

  private void givenTheRunIsTakenAs(String runId) {
    when(mockPipelineServiceClient.runPipelineWithOptions(any(), any(), any()))
        .thenReturn(new PipelineServiceClientResponse().withCode(200).withRunId(runId));
  }

  private void givenTheRunReported(PipelineStatusType state) {
    when(mockRepository.getPipelineStatus(PIPELINE, RUN_ID))
        .thenReturn(createPipelineStatus(state));
  }

  private Optional<Boolean> outcome() {
    return runIngestionPipelineImpl.outcome(RUN, System.currentTimeMillis(), 60_000L);
  }
}
