package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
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
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Start;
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
  void aRunThePipelineServiceTakesIsStartedAndRecordedAsQueued() {
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    when(mockPipelineServiceClient.runPipeline(any(), any()))
        .thenReturn(new PipelineServiceClientResponse().withCode(200));

    assertEquals(Start.STARTED, runIngestionPipelineImpl.start(testPipeline.getId()));

    verify(mockPipelineServiceClient, times(1)).runPipeline(any(), any());
    verify(mockRepository).recordQueuedPipelineStatus(any(), eq("test.pipeline"), any());
  }

  @Test
  void aRunThePipelineServiceCouldNotBeReachedForIsTriedAgainOnALaterPass() {
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    doThrow(
            IngestionPipelineDeploymentException.triggerFailed(
                "test", "Connection refused", Response.Status.SERVICE_UNAVAILABLE))
        .when(mockPipelineServiceClient)
        .runPipeline(any(), any());

    assertEquals(Start.NOT_YET, runIngestionPipelineImpl.start(testPipeline.getId()));

    verify(mockPipelineServiceClient, times(1)).runPipeline(any(), any());
    verify(mockRepository, never()).recordQueuedPipelineStatus(any(), anyString(), any());
  }

  @Test
  void aRunThePipelineServiceRefusesFailsTheNode() {
    when(mockRepository.get(any(), any(UUID.class), any())).thenReturn(testPipeline);
    IngestionPipelineDeploymentException refused =
        IngestionPipelineDeploymentException.triggerFailed(
            "test", "Airflow answered the trigger with HTTP 404", Response.Status.NOT_FOUND);
    doThrow(refused).when(mockPipelineServiceClient).runPipeline(any(), any());

    assertSame(
        refused,
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> runIngestionPipelineImpl.start(testPipeline.getId())));
    verify(mockRepository, never()).recordQueuedPipelineStatus(any(), anyString(), any());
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
