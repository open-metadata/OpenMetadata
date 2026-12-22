package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static jakarta.ws.rs.core.Response.Status.SERVICE_UNAVAILABLE;
import static org.openmetadata.service.util.EntityUtil.Fields.EMPTY_FIELDS;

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
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

/**
 * Starts an ingestion pipeline's run and reads how it went. Each call is one request: waiting is
 * the node's, see {@code RunIngestionPipelineDelegate}.
 */
@Slf4j
public class RunIngestionPipelineImpl {
  private final PipelineServiceClientInterface pipelineServiceClient;
  private final IngestionPipelineRepository repository;

  public RunIngestionPipelineImpl(PipelineServiceClientInterface pipelineServiceClient) {
    this(
        pipelineServiceClient,
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE));
  }

  RunIngestionPipelineImpl(
      PipelineServiceClientInterface pipelineServiceClient,
      IngestionPipelineRepository repository) {
    this.pipelineServiceClient = pipelineServiceClient;
    this.repository = repository;
  }

  /** {@link #start(IngestionPipeline)} for the stored pipeline with id {@code pipelineId}. */
  public Optional<String> start(UUID pipelineId) {
    IngestionPipeline pipeline = repository.get(null, pipelineId, EMPTY_FIELDS);
    // Built from the pipeline so the run authenticates as the bot that owns it, which is the
    // identity the metadata it writes is attributed to.
    pipeline.setOpenMetadataServerConnection(
        new OpenMetadataConnectionBuilder(repository.getOpenMetadataApplicationConfig(), pipeline)
            .build());
    return start(pipeline);
  }

  /**
   * Asks the pipeline service once to run {@code pipeline} and records the run as queued. Returns
   * the pipeline's name once the service took the run, or empty when it was not reached, so a later
   * pass asks again. Any answer it gave, such as a DAG that was never deployed, is thrown.
   */
  public Optional<String> start(IngestionPipeline pipeline) {
    LOG.info(
        "[GovernanceWorkflows] '{}' running for '{}'",
        pipeline.getDisplayName(),
        pipeline.getService().getName());
    Optional<String> started = Optional.of(pipeline.getFullyQualifiedName());
    try {
      PipelineServiceClientResponse response =
          pipelineServiceClient.runPipeline(
              pipeline,
              Entity.getEntity(pipeline.getService(), "ingestionRunner", Include.NON_DELETED));
      repository.recordQueuedPipelineStatus(
          null, pipeline.getFullyQualifiedName(), response.getRunId());
    } catch (IngestionPipelineDeploymentException refused) {
      if (refused.getResponse().getStatus() != SERVICE_UNAVAILABLE.getStatusCode()) {
        throw refused;
      }
      LOG.warn(
          "[GovernanceWorkflows] Pipeline service was not reached for '{}', trying again later: {}",
          pipeline.getFullyQualifiedName(),
          refused.getMessage());
      started = Optional.empty();
    }
    return started;
  }

  /**
   * How the pipeline's latest run since {@code startedAt} ended: empty while it has reported no end,
   * else whether it succeeded.
   */
  public Optional<Boolean> outcome(String pipelineFqn, long startedAt, long timeoutMillis) {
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
}
