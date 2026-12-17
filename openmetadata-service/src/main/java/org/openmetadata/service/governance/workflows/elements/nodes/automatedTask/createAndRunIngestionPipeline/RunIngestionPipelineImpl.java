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
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Start;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

@Slf4j
public class RunIngestionPipelineImpl {
  private final PipelineServiceClientInterface pipelineServiceClient;

  public RunIngestionPipelineImpl(PipelineServiceClientInterface pipelineServiceClient) {
    this.pipelineServiceClient = pipelineServiceClient;
  }

  /**
   * Asks the pipeline service once to run the pipeline and records the run as queued. A service
   * that cannot be reached is asked again on the node's next pass.
   */
  public Start start(UUID ingestionPipelineId) {
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    IngestionPipeline ingestionPipeline = getIngestionPipeline(repository, ingestionPipelineId);
    LOG.info(
        "[GovernanceWorkflows] '{}' running for '{}'",
        ingestionPipeline.getDisplayName(),
        ingestionPipeline.getService().getName());
    return runIngestionPipeline(repository, ingestionPipeline);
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

  private Start runIngestionPipeline(
      IngestionPipelineRepository repository, IngestionPipeline ingestionPipeline) {
    Start start = Start.STARTED;
    try {
      PipelineServiceClientResponse response =
          pipelineServiceClient.runPipeline(
              ingestionPipeline,
              Entity.getEntity(
                  ingestionPipeline.getService(), "ingestionRunner", Include.NON_DELETED));
      repository.recordQueuedPipelineStatus(
          null, ingestionPipeline.getFullyQualifiedName(), response.getRunId());
    } catch (IngestionPipelineDeploymentException refused) {
      // Only a service that was not reached may take the run later; any answer it gave, such as
      // a DAG that was never deployed, fails the node.
      if (refused.getResponse().getStatus() != SERVICE_UNAVAILABLE.getStatusCode()) {
        throw refused;
      }
      LOG.warn(
          "[GovernanceWorkflows] Pipeline service was not reached for '{}', trying again later: {}",
          ingestionPipeline.getFullyQualifiedName(),
          refused.getMessage());
      start = Start.NOT_YET;
    }
    return start;
  }
}
