/*
 *  Copyright 2025 Collate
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
package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mockStatic;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.SetEntityAttributeTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;

/**
 * Graph-structure validation of {@link WorkflowDefinitionRepository}. Regression guard for the
 * incident-task flakiness: {@code TestCaseResolutionTaskWorkflow} is a state machine with legitimate
 * cycles (New-&gt;Ack-&gt;New, Assigned self-reassign), so it must validate successfully — the old
 * cycle-rejecting check refused to deploy it on a fresh DB, stranding every incident task.
 */
class WorkflowDefinitionGraphValidationTest {

  private static final String INCIDENT_WORKFLOW =
      "json/data/governance/workflows/TestCaseResolutionTaskWorkflow.json";
  private static final String METRIC_APPROVAL_WORKFLOW =
      "json/data/governance/workflows/MetricApprovalWorkflow.json";
  private static final String RECOGNIZER_FEEDBACK_WORKFLOW =
      "json/data/governance/workflows/RecognizerFeedbackReviewWorkflow.json";

  @Test
  void cyclicStateMachineWorkflowPassesGraphValidation() throws Exception {
    WorkflowDefinition workflow = loadWorkflow(INCIDENT_WORKFLOW);

    boolean hasBackEdge =
        workflow.getEdges().stream()
            .anyMatch(e -> "AckStage".equals(e.getFrom()) && "NewStage".equals(e.getTo()));
    assertTrue(hasBackEdge, "fixture must contain the legitimate Ack->New back edge (a cycle)");

    assertDoesNotThrow(
        () -> validateGraph(workflow), "cycles are valid in workflow state machines");
  }

  @Test
  void incidentSeedLetsAssignedIncidentReturnToNew() throws Exception {
    WorkflowDefinition workflow = loadWorkflow(INCIDENT_WORKFLOW);

    assertEdge(workflow, "AssignedStage", "NewStage", "new");
    assertDoesNotThrow(() -> validateGraph(workflow));
  }

  @Test
  void incidentSeedLetsAssignedIncidentReturnToAcknowledged() throws Exception {
    WorkflowDefinition workflow = loadWorkflow(INCIDENT_WORKFLOW);

    assertEdge(workflow, "AssignedStage", "AckStage", "ack");
    assertDoesNotThrow(() -> validateGraph(workflow));
  }

  /**
   * A userApprovalTask node with expiryTimer.transitionId set emits an outgoing edge condition
   * named after that transitionId when the boundary timer fires. The validator must treat that
   * transitionId as a declared transition so the edge condition doesn't fail the
   * "conditions not declared in transitionMetadata" check.
   */
  @Test
  void expiryTimerTransitionIdCountsAsDeclaredTransition() throws Exception {
    WorkflowDefinition workflow =
        JsonUtils.readValue(EXPIRY_TIMER_WORKFLOW_JSON, WorkflowDefinition.class);
    assertDoesNotThrow(
        () -> validateGraph(workflow),
        "expiryTimer.transitionId should be treated as a declared transition");
  }

  @Test
  void metricApprovalWorkflowSeedPassesGraphValidation() throws Exception {
    WorkflowDefinition workflow = loadWorkflow(METRIC_APPROVAL_WORKFLOW);

    assertDoesNotThrow(
        () -> validateGraph(workflow),
        "the shipped Metric approval workflow must be deployable during seed bootstrap");
    assertTrue(
        workflow.getNodes().stream()
            .anyMatch(node -> "rollbackEntityTask".equals(node.getSubType())),
        "update rejection must retain the rollback task");
    assertEdge(workflow, "ApproveMetric", "SetMetricStatusToRejected", "reject");
    assertEdge(workflow, "ApprovalForUpdates", "RollbackMetricChanges", "reject");

    WorkflowNodeDefinitionInterface rejectionNode =
        workflow.getNodes().stream()
            .filter(node -> "SetMetricStatusToRejected".equals(node.getName()))
            .findFirst()
            .orElseThrow();
    SetEntityAttributeTaskDefinition rejectionTask =
        assertInstanceOf(SetEntityAttributeTaskDefinition.class, rejectionNode);
    assertEquals("status", rejectionTask.getConfig().getFieldName());
    assertEquals("Rejected", rejectionTask.getConfig().getFieldValue());
  }

  @Test
  void enforceModeAcceptsOneApprovalTask() {
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(approvalNode("Review", "")),
            List.of(
                edge("Start", "Review", null),
                edge("Review", "End", "approve"),
                edge("Review", "End", "reject")));
    assertDoesNotThrow(() -> validate("validateEnforceMode", workflow));
    assertDoesNotThrow(() -> validate("validateConditionalTasks", workflow));
  }

  /**
   * Regression guard for the recognizer-feedback NPE: a recognizer-feedback node deployed without
   * an {@code inputNamespaceMap} reads a {@code null} feedback variable at runtime and (before the
   * delegate null-guard) NPE'd. {@code validateRecognizerFeedbackInputNamespaceMap} rejects this
   * state at deploy time with a descriptive error pointing at the node and the missing mapping.
   */
  @Test
  void recognizerFeedbackNodeWithoutInputNamespaceMap_isRejected() {
    WorkflowDefinition workflow =
        recognizerFeedbackWorkflow(
            List.of(
                """
            {"type": "automatedTask", "subType": "applyRecognizerFeedbackTask",
             "name": "ApplyApprovedFeedback"}
            """),
            List.of(
                edge("FeedbackSubmitted", "ApplyApprovedFeedback", null),
                edge("ApplyApprovedFeedback", "FeedbackApplied", null)));

    BadRequestException error =
        assertThrows(
            BadRequestException.class,
            () -> validate("validateRecognizerFeedbackInputNamespaceMap", workflow));
    assertTrue(
        error.getMessage().contains("ApplyApprovedFeedback"),
        "error should name the offending node: " + error.getMessage());
    assertTrue(
        error.getMessage().contains("inputNamespaceMap"),
        "error should mention inputNamespaceMap: " + error.getMessage());
    assertTrue(
        error.getMessage().contains("recognizerFeedback"),
        "error should name the input that was left unresolved: " + error.getMessage());
  }

  /** The same check applies to the user-task subType (whose delegate also derefs feedback). */
  @Test
  void recognizerFeedbackApprovalUserTaskWithoutInputNamespaceMap_isRejected() {
    WorkflowDefinition workflow =
        recognizerFeedbackWorkflow(
            List.of(
                """
            {"type": "userTask", "subType": "createRecognizerFeedbackApprovalTask",
             "name": "ReviewFeedback",
             "config": {"assignees": {"addReviewers": true},
                        "approvalThreshold": 1, "rejectionThreshold": 1}}
            """),
            List.of(
                edge("FeedbackSubmitted", "ReviewFeedback", null),
                edge("ReviewFeedback", "FeedbackApplied", null)));

    BadRequestException error =
        assertThrows(
            BadRequestException.class,
            () -> validate("validateRecognizerFeedbackInputNamespaceMap", workflow));
    assertTrue(
        error.getMessage().contains("ReviewFeedback"),
        "error should name the offending node: " + error.getMessage());
    assertTrue(
        error.getMessage().contains("inputNamespaceMap"),
        "error should mention inputNamespaceMap: " + error.getMessage());
  }

  /**
   * The check is scoped: nodes whose delegates null-guard their optional inputs (e.g. setEntityAttributeTask,
   * whose {@code updatedBy} delegates to "governance-bot") continue to deploy without an entry for
   * that optional input. They must not be rejected by the recognizer-feedback tightening.
   */
  @Test
  void nonRecognizerFeedbackNodes_passValidationWithoutInputNamespaceMap() {
    String nonInputNode =
        """
        {"type": "startEvent", "subType": "startEvent", "name": "ExtraStart"}
        """;
    WorkflowDefinition workflow =
        recognizerFeedbackWorkflow(
            List.of(
                """
            {"type": "automatedTask", "subType": "applyRecognizerFeedbackTask",
             "name": "ApplyApprovedFeedback",
             "inputNamespaceMap": {"relatedEntity": "global",
                                   "updatedBy": "global",
                                   "triggeringObjectId": "global",
                                   "recognizerFeedback": "global"}}
            """,
                nonInputNode),
            List.of(
                edge("FeedbackSubmitted", "ApplyApprovedFeedback", null),
                edge("ApplyApprovedFeedback", "ExtraStart", null),
                edge("ExtraStart", "FeedbackApplied", null)));

    assertDoesNotThrow(() -> validate("validateRecognizerFeedbackInputNamespaceMap", workflow));
  }

  /**
   * The shipped {@code RecognizerFeedbackReviewWorkflow} declares an input and an inputNamespaceMap
   * on every recognizer-feedback node, so the new check must not reject the seed during bootstrap.
   */
  @Test
  void recognizerFeedbackSeedWorkflow_passesInputNamespaceMappingValidation() throws Exception {
    WorkflowDefinition workflow = loadWorkflow(RECOGNIZER_FEEDBACK_WORKFLOW);
    assertTrue(
        workflow.getNodes().stream()
            .anyMatch(
                n ->
                    n.getInput() != null
                        && !n.getInput().isEmpty()
                        && n.getInputNamespaceMap() != null),
        "fixture must include at least one node that declares both input and inputNamespaceMap");
    assertDoesNotThrow(
        () -> validate("validateRecognizerFeedbackInputNamespaceMap", workflow),
        "the shipped RecognizerFeedbackReviewWorkflow must remain deployable after the validator tightening");
  }

  @Test
  void enforceModeAcceptsApprovalTasksOnSeparateBranches() {
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(checkNode("Route"), approvalNode("ReviewA", ""), approvalNode("ReviewB", "")),
            List.of(
                edge("Start", "Route", null),
                edge("Route", "ReviewA", "true"),
                edge("Route", "ReviewB", "false"),
                edge("ReviewA", "End", "approve"),
                edge("ReviewA", "End", "reject"),
                edge("ReviewB", "End", "approve"),
                edge("ReviewB", "End", "reject")));
    assertDoesNotThrow(() -> validate("validateEnforceMode", workflow));
  }

  @Test
  void enforceModeRefusesTwoApprovalTasksOnOnePath() {
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(approvalNode("First", ""), checkNode("Route"), approvalNode("Second", "")),
            List.of(
                edge("Start", "First", null),
                edge("First", "Route", "approve"),
                edge("First", "End", "reject"),
                edge("Route", "Second", "true"),
                edge("Route", "End", "false"),
                edge("Second", "End", "approve"),
                edge("Second", "End", "reject")));
    BadRequestException error =
        assertThrows(BadRequestException.class, () -> validate("validateEnforceMode", workflow));
    assertTrue(error.getMessage().contains("on the same path"), error.getMessage());
  }

  @Test
  void enforceModeRefusesAPathThatSkipsTheApprovalTask() {
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(checkNode("Route"), approvalNode("Review", "")),
            List.of(
                edge("Start", "Route", null),
                edge("Route", "Review", "true"),
                edge("Route", "End", "false"),
                edge("Review", "End", "approve"),
                edge("Review", "End", "reject")));
    BadRequestException error =
        assertThrows(BadRequestException.class, () -> validate("validateEnforceMode", workflow));
    assertTrue(error.getMessage().contains("without a user approval task"), error.getMessage());
  }

  @Test
  void enforceModeRefusesAWorkflowWithoutAnApprovalTask() {
    WorkflowDefinition workflow =
        enforceWorkflow(List.of(checkNode("Route")), List.of(edge("Start", "Route", null)));
    BadRequestException error =
        assertThrows(BadRequestException.class, () -> validate("validateEnforceMode", workflow));
    assertTrue(error.getMessage().contains("no user approval task"), error.getMessage());
  }

  @Test
  void enforceModeRefusesAnApprovalTransitionOtherThanApproveOrReject() {
    String transitions =
        """
        ,"transitionMetadata": [{"id": "approve", "label": "Approve"},
                                {"id": "reject", "label": "Reject"},
                                {"id": "escalate", "label": "Escalate"}]""";
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(approvalNode("Review", transitions)), List.of(edge("Start", "Review", null)));
    BadRequestException error =
        assertThrows(BadRequestException.class, () -> validate("validateEnforceMode", workflow));
    assertTrue(error.getMessage().contains("'escalate'"), error.getMessage());
  }

  @Test
  void partialDecisionsNeedEnforceMode() {
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(approvalNode("Review", ",\"allowPartialDecisions\": true")),
            List.of(
                edge("Start", "Review", null),
                edge("Review", "End", "approve"),
                edge("Review", "End", "reject")));
    assertDoesNotThrow(() -> validate("validateConditionalTasks", workflow));

    String defaultMode = JsonUtils.pojoToJson(workflow).replace("\"Enforce\"", "\"Default\"");
    WorkflowDefinition defaultWorkflow = JsonUtils.readValue(defaultMode, WorkflowDefinition.class);
    BadRequestException error =
        assertThrows(
            BadRequestException.class, () -> validate("validateConditionalTasks", defaultWorkflow));
    assertTrue(error.getMessage().contains("Enforce approval mode"), error.getMessage());
  }

  @Test
  void partialDecisionEdgesAreRefused() {
    WorkflowDefinition workflow =
        enforceWorkflow(
            List.of(approvalNode("Review", ",\"allowPartialDecisions\": true")),
            List.of(
                edge("Start", "Review", null),
                edge("Review", "End", "approve"),
                edge("Review", "End", "reject"),
                edge("Review", "End", "partialApprove")));
    BadRequestException error =
        assertThrows(
            BadRequestException.class, () -> validate("validateConditionalTasks", workflow));
    assertTrue(error.getMessage().contains("'partialApprove'"), error.getMessage());
  }

  /**
   * The checks a workflow definition must pass before it is stored or reported valid. {@link
   * #graphShapes} has one row per graph shape, with the message of the rule that refuses it, or
   * none when it is accepted.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("acceptedGraphShapes")
  void aValidWorkflowGraphIsAccepted(
      String shape, String workflowName, List<String> nodes, List<String> edges, String refusal) {
    WorkflowDefinition workflow = graphWorkflow(workflowName, nodes, edges);
    assertDoesNotThrow(() -> validateWholeWorkflow(workflow));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedGraphShapes")
  void aWorkflowGraphIsRefusedForTheRuleItBreaks(
      String shape, String workflowName, List<String> nodes, List<String> edges, String refusal) {
    WorkflowDefinition workflow = graphWorkflow(workflowName, nodes, edges);
    BadRequestException error =
        assertThrows(BadRequestException.class, () -> validateWholeWorkflow(workflow));
    assertTrue(error.getMessage().contains(refusal), error.getMessage());
  }

  private static Stream<Arguments> acceptedGraphShapes() {
    return graphShapes().filter(row -> row.get()[4] == null);
  }

  private static Stream<Arguments> refusedGraphShapes() {
    return graphShapes().filter(row -> row.get()[4] != null);
  }

  private static Stream<Arguments> graphShapes() {
    String start = node("start", "startEvent", "startEvent", "");
    String end = node("end", "endEvent", "endEvent", "");
    String check = checkTask("checkTask", true);
    String task1 = setTask("task1", "description");
    String task2 = setTask("task2", "tags");
    return Stream.of(
        Arguments.of(
            "a check task with both branches is valid",
            "validValidationWorkflow",
            List.of(start, check, end),
            List.of(
                edge("start", "checkTask", null),
                edge("checkTask", "end", "true"),
                edge("checkTask", "end", "false")),
            null),
        Arguments.of(
            "a cycle of automated tasks is refused",
            "cyclicWorkflow",
            List.of(start, checkTask("check1", false), checkTask("check2", false), end),
            List.of(
                edge("start", "check1", null),
                edge("check1", "check2", "true"),
                edge("check2", "check1", "false"),
                edge("check2", "end", "true")),
            "contains a cycle"),
        Arguments.of(
            "two nodes with the same id are refused",
            "duplicateNodeWorkflow",
            List.of(start, task1, setTask("task1", "tags"), end),
            List.of(edge("start", "task1", null), edge("task1", "end", null)),
            "duplicate node ID"),
        Arguments.of(
            "a node named like the workflow is refused",
            "clashingWorkflow",
            List.of(start, setTask("clashingWorkflow", "description"), end),
            List.of(edge("start", "clashingWorkflow", null), edge("clashingWorkflow", "end", null)),
            "clashes with the workflow name"),
        Arguments.of(
            "an approval task on any entity type is valid",
            "validUserTaskWorkflow",
            List.of(
                start,
                node("approval", "userTask", "userApprovalTask", ASSIGNEES),
                node("endApproved", "endEvent", "endEvent", ""),
                node("endRejected", "endEvent", "endEvent", "")),
            List.of(
                edge("start", "approval", null),
                edge("approval", "endApproved", "approve"),
                edge("approval", "endRejected", "reject")),
            null),
        Arguments.of(
            "updatedBy read from the approval task that outputs it is valid",
            "correctNamespaceWorkflow",
            List.of(
                start,
                node(
                    "userApproval",
                    "userTask",
                    "userApprovalTask",
                    ASSIGNEES + ", \"output\": [\"updatedBy\"]"),
                node(
                    "setTask",
                    "automatedTask",
                    "setEntityAttributeTask",
                    """
                    , "config": {"fieldName": "description", "fieldValue": "Approved"},
                    "input": ["relatedEntity", "updatedBy"],
                    "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "userApproval"}"""),
                end),
            List.of(
                edge("start", "userApproval", null),
                edge("userApproval", "setTask", "approve"),
                edge("userApproval", "setTask", "reject"),
                edge("setTask", "end", null)),
            null),
        Arguments.of(
            "an edge to a node that does not exist is refused",
            "invalidEdgeWorkflow",
            List.of(start, end),
            List.of(edge("start", "nonExistentNode", null), edge("nonExistentNode", "end", null)),
            "non-existent node"),
        Arguments.of(
            "a workflow without a start event is refused",
            "noStartWorkflow",
            List.of(setTask("task", "description"), end),
            List.of(edge("task", "end", null)),
            "must have exactly one start event"),
        Arguments.of(
            "a cycle through parallel gateways is refused",
            "complexCycleWorkflow",
            List.of(
                start,
                node("fork", "gateway", "parallelGateway", ""),
                task1,
                task2,
                node("join", "gateway", "parallelGateway", ""),
                end),
            List.of(
                edge("start", "fork", null),
                edge("fork", "task1", null),
                edge("fork", "task2", null),
                edge("task1", "join", null),
                edge("task2", "join", null),
                edge("join", "fork", null),
                edge("join", "end", null)),
            "contains a cycle"),
        Arguments.of(
            "a workflow with two start events is refused",
            "multipleStartWorkflow",
            List.of(
                node("start1", "startEvent", "startEvent", ""),
                node("start2", "startEvent", "startEvent", ""),
                setTask("task", "description"),
                end),
            List.of(
                edge("start1", "task", null),
                edge("start2", "task", null),
                edge("task", "end", null)),
            "must have exactly one start event"),
        Arguments.of(
            "nodes the start event cannot reach are refused",
            "orphanedNodesWorkflow",
            List.of(
                start,
                task1,
                setTask("orphanedTask", "tags"),
                end,
                node("orphanedEnd", "endEvent", "endEvent", "")),
            List.of(
                edge("start", "task1", null),
                edge("task1", "end", null),
                edge("orphanedTask", "orphanedEnd", null)),
            "orphaned nodes not reachable from start"),
        Arguments.of(
            "a task that leads nowhere is refused",
            "noOutgoingEdgeWorkflow",
            List.of(start, task1, task2, end),
            List.of(edge("start", "task1", null), edge("task1", "task2", null)),
            "requires outgoing edges"),
        Arguments.of(
            "an end event with an outgoing edge is refused",
            "endWithOutgoingWorkflow",
            List.of(
                start,
                end,
                setTask("task", "description"),
                node("finalEnd", "endEvent", "endEvent", "")),
            List.of(
                edge("start", "end", null),
                edge("end", "task", null),
                edge("task", "finalEnd", null)),
            "cannot have outgoing edges"),
        Arguments.of(
            "a check task without its false branch is refused",
            "missingFalseConditionWorkflow",
            List.of(start, check, end),
            List.of(edge("start", "checkTask", null), edge("checkTask", "end", "true")),
            "must have both TRUE and FALSE"),
        Arguments.of(
            "an approval task without its approve branch is refused",
            "missingTrueConditionWorkflow",
            List.of(
                start,
                node(
                    "approvalTask",
                    "userTask",
                    "userApprovalTask",
                    ASSIGNEES
                        + """
                        , "input": ["relatedEntity"],
                        "inputNamespaceMap": {"relatedEntity": "global"}, "output": ["result"]"""),
                end),
            List.of(edge("start", "approvalTask", null), edge("approvalTask", "end", "reject")),
            "must have both approve and reject"),
        Arguments.of(
            "a check task whose branches end apart is valid",
            "validConditionalWorkflow",
            List.of(
                start,
                check,
                node("endTrue", "endEvent", "endEvent", ""),
                node("endFalse", "endEvent", "endEvent", "")),
            List.of(
                edge("start", "checkTask", null),
                edge("checkTask", "endTrue", "true"),
                edge("checkTask", "endFalse", "false")),
            null));
  }

  private static final String ASSIGNEES =
      """
      , "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []}}""";

  private static String node(String name, String type, String subType, String rest) {
    return """
        {"name": "%s", "displayName": "%s", "type": "%s", "subType": "%s"%s}"""
        .formatted(name, name, type, subType, rest);
  }

  private static String setTask(String name, String fieldName) {
    return node(
        name,
        "automatedTask",
        "setEntityAttributeTask",
        ", \"config\": {\"fieldName\": \"%s\", \"fieldValue\": \"Test\"}".formatted(fieldName));
  }

  private static String checkTask(String name, boolean readsTheTriggeringEntity) {
    String input =
        readsTheTriggeringEntity
            ? ", \"input\": [\"relatedEntity\"], \"inputNamespaceMap\": {\"relatedEntity\": \"global\"}"
            : "";
    return node(
        name,
        "automatedTask",
        "checkEntityAttributesTask",
        """
        , "config": {"rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"}, "output": ["result"]%s"""
            .formatted(input));
  }

  private static WorkflowDefinition graphWorkflow(
      String name, List<String> nodes, List<String> edges) {
    String json =
        """
        {
          "name": "%s",
          "fullyQualifiedName": "%s",
          "trigger": {"type": "eventBasedEntity",
                      "config": {"entityTypes": ["table"], "events": ["Created"]},
                      "output": ["relatedEntity", "updatedBy"]},
          "nodes": [%s],
          "edges": [%s]
        }
        """
            .formatted(name, name, String.join(",", nodes), String.join(",", edges));
    return JsonUtils.readValue(json, WorkflowDefinition.class);
  }

  private static void validateWholeWorkflow(WorkflowDefinition workflow) {
    try (MockedStatic<Entity> ignored = mockStatic(Entity.class, RETURNS_DEEP_STUBS)) {
      new WorkflowDefinitionRepository().validateWorkflow(workflow);
    }
  }

  private static WorkflowDefinition enforceWorkflow(List<String> nodes, List<String> edges) {
    String json =
        """
        {
          "name": "EnforceFixture",
          "fullyQualifiedName": "EnforceFixture",
          "trigger": {"type": "eventBasedEntity",
                      "config": {"approvalMode": "Enforce", "entityTypes": ["glossaryTerm"],
                                 "events": ["Updated"], "include": ["description"],
                                 "filter": {}},
                      "output": ["relatedEntity", "updatedBy"]},
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            %s,
            {"type": "endEvent", "subType": "endEvent", "name": "End"}
          ],
          "edges": [%s]
        }
        """
            .formatted(String.join(",", nodes), String.join(",", edges));
    return JsonUtils.readValue(json, WorkflowDefinition.class);
  }

  /** Mirror of the shipped RecognizerFeedbackReviewWorkflow: trigger output is the 4-tuple. */
  private static WorkflowDefinition recognizerFeedbackWorkflow(
      List<String> nodes, List<String> edges) {
    String json =
        """
        {
          "name": "RecognizerFeedbackFixture",
          "fullyQualifiedName": "RecognizerFeedbackFixture",
          "trigger": {"type": "eventBasedEntity",
                      "config": {"entityTypes": ["recognizerFeedback"],
                                 "events": ["Created", "Updated"], "filter": {}},
                      "output": ["relatedEntity", "updatedBy", "triggeringObjectId",
                                 "recognizerFeedback"]},
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "FeedbackSubmitted"},
            %s,
            {"type": "endEvent", "subType": "endEvent", "name": "FeedbackApplied"}
          ],
          "edges": [%s]
        }
        """
            .formatted(String.join(",", nodes), String.join(",", edges));
    return JsonUtils.readValue(json, WorkflowDefinition.class);
  }

  private static String approvalNode(String name, String extraConfig) {
    return """
        {"type": "userTask", "subType": "userApprovalTask", "name": "%s",
         "config": {"assignees": {"addReviewers": true}, "approvalThreshold": 1,
                    "rejectionThreshold": 1%s},
         "inputNamespaceMap": {"relatedEntity": "global"}}"""
        .formatted(name, extraConfig);
  }

  private static String checkNode(String name) {
    return """
        {"type": "automatedTask", "subType": "checkEntityAttributesTask", "name": "%s",
         "config": {"rules": "{\\"==\\":[1,1]}"},
         "inputNamespaceMap": {"relatedEntity": "global"}}"""
        .formatted(name);
  }

  private static String edge(String from, String to, String condition) {
    return condition == null
        ? "{\"from\": \"%s\", \"to\": \"%s\"}".formatted(from, to)
        : "{\"from\": \"%s\", \"to\": \"%s\", \"condition\": \"%s\"}"
            .formatted(from, to, condition);
  }

  private void assertEdge(WorkflowDefinition workflow, String from, String to, String condition) {
    assertTrue(
        workflow.getEdges().stream()
            .anyMatch(
                edge ->
                    from.equals(edge.getFrom())
                        && to.equals(edge.getTo())
                        && condition.equals(edge.getCondition())),
        () -> "expected workflow edge " + from + " -> " + to + " on " + condition);
  }

  private static final String EXPIRY_TIMER_WORKFLOW_JSON =
      """
      {
        "name": "ExpiryTimerFixture",
        "fullyQualifiedName": "ExpiryTimerFixture",
        "displayName": "Expiry Timer Fixture",
        "description": "Regression: expiryTimer.transitionId must satisfy validator.",
        "trigger": {"type": "noOp", "config": {}, "output": ["relatedEntity"]},
        "nodes": [
          {"type": "startEvent", "subType": "startEvent",
           "name": "Start", "displayName": "Start"},
          {"type": "userTask", "subType": "userApprovalTask",
           "name": "Review", "displayName": "Review",
           "config": {
             "assignees": {"addReviewers": true, "addOwners": false,
                           "candidates": [], "emptyAssigneeStrategy": "assignAdmins"},
             "approvalThreshold": 1, "rejectionThreshold": 1,
             "stageId": "review", "stageDisplayName": "Review", "taskStatus": "Open",
             "assigneeStrategy": "reviewers-and-assignees",
             "transitionMetadata": [
               {"id": "approve", "label": "Approve",
                "targetStageId": "approved", "targetTaskStatus": "Approved",
                "requiresComment": false}
             ],
             "expiryTimer": {"durationVariable": "reviewDuration",
                             "transitionId": "expired",
                             "closeAsResolution": "Expired"}
           },
           "inputNamespaceMap": {"relatedEntity": "global"}},
          {"type": "endEvent", "subType": "endEvent",
           "name": "ApprovedEnd", "displayName": "Approved"},
          {"type": "endEvent", "subType": "endEvent",
           "name": "ExpiredEnd", "displayName": "Expired"}
        ],
        "edges": [
          {"from": "Start", "to": "Review"},
          {"from": "Review", "to": "ApprovedEnd", "condition": "approve"},
          {"from": "Review", "to": "ExpiredEnd", "condition": "expired"}
        ]
      }
      """;

  private void validateGraph(WorkflowDefinition workflow) throws Throwable {
    validate("validateWorkflowGraphStructure", workflow);
  }

  private void validate(String validation, WorkflowDefinition workflow) throws Throwable {
    try (MockedStatic<Entity> ignored = mockStatic(Entity.class, RETURNS_DEEP_STUBS)) {
      WorkflowDefinitionRepository repository = new WorkflowDefinitionRepository();
      Method validate =
          WorkflowDefinitionRepository.class.getDeclaredMethod(
              validation, WorkflowDefinition.class);
      validate.setAccessible(true);
      try {
        validate.invoke(repository, workflow);
      } catch (InvocationTargetException e) {
        throw e.getCause();
      }
    }
  }

  private WorkflowDefinition loadWorkflow(String resource) throws Exception {
    try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
      assertTrue(in != null, "workflow resource not found on classpath: " + resource);
      String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      return JsonUtils.readValue(json, WorkflowDefinition.class);
    }
  }
}
