package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowableListener;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.flowable.MainWorkflow;

class BatchExecutionPlanTest {

  private static final String PERIODIC_TRIGGER =
      """
      {"type": "periodicBatchEntity",
       "config": {"entityTypes": ["table"], "schedule": {"scheduleTimeline": "None"},
                  "filters": {"table": "{}"}},
       "output": ["relatedEntity", "updatedBy"]}""";

  private static final String EVENT_TRIGGER =
      """
      {"type": "eventBasedEntity",
       "config": {"entityTypes": ["table"], "events": ["Created"]},
       "output": ["relatedEntity", "updatedBy"]}""";

  private static final String SIDE_BY_SIDE = "side by side";
  private static final String START = node("start", "startEvent", "startEvent", "");
  private static final String END = node("end", "endEvent", "endEvent", "");
  private static final String END_SKIPPED = node("skipped", "endEvent", "endEvent", "");
  private static final String SINK = sink("sink", true);
  private static final String CHECK =
      node(
          "checkTier",
          "automatedTask",
          "checkEntityAttributesTask",
          """
          , "config": {"rules": "{\\"==\\":[{\\"var\\":\\"description\\"},\\"gold\\"]}"},
            "inputNamespaceMap": {"relatedEntity": "global"}""");
  private static final String SET_ATTRIBUTE =
      node(
          "setDescription",
          "automatedTask",
          "setEntityAttributeTask",
          """
          , "config": {"fieldName": "description", "fieldValue": "synced"},
            "inputNamespaceMap": {"relatedEntity": "global"}""");

  @Test
  void conditionThatContinuesOnTrueNarrowsTheBatchToTrue() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SINK, END, END_SKIPPED),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "sink", "condition": "true"},
            {"from": "checkTier", "to": "skipped", "condition": "false"},
            {"from": "sink", "to": "end"}""");

    assertTrue(plan.isActive());
    assertEquals(new NodeMode(true, "true"), plan.modeFor("checkTier"));
    assertEquals(NodeMode.PER_ENTITY, plan.modeFor("sink"));
    assertEquals(NodeMode.PER_ENTITY, plan.modeFor("start"));
  }

  @Test
  void conditionThatContinuesOnFalseNarrowsTheBatchToFalse() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SET_ATTRIBUTE, SINK, END, END_SKIPPED),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "skipped", "condition": "true"},
            {"from": "checkTier", "to": "setDescription", "condition": "false"},
            {"from": "setDescription", "to": "sink"},
            {"from": "sink", "to": "end"}""");

    assertTrue(plan.isActive());
    assertEquals(new NodeMode(true, "false"), plan.modeFor("checkTier"));
    assertEquals(new NodeMode(true, null), plan.modeFor("setDescription"));
  }

  @Test
  void conditionWhoseBranchesAllEndHasNoContinuingOutcome() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, SINK, CHECK, END, END_SKIPPED),
            """
            {"from": "start", "to": "sink"},
            {"from": "sink", "to": "checkTier"},
            {"from": "checkTier", "to": "end", "condition": "true"},
            {"from": "checkTier", "to": "skipped", "condition": "false"}""");

    assertTrue(plan.isActive());
    assertEquals(new NodeMode(true, null), plan.modeFor("checkTier"));
  }

  @Test
  void workflowThatRunsOncePerEntityKeepsEveryNodePerEntity() {
    String falseBranchToAction =
        """
        {"from": "start", "to": "checkTier"},
        {"from": "checkTier", "to": "sink", "condition": "true"},
        {"from": "checkTier", "to": "setDescription", "condition": "false"},
        {"from": "setDescription", "to": "end"},
        {"from": "sink", "to": "end"}""";
    List<String> nodes = List.of(START, CHECK, SET_ATTRIBUTE, SINK, END);

    BatchExecutionPlan eventBased = plan(EVENT_TRIGGER, nodes, falseBranchToAction);
    BatchExecutionPlan perEntitySink =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SET_ATTRIBUTE, sink("sink", false), END),
            falseBranchToAction);

    for (BatchExecutionPlan plan : List.of(eventBased, perEntitySink)) {
      assertFalse(plan.runsOncePerBatch());
      assertFalse(plan.isActive());
      assertTrue(plan.violations().isEmpty());
      assertEquals(NodeMode.PER_ENTITY, plan.modeFor("checkTier"));
      assertEquals(NodeMode.PER_ENTITY, plan.modeFor("setDescription"));
    }
  }

  @Test
  void periodicWorkflowWithoutSinkRunsOncePerBatchWhenEveryNodeHandlesABatch() {
    WorkflowDefinition workflow =
        definition(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SET_ATTRIBUTE, END, END_SKIPPED),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "setDescription", "condition": "true"},
            {"from": "checkTier", "to": "skipped", "condition": "false"},
            {"from": "setDescription", "to": "end"}""");

    BatchExecutionPlan plan = BatchExecutionPlan.of(workflow);

    assertTrue(plan.runsOncePerBatch());
    assertTrue(plan.isActive());
    assertTrue(plan.violations().isEmpty());
    assertEquals(new NodeMode(true, "true"), plan.modeFor("checkTier"));
    assertEquals(new NodeMode(true, null), plan.modeFor("setDescription"));
    assertTrue(plan.runsBatchesSideBySide());
    assertEquals(SIDE_BY_SIDE, triggerCardinality(workflow));
    assertEquals(
        List.of("batchExecutionExpr=true", "batchContinuingOutcomeExpr=true"),
        deployedBatchFields(workflow));
  }

  @Test
  void periodicWorkflowWithoutSinkThatCannotRunOncePerBatchRunsOncePerEntity() {
    String setOwner =
        node(
            "setOwner",
            "automatedTask",
            "setEntityAttributeTask",
            """
            , "config": {"fieldName": "description", "fieldValue": "other"},
              "inputNamespaceMap": {"relatedEntity": "global"}""");
    String completeness =
        node(
            "completeness",
            "automatedTask",
            "dataCompletenessTask",
            """
            , "config": {"fieldsToCheck": ["description"],
                         "qualityBands": [{"name": "gold", "minimumScore": 90}]},
              "inputNamespaceMap": {"relatedEntity": "global"}""");
    WorkflowDefinition branchesMerge =
        definition(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SET_ATTRIBUTE, setOwner, END),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "setDescription", "condition": "true"},
            {"from": "checkTier", "to": "setOwner", "condition": "false"},
            {"from": "setDescription", "to": "setOwner"},
            {"from": "setOwner", "to": "end"}""");
    WorkflowDefinition perEntityNode =
        definition(
            PERIODIC_TRIGGER,
            List.of(START, completeness, END),
            """
            {"from": "start", "to": "completeness"},
            {"from": "completeness", "to": "end", "condition": "gold"}""");

    for (WorkflowDefinition workflow : List.of(branchesMerge, perEntityNode)) {
      BatchExecutionPlan plan = BatchExecutionPlan.of(workflow);
      assertFalse(plan.runsOncePerBatch(), workflow.getEdges()::toString);
      assertFalse(plan.isActive());
      assertTrue(plan.violations().isEmpty(), plan.violations()::toString);
      assertEquals(NodeMode.PER_ENTITY, plan.modeFor("checkTier"));
      assertEquals("${numberOfEntities}", triggerCardinality(workflow));
    }
  }

  @Test
  void conditionWithoutSinkSplitsTheBatchWhenBothOutcomesContinue() {
    String isTier1 = check("isTier1");
    String setGold = setAttribute("setGold");
    String setSilver = setAttribute("setSilver");
    String setNone = setAttribute("setNone");
    WorkflowDefinition certification =
        definition(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, isTier1, setGold, setSilver, setNone, END),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "setNone", "condition": "false"},
            {"from": "checkTier", "to": "isTier1", "condition": "true"},
            {"from": "isTier1", "to": "setSilver", "condition": "false"},
            {"from": "isTier1", "to": "setGold", "condition": "true"},
            {"from": "setNone", "to": "end"},
            {"from": "setSilver", "to": "end"},
            {"from": "setGold", "to": "end"}""");

    BatchExecutionPlan plan = BatchExecutionPlan.of(certification);

    assertTrue(plan.isActive());
    assertTrue(plan.violations().isEmpty(), plan.violations()::toString);
    assertEquals(new NodeMode(true, null, null, "checkTier"), plan.modeFor("checkTier"));
    assertEquals(
        new NodeMode(true, null, "checkTier_trueBranch", "isTier1"), plan.modeFor("isTier1"));
    assertEquals(new NodeMode(true, null, "checkTier_falseBranch", null), plan.modeFor("setNone"));
    assertEquals(new NodeMode(true, null, "isTier1_trueBranch", null), plan.modeFor("setGold"));
    assertEquals(new NodeMode(true, null, "isTier1_falseBranch", null), plan.modeFor("setSilver"));
    assertEquals(SIDE_BY_SIDE, triggerCardinality(certification));
    assertEquals(
        List.of("${checkTier_falseBranch_taken}", "${checkTier_trueBranch_taken}"),
        edgeConditionsFrom(certification, "checkTier"));
  }

  @Test
  void batchesWithASinkRunOneAfterAnother() {
    WorkflowDefinition workflow =
        definition(
            PERIODIC_TRIGGER,
            List.of(START, SET_ATTRIBUTE, SINK, END),
            """
            {"from": "start", "to": "setDescription"},
            {"from": "setDescription", "to": "sink"},
            {"from": "sink", "to": "end"}""");

    BatchExecutionPlan plan = BatchExecutionPlan.of(workflow);

    assertTrue(plan.runsOncePerBatch());
    assertFalse(plan.runsBatchesSideBySide());
    assertEquals("1", triggerCardinality(workflow));
  }

  @Test
  void approvalWhoseDecisionsBothContinueSplitsTheBatchByDecision() {
    WorkflowDefinition workflow =
        definition(
            PERIODIC_TRIGGER,
            List.of(
                START,
                approval("review", ""),
                setAttribute("setGold"),
                setAttribute("setNone"),
                END,
                END_SKIPPED),
            """
            {"from": "start", "to": "review"},
            {"from": "review", "to": "setGold", "condition": "approve"},
            {"from": "review", "to": "setNone", "condition": "reject"},
            {"from": "setGold", "to": "end"},
            {"from": "setNone", "to": "skipped"}""");

    BatchExecutionPlan plan = BatchExecutionPlan.of(workflow);

    assertTrue(plan.runsOncePerBatch());
    assertTrue(plan.runsBatchesSideBySide());
    assertTrue(plan.branchesByOutcome("review"));
    assertEquals(new NodeMode(true, null, "review_approveBranch", null), plan.modeFor("setGold"));
    assertEquals(
        List.of("${review_approveBranch_taken}", "${review_rejectBranch_taken}"),
        edgeConditionsFrom(workflow, "review"));
    assertEquals(
        List.of("approveOutcomeExpr=approve", "rejectOutcomeExpr=reject"),
        collectOutcomeFields(workflow, "review"));
  }

  @Test
  void approvalWithTrueAndFalseEdgesNamesItsDecisionsTrueAndFalse() {
    WorkflowDefinition workflow =
        definition(
            PERIODIC_TRIGGER,
            List.of(START, approval("review", ""), setAttribute("setGold"), END, END_SKIPPED),
            """
            {"from": "start", "to": "review"},
            {"from": "review", "to": "setGold", "condition": "true"},
            {"from": "review", "to": "skipped", "condition": "false"},
            {"from": "setGold", "to": "end"}""");

    BatchExecutionPlan plan = BatchExecutionPlan.of(workflow);

    assertTrue(plan.runsOncePerBatch());
    assertEquals(new NodeMode(true, "true"), plan.modeFor("review"));
    assertEquals(
        List.of("approveOutcomeExpr=true", "rejectOutcomeExpr=false"),
        collectOutcomeFields(workflow, "review"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ", \"lifecycleMove\": {\"stage\": \"Draft\", \"targetStage\": \"Approved\"}",
        ", \"transitionMetadata\": [{\"id\": \"revoke\", \"label\": \"Revoke\"}]",
        ", \"expiryTimer\": {\"durationVariable\": \"accessDuration\", \"transitionId\": \"expire\"}"
      })
  void approvalThatDecidesOneEntityAtATimeKeepsTheWorkflowRunningOncePerEntity(
      String perEntityConfig) {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, approval("review", perEntityConfig), END),
            """
            {"from": "start", "to": "review"},
            {"from": "review", "to": "end", "condition": "true"}""");

    assertFalse(plan.runsOncePerBatch());
  }

  @Test
  void aSecondApprovalKeepsTheWorkflowRunningOncePerEntity() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, approval("review", ""), approval("signOff", ""), END),
            """
            {"from": "start", "to": "review"},
            {"from": "review", "to": "signOff", "condition": "true"},
            {"from": "signOff", "to": "end", "condition": "true"}""");

    assertFalse(plan.runsOncePerBatch());
  }

  @Test
  void anApprovalBesideABatchSinkIsAViolation() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, approval("review", ""), SINK, END),
            """
            {"from": "start", "to": "review"},
            {"from": "review", "to": "sink", "condition": "true"},
            {"from": "sink", "to": "end"}""");

    assertEquals(
        List.of(
            "it has both an approval node and a sink, while a batch approval waits for a run's"
                + " last batch"),
        plan.violations());
  }

  @Test
  void conditionWithASinkCannotSplitTheBatch() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SET_ATTRIBUTE, SINK, END),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "sink", "condition": "true"},
            {"from": "checkTier", "to": "setDescription", "condition": "false"},
            {"from": "setDescription", "to": "end"},
            {"from": "sink", "to": "end"}""");

    assertFalse(plan.isActive());
    assertFalse(plan.branchesByOutcome("checkTier"));
    assertTrue(plan.violations().get(0).startsWith("node 'checkTier' continues to"));
  }

  @Test
  void nodesThatCannotHandleABatchAreViolations() {
    String approval =
        node(
            "approve",
            "userTask",
            "userApprovalTask",
            """
            , "config": {"assignees": {"addReviewers": true}, "approvalThreshold": 1,
                         "rejectionThreshold": 1},
              "inputNamespaceMap": {"relatedEntity": "global"}""");
    String completeness =
        node(
            "completeness",
            "automatedTask",
            "dataCompletenessTask",
            """
            , "config": {"fieldsToCheck": ["description"],
                         "qualityBands": [{"name": "gold", "minimumScore": 90}]},
              "inputNamespaceMap": {"relatedEntity": "global"}""");

    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, approval, completeness, SINK, END, END_SKIPPED),
            """
            {"from": "start", "to": "approve"},
            {"from": "approve", "to": "completeness", "condition": "approve"},
            {"from": "approve", "to": "skipped", "condition": "reject"},
            {"from": "completeness", "to": "sink", "condition": "gold"},
            {"from": "sink", "to": "end"}""");

    assertTrue(plan.runsOncePerBatch());
    assertFalse(plan.isActive());
    assertEquals(
        List.of(
            "node 'completeness' (dataCompletenessTask) routes each entity to one of several quality bands, while a batch continues on one branch",
            "it has both an approval node and a sink, while a batch approval waits for a run's last batch"),
        plan.violations());
    assertEquals(NodeMode.PER_ENTITY, plan.modeFor("approve"));
  }

  @Test
  void branchesThatBothContinueOrMergeAreViolations() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, CHECK, SET_ATTRIBUTE, SINK, END),
            """
            {"from": "start", "to": "checkTier"},
            {"from": "checkTier", "to": "sink", "condition": "true"},
            {"from": "checkTier", "to": "setDescription", "condition": "false"},
            {"from": "setDescription", "to": "sink"},
            {"from": "sink", "to": "end"}""");

    assertFalse(plan.isActive());
    assertEquals(2, plan.violations().size(), plan.violations()::toString);
    assertTrue(
        plan.violations()
            .get(0)
            .startsWith("node 'checkTier' continues to [sink, setDescription]"));
    assertEquals(
        "node 'sink' is reached by 2 edges, while the branches of a batch cannot merge",
        plan.violations().get(1));
    assertEquals(NodeMode.PER_ENTITY, plan.modeFor("checkTier"));
    assertTrue(plan.violationMessage().contains("set batchMode to false on the sink"));
  }

  @Test
  void perEntitySinkNextToABatchSinkIsAViolation() {
    BatchExecutionPlan plan =
        plan(
            PERIODIC_TRIGGER,
            List.of(START, SINK, sink("perEntitySink", false), END),
            """
            {"from": "start", "to": "sink"},
            {"from": "sink", "to": "perEntitySink"},
            {"from": "perEntitySink", "to": "end"}""");

    assertEquals(
        List.of(
            "sink 'perEntitySink' has batchMode set to false and would write only the first entity of each batch"),
        plan.violations());
  }

  @Test
  void batchFieldsAreAddedOnlyToBatchNodes() {
    ServiceTask perEntity = new ServiceTask();
    NodeMode.PER_ENTITY.addTo(perEntity);
    ServiceTask unconditional = new ServiceTask();
    new NodeMode(true, null).addTo(unconditional);
    ServiceTask continuing = new ServiceTask();
    new NodeMode(true, "false").addTo(continuing);

    assertTrue(perEntity.getFieldExtensions().isEmpty());
    assertEquals(List.of("batchExecutionExpr=true"), fields(unconditional));
    assertEquals(
        List.of("batchExecutionExpr=true", "batchContinuingOutcomeExpr=false"), fields(continuing));
  }

  @Test
  void noSeedWorkflowRunsOncePerBatch() throws IOException, URISyntaxException {
    URL seeds = getClass().getClassLoader().getResource("json/data/governance/workflows");
    assertTrue(seeds != null, "seed workflows not on the classpath");
    try (Stream<Path> files = Files.list(Path.of(seeds.toURI()))) {
      List<Path> seedFiles = files.filter(file -> file.toString().endsWith(".json")).toList();
      assertFalse(seedFiles.isEmpty());
      for (Path seed : seedFiles) {
        BatchExecutionPlan plan = BatchExecutionPlan.of(readSeed(seed));
        assertFalse(plan.runsOncePerBatch(), seed::toString);
        assertTrue(plan.violations().isEmpty(), seed::toString);
      }
    }
  }

  @Test
  void mainWorkflowDeploysBatchFieldsOnlyForAValidBatchWorkflow() {
    String trueToSink =
        """
        {"from": "start", "to": "checkTier"},
        {"from": "checkTier", "to": "sink", "condition": "true"},
        {"from": "checkTier", "to": "skipped", "condition": "false"},
        {"from": "sink", "to": "end"}""";
    String falseToAction =
        """
        {"from": "start", "to": "checkTier"},
        {"from": "checkTier", "to": "sink", "condition": "true"},
        {"from": "checkTier", "to": "setDescription", "condition": "false"},
        {"from": "setDescription", "to": "end"},
        {"from": "sink", "to": "end"}""";
    List<String> nodes = List.of(START, CHECK, SET_ATTRIBUTE, SINK, END, END_SKIPPED);

    assertEquals(
        List.of("batchExecutionExpr=true", "batchContinuingOutcomeExpr=true"),
        deployedBatchFields(definition(PERIODIC_TRIGGER, nodes, trueToSink)));
    assertEquals(
        List.of(), deployedBatchFields(definition(PERIODIC_TRIGGER, nodes, falseToAction)));
    assertEquals(List.of(), deployedBatchFields(definition(EVENT_TRIGGER, nodes, trueToSink)));
  }

  /**
   * Only a main process whose nodes handle a batch narrows a process its trigger started for one
   * entity, as a run started before the workflow ran once per batch does.
   */
  @Test
  void onlyABatchWorkflowNarrowsAProcessStartedForOneEntity() {
    String trueToSink =
        """
        {"from": "start", "to": "checkTier"},
        {"from": "checkTier", "to": "sink", "condition": "true"},
        {"from": "checkTier", "to": "skipped", "condition": "false"},
        {"from": "sink", "to": "end"}""";
    List<String> nodes = List.of(START, CHECK, SET_ATTRIBUTE, SINK, END, END_SKIPPED);

    assertEquals(
        List.of(PerEntityRunListener.class.getName()),
        processStartListeners(definition(PERIODIC_TRIGGER, nodes, trueToSink)));
    assertEquals(List.of(), processStartListeners(definition(EVENT_TRIGGER, nodes, trueToSink)));
  }

  private static List<String> processStartListeners(WorkflowDefinition workflow) {
    return new MainWorkflow(workflow)
        .getModel().getMainProcess().getExecutionListeners().stream()
            .filter(listener -> "start".equals(listener.getEvent()))
            .map(FlowableListener::getImplementation)
            .toList();
  }

  private static String check(String name) {
    return node(
        name,
        "automatedTask",
        "checkEntityAttributesTask",
        """
        , "config": {"rules": "{\\"==\\":[{\\"var\\":\\"description\\"},\\"gold\\"]}"},
          "inputNamespaceMap": {"relatedEntity": "global"}""");
  }

  private static String setAttribute(String name) {
    return node(
        name,
        "automatedTask",
        "setEntityAttributeTask",
        """
        , "config": {"fieldName": "description", "fieldValue": "%s"},
          "inputNamespaceMap": {"relatedEntity": "global"}"""
            .formatted(name));
  }

  private static List<String> edgeConditionsFrom(WorkflowDefinition workflow, String from) {
    return new MainWorkflow(workflow)
        .getModel().getMainProcess().findFlowElementsOfType(SequenceFlow.class, false).stream()
            .filter(flow -> from.equals(flow.getSourceRef()))
            .map(SequenceFlow::getConditionExpression)
            .sorted()
            .toList();
  }

  /**
   * The trigger's multi-instance cardinality, or {@code "side by side"} when every batch is its own
   * call without a multi-instance.
   */
  private static String triggerCardinality(WorkflowDefinition workflow) {
    BpmnModel model = new BpmnModel();
    TriggerFactory.createTrigger(workflow).addToWorkflow(model);
    CallActivity call =
        model.getProcesses().stream()
            .flatMap(process -> process.findFlowElementsOfType(CallActivity.class, true).stream())
            .findFirst()
            .orElseThrow();
    return call.getLoopCharacteristics() == null
        ? SIDE_BY_SIDE
        : call.getLoopCharacteristics().getLoopCardinality();
  }

  private static List<String> deployedBatchFields(WorkflowDefinition workflow) {
    ServiceTask check =
        new MainWorkflow(workflow)
            .getModel().getMainProcess().findFlowElementsOfType(ServiceTask.class, true).stream()
                .filter(task -> "checkTier.checkEntityAttributes".equals(task.getId()))
                .findFirst()
                .orElseThrow();
    return fields(check).stream().filter(field -> field.startsWith("batch")).toList();
  }

  private static WorkflowDefinition readSeed(Path seed) throws IOException {
    try (InputStream in = Files.newInputStream(seed)) {
      return JsonUtils.readValue(
          new String(in.readAllBytes(), StandardCharsets.UTF_8), WorkflowDefinition.class);
    }
  }

  private static String approval(String name, String extraConfig) {
    return node(
        name,
        "userTask",
        "userApprovalTask",
        """
        , "config": {"assignees": {"addReviewers": true}%s},
          "inputNamespaceMap": {"relatedEntity": "global"}"""
            .formatted(extraConfig));
  }

  private static List<String> collectOutcomeFields(WorkflowDefinition workflow, String node) {
    ServiceTask collect =
        new MainWorkflow(workflow)
            .getModel().getMainProcess().findFlowElementsOfType(ServiceTask.class, true).stream()
                .filter(task -> "%s.collectBatchDecisions".formatted(node).equals(task.getId()))
                .findFirst()
                .orElseThrow();
    return fields(collect).stream()
        .filter(field -> field.startsWith("approveOutcome") || field.startsWith("rejectOutcome"))
        .toList();
  }

  private static List<String> fields(ServiceTask task) {
    return task.getFieldExtensions().stream()
        .map(FieldExtension.class::cast)
        .map(field -> "%s=%s".formatted(field.getFieldName(), field.getStringValue()))
        .toList();
  }

  static BatchExecutionPlan plan(String trigger, List<String> nodes, String edges) {
    return BatchExecutionPlan.of(definition(trigger, nodes, edges));
  }

  static WorkflowDefinition definition(String trigger, List<String> nodes, String edges) {
    String json =
        """
        {"name": "batchWorkflow", "fullyQualifiedName": "batchWorkflow",
         "config": {"storeStageStatus": false},
         "trigger": %s, "nodes": [%s], "edges": [%s]}"""
            .formatted(trigger, String.join(",", nodes), edges);
    return JsonUtils.readValue(json, WorkflowDefinition.class);
  }

  static String node(String name, String type, String subType, String rest) {
    return """
        {"name": "%s", "displayName": "%s", "type": "%s", "subType": "%s"%s}"""
        .formatted(name, name, type, subType, rest);
  }

  static String sink(String name, boolean batchMode) {
    return node(
        name,
        "automatedTask",
        "sinkTask",
        """
        , "config": {"sinkType": "webhook", "sinkConfig": {"endpoint": "http://127.0.0.1:9/x"},
                     "batchMode": %s}"""
            .formatted(batchMode));
  }
}
