package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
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
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

@ExtendWith(MockitoExtension.class)
class RunIngestionPipelineImplTest {

  @Mock private PipelineServiceClientInterface mockPipelineServiceClient;
  @Mock private IngestionPipelineRepository mockRepository;
  @Mock private ServiceEntityInterface mockService;

  private RunIngestionPipelineImpl runIngestionPipelineImpl;
  private IngestionPipeline testPipeline;
  private MockedStatic<Entity> mockedEntity;
  private MockedConstruction<OpenMetadataConnectionBuilder> mockedConnectionBuilder;

  @BeforeEach
  void setUp() {
    RunIngestionPipelineImpl.runRetryIntervalMillis = 0L;

    // Mock Entity static methods
    mockedEntity = mockStatic(Entity.class);
    mockedEntity
        .when(() -> Entity.getEntityRepository(Entity.INGESTION_PIPELINE))
        .thenReturn(mockRepository);
    mockedEntity
        .when(() -> Entity.getEntity((EntityReference) any(), anyString(), any()))
        .thenReturn(mockService);

    // Mock OpenMetadataConnectionBuilder constructor
    mockedConnectionBuilder =
        mockConstruction(
            OpenMetadataConnectionBuilder.class,
            (mock, context) -> {
              when(mock.build()).thenReturn(null); // Return null for the connection
            });

    runIngestionPipelineImpl = new RunIngestionPipelineImpl(mockPipelineServiceClient);
    testPipeline = createTestPipeline();
  }

  @AfterEach
  void tearDown() {
    RunIngestionPipelineImpl.runRetryIntervalMillis = 15 * 1_000L;
    if (mockedEntity != null) {
      mockedEntity.close();
    }
    if (mockedConnectionBuilder != null) {
      mockedConnectionBuilder.close();
    }
  }

  private IngestionPipeline createTestPipeline() {
    IngestionPipeline pipeline = new IngestionPipeline();
    pipeline.setId(UUID.randomUUID());
    pipeline.setDisplayName("Test Pipeline");
    pipeline.setFullyQualifiedName("test.pipeline");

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
  void testExecuteSuccessFirstAttempt() {
    // Mock repository and entity setup
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    when(mockRepository.getOpenMetadataApplicationConfig()).thenReturn(null);
    when(mockPipelineServiceClient.runPipeline(any(), any()))
        .thenReturn(new PipelineServiceClientResponse().withCode(200));

    runIngestionPipelineImpl.run(testPipeline.getId());

    verify(mockPipelineServiceClient, times(1)).runPipeline(any(), any());
    verify(mockRepository).recordQueuedPipelineStatus(any(), eq("test.pipeline"), any());
  }

  @Test
  void testExecuteFailsAfterMaxRetries() {
    // Mock repository and entity setup
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    when(mockRepository.getOpenMetadataApplicationConfig()).thenReturn(null);

    // Mock 3 consecutive failures
    doThrow(new IngestionPipelineDeploymentException("Persistent failure"))
        .when(mockPipelineServiceClient)
        .runPipeline(any(), any());

    RuntimeException exception =
        assertThrows(
            RuntimeException.class, () -> runIngestionPipelineImpl.run(testPipeline.getId()));

    assertTrue(
        exception.getMessage().contains("Failed to run pipeline after retries"),
        "Actual exception message: " + exception.getMessage());

    // Verify 3 attempts were made
    verify(mockPipelineServiceClient, times(3)).runPipeline(any(), any());
  }

  @Test
  void aRunThatSucceededOrPartlySucceededIsASuccess() {
    givenTheLatestStatusIs(PipelineStatusType.SUCCESS);
    assertEquals(Optional.of(true), outcome());

    givenTheLatestStatusIs(PipelineStatusType.PARTIAL_SUCCESS);
    assertEquals(Optional.of(true), outcome());
  }

  @Test
  void aRunThatFailedOrWasStoppedIsAFailure() {
    givenTheLatestStatusIs(PipelineStatusType.FAILED);
    assertEquals(Optional.of(false), outcome());

    givenTheLatestStatusIs(PipelineStatusType.STOPPED);
    assertEquals(Optional.of(false), outcome());
  }

  @Test
  void aRunQueuedRunningOrNotReportedYetIsStillGoing() {
    givenTheLatestStatusIs(PipelineStatusType.QUEUED);
    assertEquals(Optional.empty(), outcome());

    givenTheLatestStatusIs(PipelineStatusType.RUNNING);
    assertEquals(Optional.empty(), outcome());

    when(mockRepository.listPipelineStatus(anyString(), anyLong(), anyLong()))
        .thenReturn(createStatusResult());
    assertEquals(Optional.empty(), outcome());
  }

  @Test
  void theLatestStatusSinceTheRunStartedDecides() {
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    when(mockRepository.listPipelineStatus("test.pipeline", 1_000L, 61_000L))
        .thenReturn(
            createStatusResult(
                createPipelineStatus(PipelineStatusType.RUNNING),
                createPipelineStatus(PipelineStatusType.SUCCESS)));

    assertEquals(
        Optional.of(true), RunIngestionPipelineImpl.outcome(testPipeline.getId(), 1_000L, 60_000L));
  }

  @Test
  void aStatusReadThatFailsFailsTheCheck() {
    IllegalStateException readFailure = new IllegalStateException("status read failed");
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    when(mockRepository.listPipelineStatus(anyString(), anyLong(), anyLong()))
        .thenThrow(readFailure);

    assertSame(readFailure, assertThrows(IllegalStateException.class, this::outcome));
  }

  private void givenTheLatestStatusIs(PipelineStatusType state) {
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    when(mockRepository.listPipelineStatus(anyString(), anyLong(), anyLong()))
        .thenReturn(createStatusResult(createPipelineStatus(state)));
  }

  private Optional<Boolean> outcome() {
    return RunIngestionPipelineImpl.outcome(
        testPipeline.getId(), System.currentTimeMillis(), 60_000L);
  }
}
