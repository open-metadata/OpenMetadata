/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static jakarta.ws.rs.core.Response.Status.SERVICE_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.flowable.job.api.Job;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.JdbiSqlLoggerRegistry;
import org.openmetadata.it.util.JdbiSqlLoggerRegistry.Registration;
import org.openmetadata.it.util.NoOutsideCallsUnderLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlFailureProbe;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.clients.pipeline.MeteredPipelineServiceClient;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.clients.pipeline.noop.NoopClient;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;

/**
 * The node that creates an agent and runs it, against a pipeline service that starts each run id
 * once, as Airflow and Kubernetes do. A run that OpenMetadata asks for twice, because its
 * transaction was replayed or the answer never arrived, is one run; and the pipeline service only
 * ever hears of an agent that is saved, so a rollback leaves nothing scheduled there.
 *
 * <p>Runs alone because it replaces the pipeline service client of the whole server.
 */
@Tag(TestLane.SERIAL)
@ExtendWith({TestNamespaceExtension.class, NoOutsideCallsUnderLock.class})
class WorkflowPipelineNodeIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(2);

  @AfterEach
  void restoreClient() {
    useClient(PipelineServiceClientFactory.getPipelineServiceClient());
  }

  @Test
  void aDeadlockAfterTheRunStartedStartsNoSecondRun(TestNamespace ns) {
    Jdbi jdbi = Entity.getJdbi();
    AtomicReference<SqlFailureProbe> deadlock = new AtomicReference<>();
    // Armed on the thread that asked for the run, which is about to write its result.
    Runnable failTheNextWrite =
        () ->
            deadlock.set(
                new SqlFailureProbe(
                    jdbi, "update ingestion_pipeline_entity", SqlFailureProbe.deadlock()));
    // A connection hears only listeners of a registry that was in place when it was opened.
    try (Registration open = JdbiSqlLoggerRegistry.register(jdbi, SqlLogger.NOP_SQL_LOGGER)) {
      WorkflowRun run = start(ns, failTheNextWrite);
      run.awaitAsked(2);
      assertTrue(deadlock.get().injected());
      run.finishes();
    } finally {
      Optional.ofNullable(deadlock.get()).ifPresent(SqlFailureProbe::close);
    }
  }

  @Test
  void aRunWhoseAnswerWasLostIsNotStartedAgain(TestNamespace ns) {
    Runnable loseTheAnswer =
        () -> {
          throw IngestionPipelineDeploymentException.byMessage(
              "agent", "trigger", "request timed out", SERVICE_UNAVAILABLE);
        };
    WorkflowRun run = start(ns, loseTheAnswer);
    run.awaitAsked(1);
    run.fireTimer();
    run.awaitAsked(2);
    run.finishes();
  }

  private static WorkflowRun start(TestNamespace ns, Runnable afterFirstStart) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    OncePerRunId runner = new OncePerRunId(service.getName(), afterFirstStart);
    // Wrapped as the server wraps its own client, which notes a call made while locks are held.
    useClient(new MeteredPipelineServiceClient(runner));
    WorkflowDefinition workflow = deploy(ns);
    WorkflowHandler.getInstance()
        .triggerByKey(
            getTriggerWorkflowId(workflow.getFullyQualifiedName()),
            UUID.randomUUID().toString(),
            Map.of(
                getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
                "<#E::%s::%s>"
                    .formatted(Entity.DATABASE_SERVICE, service.getFullyQualifiedName())));
    return new WorkflowRun(workflow, runner);
  }

  private static void useClient(PipelineServiceClientInterface client) {
    WorkflowHandler.getInstance().setPipelineServiceClient(client);
    ((IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE))
        .setPipelineServiceClient(client);
  }

  private static WorkflowDefinition deploy(TestNamespace ns) {
    String json =
        """
        {"name":"%1$s","displayName":"%1$s","description":"Creates and runs an agent",
         "config":{"storeStageStatus":true},
         "trigger":{"type":"noOp","output":["relatedEntity"]},
         "nodes":[
           {"type":"startEvent","subType":"startEvent","name":"Start"},
           {"type":"automatedTask","subType":"createAndRunIngestionPipelineTask","name":"Ingest",
            "config":{"pipelineType":"metadata","waitForCompletion":true,"timeoutSeconds":600},
            "inputNamespaceMap":{"relatedEntity":"global"}},
           {"type":"endEvent","subType":"endEvent","name":"Ingested"},
           {"type":"endEvent","subType":"endEvent","name":"Failed"}],
         "edges":[
           {"from":"Start","to":"Ingest"},
           {"from":"Ingest","to":"Ingested","condition":"success"},
           {"from":"Ingest","to":"Failed","condition":"failure"}]}
        """
            .formatted("Wf" + ns.shortPrefix("pipelinenode"));
    return ns.trackRoot(
        Entity.WORKFLOW_DEFINITION,
        SdkClients.adminClient()
            .workflowDefinitions()
            .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
  }

  private record WorkflowRun(WorkflowDefinition workflow, OncePerRunId runner) {

    void awaitAsked(int times) {
      await("the run is asked for %d times".formatted(times), () -> runner.asked.size() == times);
    }

    /** Reports the one run as successful, as an agent does, and expects the workflow to end so. */
    void finishes() {
      awaitTimer();
      assertEquals(1, runner.started.size(), "runs started");
      assertEquals(runner.started, Set.copyOf(runner.asked), "every ask names the same run");
      assertEquals(Set.of(true), Set.copyOf(runner.savedWhenDeployed), "saved before deployed");
      IngestionPipeline agent =
          SdkClients.adminClient().ingestionPipelines().getByName(runner.pipelines.getFirst());
      assertTrue(agent.getDeployed(), "the agent is recorded as deployed");

      report(agent, runner.asked.getFirst());
      fireTimer();
      await("the workflow finishes", () -> status() == WorkflowStatus.FINISHED);
      assertEquals(2, runner.asked.size(), "a started run is not asked for again");
    }

    private static void report(IngestionPipeline agent, String runId) {
      SdkClients.adminClient()
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/services/ingestionPipelines/%s/pipelineStatus"
                  .formatted(agent.getFullyQualifiedName()),
              new PipelineStatus()
                  .withPipelineState(PipelineStatusType.SUCCESS)
                  .withRunId(runId)
                  .withTimestamp(System.currentTimeMillis()),
              PipelineStatus.class);
    }

    // The async executor runs the job; running it here too races the executor for the same run.
    void fireTimer() {
      WorkflowHandler.getInstance()
          .getManagementService()
          .moveTimerToExecutableJob(awaitTimer().getId());
    }

    private Job awaitTimer() {
      await("the node waits on its timer", () -> !timers().isEmpty());
      return timers().getFirst();
    }

    private List<Job> timers() {
      return WorkflowHandler.getInstance()
          .getRuntimeService()
          .createProcessInstanceQuery()
          .processDefinitionKey(workflow.getFullyQualifiedName())
          .list()
          .stream()
          .flatMap(
              process ->
                  WorkflowHandler.getInstance()
                      .getManagementService()
                      .createTimerJobQuery()
                      .processInstanceId(process.getId())
                      .list()
                      .stream())
          .toList();
    }

    private WorkflowStatus status() {
      String body =
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d"
                      .formatted(workflow.getName(), Long.MAX_VALUE),
                  null);
      List<WorkflowInstance> instances =
          JsonUtils.readObjects(
              JsonUtils.readTree(body).path("data").toString(), WorkflowInstance.class);
      assertEquals(1, instances.size(), body);
      return instances.getFirst().getStatus();
    }

    private static void await(String what, Callable<Boolean> condition) {
      Awaitility.await(what).atMost(TIMEOUT).pollInterval(Duration.ofMillis(500)).until(condition);
    }
  }

  /** Starts a run id once and answers the next asks for it as started, for one service's agent. */
  private static final class OncePerRunId extends NoopClient {
    private final String service;
    private final Runnable afterFirstStart;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final Set<String> started = ConcurrentHashMap.newKeySet();
    private final List<String> pipelines = new CopyOnWriteArrayList<>();
    private final List<Boolean> savedWhenDeployed = new CopyOnWriteArrayList<>();

    OncePerRunId(String service, Runnable afterFirstStart) {
      super(new PipelineServiceClientConfiguration());
      this.service = service;
      this.afterFirstStart = afterFirstStart;
    }

    @Override
    public PipelineServiceClientResponse deployPipeline(
        IngestionPipeline pipeline, ServiceEntityInterface owner) {
      if (service.equals(owner.getName())) {
        pipelines.add(pipeline.getFullyQualifiedName());
        savedWhenDeployed.add(isCommitted(pipeline));
      }
      return ok();
    }

    // Another thread has another connection, which sees only what is committed.
    private static boolean isCommitted(IngestionPipeline pipeline) {
      return CompletableFuture.supplyAsync(
              () ->
                  TestSuiteBootstrap.getJdbi()
                      .withHandle(
                          handle ->
                              handle
                                      .createQuery(
                                          "SELECT count(*) FROM ingestion_pipeline_entity WHERE id = :id")
                                      .bind("id", pipeline.getId().toString())
                                      .mapTo(Integer.class)
                                      .one()
                                  == 1))
          .join();
    }

    @Override
    public PipelineServiceClientResponse runPipelineWithOptions(
        IngestionPipeline pipeline, ServiceEntityInterface owner, RunOptions options) {
      String runId = options.runId();
      if (service.equals(owner.getName())) {
        asked.add(runId);
        if (started.add(runId) && started.size() == 1) {
          afterFirstStart.run();
        }
      }
      return ok().withRunId(runId);
    }

    private PipelineServiceClientResponse ok() {
      return new PipelineServiceClientResponse().withCode(200).withPlatform(getPlatform());
    }
  }
}
