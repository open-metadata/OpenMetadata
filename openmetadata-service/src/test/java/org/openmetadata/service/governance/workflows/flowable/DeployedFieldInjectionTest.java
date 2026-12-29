package org.openmetadata.service.governance.workflows.flowable;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowableListener;
import org.flowable.bpmn.model.ImplementationType;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.UserTask;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;

/**
 * Flowable injects every field extension of a deployed service task or listener into the field of
 * the same name on its class, searching superclasses, and fails the job when the field is missing.
 * Deployed BPMN keeps the class names and field names it was built with, so a builder writing a
 * field its delegate does not declare, or a delegate losing a field, breaks running workflows. This
 * builds every seed workflow and a batch workflow whose checks branch, and checks every injected
 * field resolves.
 */
class DeployedFieldInjectionTest {

  private static final String BRANCHING_BATCH_WORKFLOW =
      """
      {"name": "branchingBatch", "fullyQualifiedName": "branchingBatch",
       "config": {"storeStageStatus": true},
       "trigger": {"type": "periodicBatchEntity",
         "config": {"entityTypes": ["table"], "schedule": {"scheduleTimeline": "None"},
                    "filters": {"table": "{}"}},
         "output": ["relatedEntity", "updatedBy"]},
       "nodes": [
         {"name": "start", "displayName": "start", "type": "startEvent", "subType": "startEvent"},
         {"name": "isGold", "displayName": "isGold", "type": "automatedTask",
          "subType": "checkEntityAttributesTask",
          "config": {"rules": "{\\"==\\":[{\\"var\\":\\"name\\"},\\"gold\\"]}"},
          "inputNamespaceMap": {"relatedEntity": "global"}},
         {"name": "certify", "displayName": "certify", "type": "automatedTask",
          "subType": "setEntityCertificationTask", "config": {"certification": "Certification.Gold"},
          "inputNamespaceMap": {"relatedEntity": "global"}},
         {"name": "describe", "displayName": "describe", "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "other"},
          "inputNamespaceMap": {"relatedEntity": "global"}},
         {"name": "end", "displayName": "end", "type": "endEvent", "subType": "endEvent"}],
       "edges": [
         {"from": "start", "to": "isGold"},
         {"from": "isGold", "to": "certify", "condition": "true"},
         {"from": "isGold", "to": "describe", "condition": "false"},
         {"from": "certify", "to": "end"},
         {"from": "describe", "to": "end"}]}""";

  @Test
  void everyInjectedFieldOfASeedWorkflowExistsOnItsClass() throws IOException, URISyntaxException {
    List<WorkflowDefinition> seeds = seedWorkflows();
    assertFalse(seeds.isEmpty());
    for (WorkflowDefinition seed : seeds) {
      assertEveryInjectedFieldResolves(seed);
    }
  }

  @Test
  void everyInjectedFieldOfABranchingBatchWorkflowExistsOnItsClass() {
    assertEveryInjectedFieldResolves(
        JsonUtils.readValue(BRANCHING_BATCH_WORKFLOW, WorkflowDefinition.class));
  }

  private static void assertEveryInjectedFieldResolves(WorkflowDefinition workflow) {
    List<String> missing = new ArrayList<>();
    for (BpmnModel model : modelsOf(workflow)) {
      for (Process process : model.getProcesses()) {
        process.findFlowElementsOfType(FlowElement.class, true).forEach(e -> check(e, missing));
      }
    }
    assertTrue(missing.isEmpty(), "%s: %s".formatted(workflow.getName(), missing));
  }

  private static List<BpmnModel> modelsOf(WorkflowDefinition workflow) {
    BpmnModel trigger = new BpmnModel();
    TriggerFactory.createTrigger(workflow).addToWorkflow(trigger);
    return List.of(new MainWorkflow(workflow).getModel(), trigger);
  }

  private static void check(FlowElement element, List<String> missing) {
    // The BPMN model returns every element as a FlowElement; only service tasks and user tasks
    // carry delegates or task listeners whose fields Flowable injects.
    if (element instanceof ServiceTask serviceTask) {
      checkClass(
          serviceTask.getImplementationType(),
          serviceTask.getImplementation(),
          serviceTask.getFieldExtensions(),
          missing);
    }
    if (element instanceof UserTask userTask) {
      userTask.getTaskListeners().forEach(listener -> checkListener(listener, missing));
    }
    element.getExecutionListeners().forEach(listener -> checkListener(listener, missing));
  }

  private static void checkListener(FlowableListener listener, List<String> missing) {
    checkClass(
        listener.getImplementationType(),
        listener.getImplementation(),
        listener.getFieldExtensions(),
        missing);
  }

  private static void checkClass(
      String implementationType,
      String className,
      List<FieldExtension> fields,
      List<String> missing) {
    if (ImplementationType.IMPLEMENTATION_TYPE_CLASS.equals(implementationType)) {
      Class<?> type = load(className);
      fields.stream()
          .map(FieldExtension::getFieldName)
          .filter(name -> !declares(type, name))
          .forEach(name -> missing.add("%s.%s".formatted(className, name)));
    }
  }

  private static Class<?> load(String className) {
    try {
      return Class.forName(className);
    } catch (ClassNotFoundException e) {
      throw new AssertionError("Deployed class %s does not exist".formatted(className), e);
    }
  }

  private static boolean declares(Class<?> type, String fieldName) {
    boolean found = false;
    for (Class<?> current = type; current != null && !found; current = current.getSuperclass()) {
      found = Stream.of(current.getDeclaredFields()).anyMatch(f -> f.getName().equals(fieldName));
    }
    return found;
  }

  private static List<WorkflowDefinition> seedWorkflows() throws IOException, URISyntaxException {
    URL seeds =
        DeployedFieldInjectionTest.class
            .getClassLoader()
            .getResource("json/data/governance/workflows");
    try (Stream<Path> files = Files.list(Path.of(seeds.toURI()))) {
      return files
          .filter(file -> file.toString().endsWith(".json"))
          .map(DeployedFieldInjectionTest::read)
          .toList();
    }
  }

  private static WorkflowDefinition read(Path file) {
    try {
      return JsonUtils.readValue(
          Files.readString(file, StandardCharsets.UTF_8), WorkflowDefinition.class);
    } catch (IOException e) {
      throw new AssertionError("Cannot read seed %s".formatted(file), e);
    }
  }
}
