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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.assertNoOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitDescription;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitWorkflowInstanceOf;
import static org.openmetadata.it.tests.ChangeRequestITSupport.filterScopedTo;
import static org.openmetadata.it.tests.ChangeRequestITSupport.gatedGlossary;
import static org.openmetadata.it.tests.ChangeRequestITSupport.listTasks;
import static org.openmetadata.it.tests.ChangeRequestITSupport.openTaskFilters;
import static org.openmetadata.it.tests.ChangeRequestITSupport.patchDescription;
import static org.openmetadata.it.tests.ChangeRequestITSupport.resolve;
import static org.openmetadata.it.tests.ChangeRequestITSupport.suspendWorkflow;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ManagementService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;

/**
 * A workflow that is suspended or soft-deleted stops starting new runs, but the runs it already
 * started keep going: their open approval tasks can still be approved or rejected, a rejection
 * still rolls the edit back, a later stage still opens, and the run finishes.
 * ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started
 */
@Slf4j
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class WorkflowSuspendOpenTasksIT {

  // The test's own reviewer, who can do everything through a role of its own.
  private OwnedUser reviewer;

  @BeforeEach
  void createReviewer(TestNamespace ns) {
    reviewer = OwnedUser.createAllowAll(ns, "reviewer");
  }

  private static final String WORKFLOWS_PATH = "/v1/governance/workflowDefinitions";
  private static final String APPROVED_EDIT = "approved edit";
  private static final String PENDING_EDIT = "pending edit";
  private static final Duration TIMEOUT = Duration.ofMinutes(2);

  @Test
  void anOpenTaskOfACreateCycleIsApprovedAfterItsWorkflowIsSuspended(TestNamespace ns) {
    String name = ns.shortPrefix("suspendcreate" + UUID.randomUUID().toString().substring(0, 6));
    WorkflowDefinition workflow =
        deploy(ns, name, List.of("Created", "Updated"), List.of("Review"));
    Glossary glossary = createGlossary(ns, name);
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());

    suspendWorkflow(workflow);
    resolve(reviewer.client(), task.getId(), "approve", TaskResolutionType.Approved);

    awaitWorkflowInstanceOf(task, WorkflowStatus.FINISHED);
    assertTaskStatus(task, TaskEntityStatus.Approved);
    awaitStatus(glossary.getId(), EntityStatus.APPROVED);
  }

  @Test
  void anOpenTaskOfASuspendedWorkflowIsApprovedAndItsRunFinishes(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    Task task = openCycle(glossary, PENDING_EDIT);

    suspendWorkflow(workflow);
    resolve(reviewer.client(), task.getId(), "approve", TaskResolutionType.Approved);

    awaitWorkflowInstanceOf(task, WorkflowStatus.FINISHED);
    assertTaskStatus(task, TaskEntityStatus.Approved);
    awaitStatus(glossary.getId(), EntityStatus.APPROVED);
  }

  @Test
  void anOpenTaskOfASuspendedWorkflowIsRejectedAndTheEditRollsBack(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    approveCycle(glossary, APPROVED_EDIT);
    Task task = openCycle(glossary, PENDING_EDIT);

    suspendWorkflow(workflow);
    resolve(reviewer.client(), task.getId(), "reject", TaskResolutionType.Rejected);

    awaitWorkflowInstanceOf(task, WorkflowStatus.FINISHED);
    assertTaskStatus(task, TaskEntityStatus.Rejected);
    awaitDescription(glossary.getId(), APPROVED_EDIT, "the rejected edit rolls back");
  }

  @Test
  void aSuspendedWorkflowOpensTheNextStageOfARunItAlreadyStarted(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("StageOne", "StageTwo"));
    Task stageOne = openCycle(glossary, PENDING_EDIT);

    suspendWorkflow(workflow);
    resolve(reviewer.client(), stageOne.getId(), "approve", TaskResolutionType.Approved);
    Task stageTwo = awaitOtherOpenTask(glossary, stageOne);
    resolve(reviewer.client(), stageTwo.getId(), "approve", TaskResolutionType.Approved);

    awaitWorkflowInstanceOf(stageTwo, WorkflowStatus.FINISHED);
    awaitStatus(glossary.getId(), EntityStatus.APPROVED);
  }

  @Test
  void aSuspendedWorkflowStartsNoNewRunUntilItResumes(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    approveCycle(glossary, APPROVED_EDIT);

    suspendWorkflow(workflow);
    patchDescription(glossary.getId(), "edited while suspended");
    assertNoOpenApprovalTask(glossary.getFullyQualifiedName());

    changeState(workflow, "resume");
    patchDescription(glossary.getId(), "edited after resume");
    awaitOpenApprovalTask(glossary.getFullyQualifiedName());
  }

  @Test
  void anOpenTaskOfASoftDeletedWorkflowIsRejectedAndTheEditRollsBack(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    approveCycle(glossary, APPROVED_EDIT);
    Task task = openCycle(glossary, PENDING_EDIT);

    softDelete(workflow);
    resolve(reviewer.client(), task.getId(), "reject", TaskResolutionType.Rejected);

    assertTaskStatus(task, TaskEntityStatus.Rejected);
    awaitDescription(glossary.getId(), APPROVED_EDIT, "the rejected edit rolls back");
  }

  @Test
  void aSoftDeletedWorkflowOpensTheNextStageAndARestoreTakesNewRuns(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("StageOne", "StageTwo"));
    Task stageOne = openCycle(glossary, PENDING_EDIT);

    softDelete(workflow);
    resolve(reviewer.client(), stageOne.getId(), "approve", TaskResolutionType.Approved);
    Task stageTwo = awaitOtherOpenTask(glossary, stageOne);
    resolve(reviewer.client(), stageTwo.getId(), "approve", TaskResolutionType.Approved);
    awaitStatus(glossary.getId(), EntityStatus.APPROVED);

    patchDescription(glossary.getId(), "edited while deleted");
    assertNoOpenApprovalTask(glossary.getFullyQualifiedName());

    restore(workflow);
    patchDescription(glossary.getId(), "edited after restore");
    awaitOpenApprovalTask(glossary.getFullyQualifiedName());
  }

  // The restore follows the stored flag: a workflow suspended before its soft delete stays so.
  @Test
  void aWorkflowSuspendedBeforeItsSoftDeleteStaysSuspendedWhenRestored(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    openCycle(glossary, PENDING_EDIT);
    suspendWorkflow(workflow);

    softDelete(workflow);
    restore(workflow);

    assertTrue(WorkflowHandler.getInstance().isMainWorkflowSuspended(workflow.getName()));
  }

  // The REST trigger endpoint refuses a suspended workflow on its stored flag; the handler refuses
  // it too, for a periodic trigger's per entity type process as for any other.
  @Test
  void aManualStartOfASuspendedWorkflowIsRefused(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    suspendWorkflow(workflow);

    assertThrows(
        FlowableException.class,
        () -> WorkflowHandler.getInstance().triggerWorkflow(workflow.getName()));
    assertThrows(
        FlowableException.class,
        () ->
            WorkflowHandler.getInstance()
                .triggerByKey(
                    TriggerFactory.getTriggerWorkflowId(workflow.getName()),
                    UUID.randomUUID().toString(),
                    Map.of()));
  }

  // While suspended, the workflow's trigger takes none of the entity's events, so no run of the
  // workflow is recorded for them. A second, active workflow on the same events is the sync point:
  // each event is delivered to both, so once the active one has a run for the last edit the
  // suspended one has had both events too.
  @Test
  void aSuspendedWorkflowRecordsNoRunForTheEventsItIgnores(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    approveCycle(glossary, APPROVED_EDIT);
    suspendWorkflow(workflow);
    int runs = recordedRuns(workflow);
    WorkflowDefinition witness = deploy(ns, glossary, List.of("Review"));
    int witnessRuns = recordedRuns(witness);

    patchDescription(glossary.getId(), "first edit while suspended");
    patchDescription(glossary.getId(), "second edit while suspended");

    Awaitility.await("runs of " + witness.getName() + " for both edits")
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> recordedRuns(witness) >= witnessRuns + 2);
    Awaitility.await("no run recorded while " + workflow.getName() + " is suspended")
        .during(Duration.ofSeconds(3))
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> recordedRuns(workflow) == runs);
  }

  // With no run open a soft delete removes the deployment, as before; a restore deploys it again
  // and it takes new runs.
  @Test
  void aSoftDeleteWithNoOpenRunUndeploysAndARestoreDeploysAgain(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deploy(ns, glossary, List.of("Review"));
    approveCycle(glossary, APPROVED_EDIT);
    Awaitility.await("the approved run of " + workflow.getName() + " to end")
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> !WorkflowHandler.getInstance().hasOpenRuns(workflow.getName()));

    softDelete(workflow);
    assertFalse(WorkflowHandler.getInstance().isDeployed(workflow));

    restore(workflow);
    assertTrue(WorkflowHandler.getInstance().isDeployed(workflow));
    patchDescription(glossary.getId(), "edited after restore");
    awaitOpenApprovalTask(glossary.getFullyQualifiedName());
  }

  // Moving the timer makes it executable, so the async executor may run and delete it before this
  // thread does; losing that race means the tick already ran, which is all the test needs.
  private static void fireNow(Job timer) {
    ManagementService management = WorkflowHandler.getInstance().getManagementService();
    Job executable = management.moveTimerToExecutableJob(timer.getId());
    try {
      management.executeJob(executable.getId());
    } catch (FlowableOptimisticLockingException | FlowableObjectNotFoundException ranByExecutor) {
      log.debug("Timer {} was run by the async executor first", timer.getId());
    }
  }

  // A periodic trigger keeps its timer while its workflow is suspended; a tick fetches nothing, so
  // the main workflow never starts.
  @Test
  void aSuspendedPeriodicWorkflowStartsNothingWhenItsTimerFires(TestNamespace ns) {
    String name =
        "Wf" + ns.shortPrefix("suspendtick" + UUID.randomUUID().toString().substring(0, 6));
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            WORKFLOWS_PATH,
            JsonUtils.readValue(DAILY_WORKFLOW.formatted(name), CreateWorkflowDefinition.class));
    Awaitility.await("deployment of " + name)
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> !triggerTimers(name).isEmpty());
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "%s/name/%s/suspend".formatted(WORKFLOWS_PATH, name), null);
    long mainRunsBefore = mainRuns(name);

    for (Job timer : triggerTimers(name)) {
      fireNow(timer);
    }

    Awaitility.await("no main run of " + name)
        .during(Duration.ofSeconds(5))
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> mainRuns(name) == mainRunsBefore);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "%s/name/%s?hardDelete=true&recursive=true".formatted(WORKFLOWS_PATH, name),
            null);
  }

  private static int recordedRuns(WorkflowDefinition workflow) {
    String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=500"
                    .formatted(workflow.getName(), Long.MAX_VALUE),
                null);
    return JsonUtils.readTree(body).path("data").size();
  }

  private static List<Job> triggerTimers(String workflowName) {
    Set<String> triggerDefinitionIds =
        WorkflowHandler.getInstance()
            .getRepositoryService()
            .createProcessDefinitionQuery()
            .processDefinitionKeyLike(TriggerFactory.getTriggerWorkflowId(workflowName) + "%")
            .latestVersion()
            .list()
            .stream()
            .map(ProcessDefinition::getId)
            .collect(Collectors.toSet());
    return WorkflowHandler.getInstance()
        .getManagementService()
        .createTimerJobQuery()
        .list()
        .stream()
        .filter(job -> triggerDefinitionIds.contains(job.getProcessDefinitionId()))
        .toList();
  }

  private static long mainRuns(String workflowName) {
    return WorkflowHandler.getInstance()
        .getRuntimeService()
        .createProcessInstanceQuery()
        .processDefinitionKey(workflowName)
        .count();
  }

  private static final String DAILY_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Daily Workflow",
        "description": "A daily periodic batch",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["tag"],
            "schedule": {"scheduleTimeline": "Daily"},
            "batchSize": 10,
            "filters": "{}"
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [{"from": "start", "to": "end"}],
        "config": {"storeStageStatus": false}
      }
      """;

  private Glossary createGlossary(TestNamespace ns, String name) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(name)
            .withDescription("Glossary created under review")
            .withReviewers(List.of(reviewer.ref()));
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(create));
  }

  private static Task openCycle(Glossary glossary, String description) {
    patchDescription(glossary.getId(), description);
    return awaitOpenApprovalTask(glossary.getFullyQualifiedName());
  }

  // The reviewer's approval records an approved version for a later rejection to restore.
  private void approveCycle(Glossary glossary, String description) {
    Task task = openCycle(glossary, description);
    resolve(reviewer.client(), task.getId(), "approve", TaskResolutionType.Approved);
    awaitWorkflowInstanceOf(task, WorkflowStatus.FINISHED);
    awaitStatus(glossary.getId(), EntityStatus.APPROVED);
  }

  private static Task awaitOtherOpenTask(Glossary glossary, Task earlier) {
    Awaitility.await("next stage task for %s".formatted(glossary.getFullyQualifiedName()))
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> otherOpenTask(glossary, earlier) != null);
    Task next = otherOpenTask(glossary, earlier);
    assertNotEquals(earlier.getId(), next.getId());
    return next;
  }

  private static Task otherOpenTask(Glossary glossary, Task earlier) {
    return listTasks(openTaskFilters(glossary.getFullyQualifiedName())).stream()
        .filter(task -> !task.getId().equals(earlier.getId()))
        .findFirst()
        .orElse(null);
  }

  private static void assertTaskStatus(Task task, TaskEntityStatus expected) {
    Awaitility.await("task %s %s".formatted(task.getId(), expected))
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus()
                    == expected);
    assertEquals(
        expected, SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
  }

  private static void awaitStatus(UUID glossaryId, EntityStatus expected) {
    Awaitility.await("glossary %s %s".formatted(glossaryId, expected))
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                SdkClients.adminClient().glossaries().get(glossaryId.toString()).getEntityStatus()
                    == expected);
  }

  private static void changeState(WorkflowDefinition workflow, String action) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "%s/name/%s/%s".formatted(WORKFLOWS_PATH, workflow.getName(), action),
            null);
  }

  private static void softDelete(WorkflowDefinition workflow) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE, "%s/%s".formatted(WORKFLOWS_PATH, workflow.getId()), null);
  }

  private static void restore(WorkflowDefinition workflow) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "%s/restore".formatted(WORKFLOWS_PATH),
            new RestoreEntity().withId(workflow.getId()));
  }

  // Start -> In Review -> approval stages in order; approving the last one sets Approved, and
  // rejecting any stage rolls the entity back.
  private static WorkflowDefinition deploy(
      TestNamespace ns, Glossary glossary, List<String> stages) {
    return deploy(ns, glossary.getFullyQualifiedName(), List.of("Updated"), stages);
  }

  private static WorkflowDefinition deploy(
      TestNamespace ns, String glossaryFqn, List<String> events, List<String> stages) {
    String name =
        "Wf" + ns.shortPrefix("suspendrun" + UUID.randomUUID().toString().substring(0, 6));
    List<String> nodes = new ArrayList<>();
    List<String> edges = new ArrayList<>();
    nodes.add("{\"type\":\"startEvent\",\"subType\":\"startEvent\",\"name\":\"Start\"}");
    nodes.add(setStatus("SetInReview", "In Review", "global"));
    edges.add("{\"from\":\"Start\",\"to\":\"SetInReview\"}");
    String previous = "SetInReview";
    for (String stage : stages) {
      nodes.add(approval(stage));
      edges.add(
          previous.equals("SetInReview")
              ? "{\"from\":\"%s\",\"to\":\"%s\"}".formatted(previous, stage)
              : "{\"from\":\"%s\",\"to\":\"%s\",\"condition\":\"approve\"}"
                  .formatted(previous, stage));
      edges.add("{\"from\":\"%s\",\"to\":\"Rollback\",\"condition\":\"reject\"}".formatted(stage));
      previous = stage;
    }
    nodes.add(setStatus("SetApproved", "Approved", previous));
    nodes.add(
        "{\"type\":\"automatedTask\",\"subType\":\"rollbackEntityTask\",\"name\":\"Rollback\",\"config\":{},\"inputNamespaceMap\":{\"relatedEntity\":\"global\",\"updatedBy\":\"%s\"}}"
            .formatted(previous));
    nodes.add("{\"type\":\"endEvent\",\"subType\":\"endEvent\",\"name\":\"ApprovedEnd\"}");
    nodes.add("{\"type\":\"endEvent\",\"subType\":\"endEvent\",\"name\":\"RejectedEnd\"}");
    edges.add(
        "{\"from\":\"%s\",\"to\":\"SetApproved\",\"condition\":\"approve\"}".formatted(previous));
    edges.add("{\"from\":\"SetApproved\",\"to\":\"ApprovedEnd\"}");
    edges.add("{\"from\":\"Rollback\",\"to\":\"RejectedEnd\"}");
    String json =
        """
        {"name":"%s","displayName":"%s","description":"Suspended workflow keeps its open runs",
         "config":{"storeStageStatus":true},
         "trigger":{"type":"eventBasedEntity","config":{"entityTypes":["%s"],"events":%s,
           "exclude":["entityStatus"],"include":[],"filter":%s},"output":["relatedEntity","updatedBy"]},
         "nodes":[%s],"edges":[%s]}
        """
            .formatted(
                name,
                name,
                Entity.GLOSSARY,
                JsonUtils.pojoToJson(events),
                filterScopedTo(glossaryFqn),
                String.join(",", nodes),
                String.join(",", edges));
    CreateWorkflowDefinition request = JsonUtils.readValue(json, CreateWorkflowDefinition.class);
    return ns.trackRoot(
        Entity.WORKFLOW_DEFINITION, SdkClients.adminClient().workflowDefinitions().create(request));
  }

  private static String approval(String stage) {
    return """
        {"type":"userTask","subType":"userApprovalTask","name":"%s",
         "config":{"assignees":{"addReviewers":true,"addOwners":false,"candidates":[]},
           "approvalThreshold":1,"rejectionThreshold":1,"stageId":"%s","stageDisplayName":"%s",
           "taskStatus":"Open"},
         "inputNamespaceMap":{"relatedEntity":"global"},"output":["updatedBy"]}
        """
        .formatted(stage, stage.toLowerCase(), stage);
  }

  private static String setStatus(String name, String value, String updatedByNamespace) {
    return "{\"type\":\"automatedTask\",\"subType\":\"setEntityAttributeTask\",\"name\":\"%s\",\"config\":{\"fieldName\":\"status\",\"fieldValue\":\"%s\"},\"inputNamespaceMap\":{\"relatedEntity\":\"global\",\"updatedBy\":\"%s\"}}"
        .formatted(name, value, updatedByNamespace);
  }
}
