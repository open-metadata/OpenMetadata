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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitWorkflowInstanceOf;
import static org.openmetadata.it.tests.ChangeRequestITSupport.gatedGlossary;
import static org.openmetadata.it.tests.ChangeRequestITSupport.patchDescription;
import static org.openmetadata.it.tests.ChangeRequestITSupport.resolve;
import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.awaitility.Awaitility;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkContext;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProvider;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProviderRegistry;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkResult;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitLoopUpgrade;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitLoopUpgrade.Moved;
import org.openmetadata.service.governance.workflows.flowable.MainWorkflow;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;

/**
 * The {@code migrate} command deploys a workflow whose open runs were started before its nodes
 * waited on a timer, and moves those runs onto that version. The test deploys the diagram such a
 * workflow had: its sink ends right after one pass, and a timer the new diagram does not have sits
 * before it. One run waits for a person's approval, at a node both diagrams share, so it moves; the
 * other sits at that timer, so it cannot, and fails at its sink once the timer fires.
 *
 * <p>Runs alone because it registers a sink provider in the server's {@link SinkProviderRegistry},
 * a singleton keyed by sink type, as {@link WorkflowSinkTaskIT} does.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class WorkflowWaitLoopUpgradeIT {
  private static final String SINK_TYPE = BaseWorkflowDefinitionIT.BLOCKING_SINK_TYPE;
  private static final String SINK = "Publish";
  private static final String LEGACY_PAUSE = SINK + ".legacyPause";
  private static final Duration TIMEOUT = Duration.ofMinutes(2);

  private OwnedUser reviewer;

  @BeforeEach
  void createReviewer(TestNamespace ns) {
    reviewer = OwnedUser.createAllowAll(ns, "reviewer");
  }

  @Test
  void runsOpenAtTheUpgradeMoveToTheDiagramWhoseNodesWait(TestNamespace ns) {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it".formatted(SINK_TYPE));
    CapturingSink sink = new CapturingSink();
    registry.register(SINK_TYPE, config -> sink);
    try {
      Glossary movable = gatedGlossary(ns, reviewer.ref());
      Glossary stuck = gatedGlossary(ns, reviewer.ref());
      WorkflowDefinition workflow = deploy(ns, movable, stuck);
      String oldVersion = deployDiagramBeforeTheWait(workflow);

      Task stuckTask = openCycle(stuck);
      resolve(reviewer.client(), stuckTask.getId(), "approve", TaskResolutionType.Approved);
      String stuckRun = awaitRunAt(workflow, LEGACY_PAUSE);
      Task movableTask = openCycle(movable);
      String movableRun = otherRun(workflow, stuckRun);
      assertEquals(oldVersion, versionOf(stuckRun));
      assertEquals(oldVersion, versionOf(movableRun));

      assertEquals(new Moved(1, 1), migrate(workflow));
      String latest = latestVersion(workflow);
      assertNotEquals(oldVersion, latest);
      assertEquals(latest, versionOf(movableRun));
      assertEquals(oldVersion, versionOf(stuckRun));
      assertEquals(new Moved(0, 1), migrate(workflow), "a second migrate moves nothing new");
      assertEquals(latest, latestVersion(workflow), "a second migrate deploys nothing");

      fireNow(legacyPauseOf(stuckRun));
      WorkflowInstance failed = awaitEnded(workflow, stuckTask.getWorkflowInstanceId());
      assertEquals(WorkflowStatus.EXCEPTION, failed.getStatus(), failed.toString());
      assertTrue(String.valueOf(failed.getException()).contains("run it again"), failed.toString());

      resolve(reviewer.client(), movableTask.getId(), "approve", TaskResolutionType.Approved);
      awaitWorkflowInstanceOf(movableTask, WorkflowStatus.FINISHED);
      assertEquals(List.of(movable.getFullyQualifiedName()), sink.writtenFqns());
    } finally {
      registry.unregister(SINK_TYPE);
    }
  }

  private static WorkflowInstance awaitEnded(WorkflowDefinition workflow, UUID instanceId) {
    Awaitility.await("workflow instance %s ends".formatted(instanceId))
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> instance(workflow, instanceId).getStatus() != WorkflowStatus.RUNNING);
    return instance(workflow, instanceId);
  }

  private static WorkflowInstance instance(WorkflowDefinition workflow, UUID instanceId) {
    String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
                    .formatted(workflow.getName(), Long.MAX_VALUE),
                null);
    return JsonUtils.readObjects(
            JsonUtils.readTree(body).path("data").toString(), WorkflowInstance.class)
        .stream()
        .filter(instance -> instanceId.equals(instance.getId()))
        .findFirst()
        .orElseThrow();
  }

  private static Task openCycle(Glossary glossary) {
    patchDescription(glossary.getId(), "edited before the upgrade");
    return awaitOpenApprovalTask(glossary.getFullyQualifiedName());
  }

  /** What the {@code migrate} command does for this workflow. */
  private static Moved migrate(WorkflowDefinition workflow) {
    return WaitLoopUpgrade.moveOpenRuns(WorkflowHandler.getInstance(), List.of(stored(workflow)));
  }

  /**
   * Deploys the workflow's diagram as it was before its sink waited: the sink's step ends the node
   * after one pass, with no timer back to it, and a timer of its own sits before the step.
   */
  private static String deployDiagramBeforeTheWait(WorkflowDefinition workflow) {
    MainWorkflow main = new Workflow(stored(workflow)).getMainWorkflow();
    BpmnModel model = main.getModel();
    SubProcess node = (SubProcess) model.getMainProcess().getFlowElement(SINK);
    ServiceTask step = only(node, ServiceTask.class);
    StartEvent start = only(node, StartEvent.class);
    node.removeFlowElement(getFlowableElementId(SINK, "failed"));
    EndEvent end = only(node, EndEvent.class);
    node.removeFlowElement(only(node, IntermediateCatchEvent.class).getId());
    node.getFlowElements().removeIf(SequenceFlow.class::isInstance);
    step.setAsynchronous(false);
    step.setAsynchronousLeave(false);
    node.addFlowElement(legacyPause());
    node.addFlowElement(new SequenceFlow(start.getId(), LEGACY_PAUSE));
    node.addFlowElement(new SequenceFlow(LEGACY_PAUSE, step.getId()));
    node.addFlowElement(new SequenceFlow(step.getId(), end.getId()));
    Workflow.fitSequenceFlowIds(model);
    byte[] bpmn = new BpmnXMLConverter().convertToXML(model);
    RepositoryService repository = WorkflowHandler.getInstance().getRepositoryService();
    Deployment deployment =
        UnitOfWork.run(
            () ->
                repository
                    .createDeployment()
                    .addBytes("%s-workflow.bpmn20.xml".formatted(main.getWorkflowName()), bpmn)
                    .name(main.getWorkflowName())
                    .deploy());
    return repository
        .createProcessDefinitionQuery()
        .deploymentId(deployment.getId())
        .singleResult()
        .getId();
  }

  private static <T extends FlowElement> T only(SubProcess node, Class<T> type) {
    List<T> matches =
        node.getFlowElements().stream().filter(type::isInstance).map(type::cast).toList();
    assertEquals(1, matches.size(), "one " + type.getSimpleName() + " in " + node.getId());
    return matches.getFirst();
  }

  private static IntermediateCatchEvent legacyPause() {
    TimerEventDefinition hour = new TimerEventDefinition();
    hour.setTimeDuration("PT1H");
    IntermediateCatchEvent pause = new IntermediateCatchEvent();
    pause.setId(LEGACY_PAUSE);
    pause.addEventDefinition(hour);
    return pause;
  }

  private static String awaitRunAt(WorkflowDefinition workflow, String activityId) {
    Awaitility.await("a run of %s at %s".formatted(workflow.getName(), activityId))
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> !executionsAt(workflow, activityId).isEmpty());
    return executionsAt(workflow, activityId).getFirst().getProcessInstanceId();
  }

  private static List<Execution> executionsAt(WorkflowDefinition workflow, String activityId) {
    return WorkflowHandler.getInstance()
        .getRuntimeService()
        .createExecutionQuery()
        .processDefinitionKey(workflow.getFullyQualifiedName())
        .activityId(activityId)
        .list();
  }

  private static String otherRun(WorkflowDefinition workflow, String run) {
    List<String> others =
        WorkflowHandler.getInstance()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processDefinitionKey(workflow.getFullyQualifiedName())
            .list()
            .stream()
            .map(ProcessInstance::getId)
            .filter(id -> !id.equals(run))
            .toList();
    assertEquals(1, others.size(), others.toString());
    return others.getFirst();
  }

  private static String versionOf(String run) {
    return WorkflowHandler.getInstance()
        .getRuntimeService()
        .createProcessInstanceQuery()
        .processInstanceId(run)
        .singleResult()
        .getProcessDefinitionId();
  }

  private static String latestVersion(WorkflowDefinition workflow) {
    return WorkflowHandler.getInstance()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKey(workflow.getFullyQualifiedName())
        .latestVersion()
        .singleResult()
        .getId();
  }

  private static Job legacyPauseOf(String run) {
    return WorkflowHandler.getInstance()
        .getManagementService()
        .createTimerJobQuery()
        .processInstanceId(run)
        .list()
        .stream()
        .filter(job -> LEGACY_PAUSE.equals(job.getElementId()))
        .findFirst()
        .orElseThrow();
  }

  // The async executor runs the job; running it here too races the executor for the same run.
  private static void fireNow(Job timer) {
    WorkflowHandler.getInstance().getManagementService().moveTimerToExecutableJob(timer.getId());
  }

  private static WorkflowDefinition stored(WorkflowDefinition workflow) {
    return ((WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION))
        .findByName(workflow.getName(), Include.NON_DELETED, false);
  }

  /** Start -> Review -> (approve) Publish -> Published, (reject) Rejected; only the two glossaries. */
  private static WorkflowDefinition deploy(TestNamespace ns, Glossary first, Glossary second) {
    String name = "Wf" + ns.shortPrefix("runmigration");
    String filter =
        JsonUtils.pojoToJson(
            Map.of(
                Entity.GLOSSARY,
                "{\"and\":[{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]},{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}]}"
                    .formatted(first.getFullyQualifiedName(), second.getFullyQualifiedName())));
    String json =
        """
        {"name":"%1$s","displayName":"%1$s","description":"Open runs move at the upgrade",
         "config":{"storeStageStatus":true},
         "trigger":{"type":"eventBasedEntity","config":{"entityTypes":["glossary"],
           "events":["Updated"],"exclude":["entityStatus"],"include":[],"filter":%2$s},
           "output":["relatedEntity","updatedBy"]},
         "nodes":[
           {"type":"startEvent","subType":"startEvent","name":"Start"},
           {"type":"userTask","subType":"userApprovalTask","name":"Review",
            "config":{"assignees":{"addReviewers":true,"addOwners":false,"candidates":[]},
              "approvalThreshold":1,"rejectionThreshold":1,"stageId":"review",
              "stageDisplayName":"Review","taskStatus":"Open"},
            "inputNamespaceMap":{"relatedEntity":"global"},"output":["updatedBy"]},
           {"type":"automatedTask","subType":"sinkTask","name":"%3$s",
            "config":{"sinkType":"%4$s","sinkConfig":{"endpoint":"http://127.0.0.1:9/unused"}},
            "inputNamespaceMap":{"relatedEntity":"global"}},
           {"type":"endEvent","subType":"endEvent","name":"Published"},
           {"type":"endEvent","subType":"endEvent","name":"Rejected"}],
         "edges":[
           {"from":"Start","to":"Review"},
           {"from":"Review","to":"%3$s","condition":"approve"},
           {"from":"Review","to":"Rejected","condition":"reject"},
           {"from":"%3$s","to":"Published"}]}
        """
            .formatted(name, filter, SINK, SINK_TYPE);
    CreateWorkflowDefinition request = JsonUtils.readValue(json, CreateWorkflowDefinition.class);
    return ns.trackRoot(
        Entity.WORKFLOW_DEFINITION, SdkClients.adminClient().workflowDefinitions().create(request));
  }

  /** Records the fully qualified name of every entity the sink is asked to write. */
  private static final class CapturingSink implements SinkProvider {
    private final Queue<String> written = new ConcurrentLinkedQueue<>();

    List<String> writtenFqns() {
      return List.copyOf(written);
    }

    @Override
    public String getSinkType() {
      return SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      List<String> fqns = entities.stream().map(EntityInterface::getFullyQualifiedName).toList();
      written.addAll(fqns);
      return SinkResult.builder()
          .success(true)
          .syncedCount(entities.size())
          .syncedEntities(fqns)
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }
}
