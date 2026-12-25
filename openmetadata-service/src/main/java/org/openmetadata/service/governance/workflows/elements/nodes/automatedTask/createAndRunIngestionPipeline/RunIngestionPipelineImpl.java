package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static jakarta.ws.rs.core.Response.Status.SERVICE_UNAVAILABLE;
import static org.openmetadata.sdk.PipelineServiceClientInterface.DEPLOYMENT_ERROR;
import static org.openmetadata.service.util.EntityUtil.Fields.EMPTY_FIELDS;

import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun.IngestionRun;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineSecrets;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Deploys an ingestion pipeline, starts its run and reads how it went. Each call asks once: waiting,
 * and asking again a pipeline service that did not answer, are the node's, see {@code
 * RunIngestionPipelineDelegate}.
 */
@Slf4j
public class RunIngestionPipelineImpl {
  private static final Fields OWNERS = new Fields(Set.of(Entity.FIELD_OWNERS));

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

  /** Deploys the stored pipeline with id {@code pipelineId}. */
  public void deploy(UUID pipelineId) {
    deploy(stored(pipelineId));
  }

  /** Deploys {@code pipeline}, whose secrets and connection are ready for the pipeline service. */
  public void deploy(IngestionPipeline pipeline) {
    callDeploy(pipeline, serviceOf(pipeline));
    recordDeployed(pipeline);
  }

  /** {@link #deployAndRun(IngestionPipeline, String)} for the stored pipeline. */
  public IngestionRun deployAndRun(UUID pipelineId, String runId) {
    return deployAndRun(stored(pipelineId), runId);
  }

  /**
   * Deploys {@code pipeline} and asks the pipeline service once to run it as {@code runId}, then
   * records both. Asking again with the same id, because the answer or this transaction was lost,
   * deploys the same pipeline and starts no second run. The database is written only after the calls,
   * so no row stays locked while they last.
   */
  public IngestionRun deployAndRun(IngestionPipeline pipeline, String runId) {
    LOG.info(
        "[GovernanceWorkflows] '{}' running for '{}'",
        pipeline.getDisplayName(),
        pipeline.getService().getName());
    ServiceEntityInterface service = serviceOf(pipeline);
    callDeploy(pipeline, service);
    IngestionRun run;
    try {
      PipelineServiceClientResponse response =
          pipelineServiceClient.runPipelineWithOptions(
              pipeline, service, RunOptions.NONE.withRunId(runId));
      run = new IngestionRun(pipeline.getFullyQualifiedName(), response.getRunId());
    } finally {
      recordDeployed(pipeline);
    }
    recordQueued(run);
    return run;
  }

  // As the bot that owns the pipeline, whose token its scheduled runs authenticate with: the
  // metadata a run writes is attributed to it.
  private IngestionPipeline stored(UUID pipelineId) {
    IngestionPipeline pipeline = repository.get(null, pipelineId, OWNERS);
    IngestionPipelineSecrets.prepareForPipelineService(
        repository.getOpenMetadataApplicationConfig(), pipeline);
    return pipeline;
  }

  private static ServiceEntityInterface serviceOf(IngestionPipeline pipeline) {
    return Entity.getEntity(pipeline.getService(), "ingestionRunner", Include.NON_DELETED);
  }

  private void callDeploy(IngestionPipeline pipeline, ServiceEntityInterface service) {
    PipelineServiceClientResponse response = repository.deployIngestionPipeline(pipeline, service);
    if (response.getCode() != Response.Status.OK.getStatusCode()) {
      throw IngestionPipelineDeploymentException.byMessage(
          pipeline.getName(),
          DEPLOYMENT_ERROR,
          response.getReason(),
          response.getCode() == SERVICE_UNAVAILABLE.getStatusCode()
              ? SERVICE_UNAVAILABLE
              : Response.Status.BAD_REQUEST);
    }
  }

  // Only what the deploy decided: the deployed copy carries secrets, and an app's config for one
  // run, that must not leak into the stored pipeline.
  private void recordDeployed(IngestionPipeline deployed) {
    IngestionPipeline stored = repository.get(null, deployed.getId(), EMPTY_FIELDS);
    stored.setDeployed(true);
    stored.setEnableStreamableLogs(deployed.getEnableStreamableLogs());
    repository.createOrUpdate(null, stored, stored.getUpdatedBy());
  }

  // A run asked for again may have reported already, and its queued status would hide that.
  private void recordQueued(IngestionRun run) {
    if (run.id() != null && repository.getPipelineStatus(run.pipeline(), run.id()) == null) {
      repository.recordQueuedPipelineStatus(null, run.pipeline(), run.id());
    }
  }

  /**
   * How {@code run} ended: empty while it has reported no end, else whether it succeeded. A run
   * without an id is the pipeline's latest since {@code startedAt}.
   */
  public Optional<Boolean> outcome(IngestionRun run, long startedAt, long timeoutMillis) {
    Optional<PipelineStatus> status =
        run.id() == null
            ? latestSince(run.pipeline(), startedAt, timeoutMillis)
            : Optional.ofNullable(repository.getPipelineStatus(run.pipeline(), run.id()));
    return status.map(PipelineStatus::getPipelineState).flatMap(RunIngestionPipelineImpl::outcome);
  }

  private Optional<PipelineStatus> latestSince(
      String pipeline, long startedAt, long timeoutMillis) {
    List<PipelineStatus> statuses =
        repository.listPipelineStatus(pipeline, startedAt, startedAt + timeoutMillis).getData();
    return statuses.isEmpty() ? Optional.empty() : Optional.of(statuses.getLast());
  }

  static Optional<Boolean> outcome(PipelineStatusType state) {
    return switch (state) {
      case SUCCESS, PARTIAL_SUCCESS -> Optional.of(true);
      case FAILED, STOPPED -> Optional.of(false);
      case QUEUED, RUNNING -> Optional.empty();
    };
  }
}
