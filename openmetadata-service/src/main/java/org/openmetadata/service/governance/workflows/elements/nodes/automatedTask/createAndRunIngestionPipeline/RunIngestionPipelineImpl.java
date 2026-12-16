package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.openmetadata.service.util.EntityUtil.Fields.EMPTY_FIELDS;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

@Slf4j
public class RunIngestionPipelineImpl {
  static long runRetryIntervalMillis = 15 * 1_000L;

  private final PipelineServiceClientInterface pipelineServiceClient;

  public RunIngestionPipelineImpl(PipelineServiceClientInterface pipelineServiceClient) {
    this.pipelineServiceClient = pipelineServiceClient;
  }

  /** Starts a run of the pipeline and records it as queued; the workflow then waits for it. */
  public void run(UUID ingestionPipelineId) {
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    IngestionPipeline ingestionPipeline = getIngestionPipeline(repository, ingestionPipelineId);
    LOG.info(
        "[GovernanceWorkflows] '{}' running for '{}'",
        ingestionPipeline.getDisplayName(),
        ingestionPipeline.getService().getName());
    runIngestionPipeline(repository, ingestionPipeline);
  }

  /**
   * How the pipeline's latest run since {@code startedAt} ended: empty while it has reported no end,
   * else whether it succeeded. A failed status read fails the check.
   */
  public static Optional<Boolean> outcome(
      UUID ingestionPipelineId, long startedAt, long timeoutMillis) {
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    String pipelineFqn =
        repository.get(null, ingestionPipelineId, EMPTY_FIELDS).getFullyQualifiedName();
    List<PipelineStatus> statuses =
        repository.listPipelineStatus(pipelineFqn, startedAt, startedAt + timeoutMillis).getData();
    return statuses.isEmpty() ? Optional.empty() : outcome(statuses.getLast().getPipelineState());
  }

  static Optional<Boolean> outcome(PipelineStatusType state) {
    return switch (state) {
      case SUCCESS, PARTIAL_SUCCESS -> Optional.of(true);
      case FAILED, STOPPED -> Optional.of(false);
      case QUEUED, RUNNING -> Optional.empty();
    };
  }

  private IngestionPipeline getIngestionPipeline(
      IngestionPipelineRepository repository, UUID ingestionPipelineId) {
    OpenMetadataApplicationConfig config = repository.getOpenMetadataApplicationConfig();

    IngestionPipeline ingestionPipeline = repository.get(null, ingestionPipelineId, EMPTY_FIELDS);
    // Build the connection from the pipeline so the run authenticates as the bot that owns it,
    // which is the identity the metadata it writes is attributed to.
    ingestionPipeline.setOpenMetadataServerConnection(
        new OpenMetadataConnectionBuilder(config, ingestionPipeline).build());

    return ingestionPipeline;
  }

  private void runIngestionPipeline(
      IngestionPipelineRepository repository, IngestionPipeline ingestionPipeline) {
    RetryConfig retryConfig =
        RetryConfig.custom()
            .maxAttempts(3)
            .waitDuration(Duration.ofMillis(runRetryIntervalMillis))
            .retryOnException(ex -> ex instanceof IngestionPipelineDeploymentException)
            .build();

    Retry retry = Retry.of("runIngestionPipeline", retryConfig);

    try {
      PipelineServiceClientResponse response =
          retry.executeSupplier(
              () ->
                  pipelineServiceClient.runPipeline(
                      ingestionPipeline,
                      Entity.getEntity(
                          ingestionPipeline.getService(), "ingestionRunner", Include.NON_DELETED)));
      repository.recordQueuedPipelineStatus(
          null, ingestionPipeline.getFullyQualifiedName(), response.getRunId());
    } catch (Exception ex) {
      throw new RuntimeException("Failed to run pipeline after retries: " + ex.getMessage(), ex);
    }
  }
}
