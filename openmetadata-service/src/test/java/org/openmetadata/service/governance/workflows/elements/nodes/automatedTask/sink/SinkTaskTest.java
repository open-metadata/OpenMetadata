/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.governance.workflows.Workflow.ENTITY_LIST_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;

import java.util.List;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.EdgeDefinition;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.SinkTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.elements.NodeFactory;
import org.openmetadata.service.governance.workflows.elements.NodeInterface;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.SinkTask;

class SinkTaskTest {

  @Test
  void testSinkTaskCreation() {
    SinkTaskDefinition definition = createSinkTaskDefinition("testSink", "webhook");
    WorkflowConfiguration config = createWorkflowConfiguration(false);

    SinkTask sinkTask = new SinkTask(definition, config);

    assertNotNull(sinkTask);
    assertNotNull(sinkTask.getRuntimeExceptionBoundaryEvent());
  }

  @Test
  void testSinkTaskAddToWorkflow() {
    SinkTaskDefinition definition = createSinkTaskDefinition("testSink", "webhook");
    WorkflowConfiguration config = createWorkflowConfiguration(false);

    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("testProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    // Verify the subprocess was added - check by iterating flow elements
    boolean found = false;
    for (FlowElement element : process.getFlowElements()) {
      if ("testSink".equals(element.getId()) && element instanceof SubProcess subProcess) {
        found = true;
        // Verify subprocess contains expected elements
        assertNotNull(subProcess.getFlowElement("testSink.startEvent"), "Should have start event");
        assertNotNull(
            subProcess.getFlowElement("testSink.executeSink"), "Should have execute sink task");
        assertNotNull(subProcess.getFlowElement("testSink.endEvent"), "Should have end event");
        IntermediateCatchEvent wait =
            (IntermediateCatchEvent) subProcess.getFlowElement("testSink.wait");
        assertEquals(
            "${variables:get('testSink_waitInterval')}",
            ((TimerEventDefinition) wait.getEventDefinitions().getFirst()).getTimeDuration(),
            "A retry waits on a timer as long as the delegate asks");
        assertEquals(
            "testSink.executeSink",
            subProcess.getFlowElements().stream()
                .filter(e -> e instanceof SequenceFlow f && f.getSourceRef().equals(wait.getId()))
                .map(e -> ((SequenceFlow) e).getTargetRef())
                .findFirst()
                .orElse(null),
            "The timer leads back to the sink");
        break;
      }
    }
    assertTrue(found, "Subprocess should be added to the process");
  }

  @Test
  void testSinkTaskWithStageStatusTracking() {
    SinkTaskDefinition definition = createSinkTaskDefinition("trackedSink", "git");
    WorkflowConfiguration config = createWorkflowConfiguration(true);

    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("testProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    // Verify subprocess was added (stage status tracking adds listeners)
    boolean found = false;
    for (FlowElement element : process.getFlowElements()) {
      if ("trackedSink".equals(element.getId())) {
        found = true;
        break;
      }
    }
    assertTrue(found, "Subprocess should be added");

    // Verify boundary event was added
    assertNotNull(sinkTask.getRuntimeExceptionBoundaryEvent());
  }

  @Test
  void testSinkTaskWithDifferentSinkTypes() {
    String[] sinkTypes = {"git", "webhook", "httpEndpoint"};

    for (String sinkType : sinkTypes) {
      SinkTaskDefinition definition = createSinkTaskDefinition("sink_" + sinkType, sinkType);
      WorkflowConfiguration config = createWorkflowConfiguration(false);

      SinkTask sinkTask = new SinkTask(definition, config);

      BpmnModel model = new BpmnModel();
      Process process = new Process();
      process.setId("testProcess_" + sinkType);
      model.addProcess(process);

      sinkTask.addToWorkflow(model, process);

      boolean found = false;
      for (FlowElement element : process.getFlowElements()) {
        if (("sink_" + sinkType).equals(element.getId())) {
          found = true;
          break;
        }
      }
      assertTrue(found, "Subprocess for " + sinkType + " should be created");
    }
  }

  @Test
  void testSinkTaskWithAllConfigOptions() {
    SinkTaskDefinition definition = createFullSinkTaskDefinition();
    WorkflowConfiguration config = createWorkflowConfiguration(true);

    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("fullConfigProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    boolean found = false;
    SubProcess subProcess = null;
    for (FlowElement element : process.getFlowElements()) {
      if ("fullConfigSink".equals(element.getId()) && element instanceof SubProcess) {
        found = true;
        subProcess = (SubProcess) element;
        break;
      }
    }
    assertTrue(found, "Subprocess should be found");
    assertNotNull(subProcess);

    // Verify the service task exists
    FlowElement serviceTask = subProcess.getFlowElement("fullConfigSink.executeSink");
    assertNotNull(serviceTask, "Service task should exist in subprocess");
  }

  @Test
  void testBoundaryEventAttachment() {
    SinkTaskDefinition definition = createSinkTaskDefinition("boundaryTestSink", "webhook");
    WorkflowConfiguration config = createWorkflowConfiguration(true);

    SinkTask sinkTask = new SinkTask(definition, config);

    assertNotNull(sinkTask.getRuntimeExceptionBoundaryEvent());
    // Verify boundary event has the expected ID pattern
    assertTrue(
        sinkTask
            .getRuntimeExceptionBoundaryEvent()
            .getId()
            .contains("runtimeExceptionBoundaryEvent"),
        "Boundary event should have correct ID pattern");
    // Verify attached reference is set (the Activity object)
    assertNotNull(
        sinkTask.getRuntimeExceptionBoundaryEvent().getAttachedToRef(),
        "Boundary event should have attached reference");
    assertEquals(
        "boundaryTestSink",
        sinkTask.getRuntimeExceptionBoundaryEvent().getAttachedToRef().getId(),
        "Attached subprocess should have correct ID");
  }

  @Test
  void testEntityListVariableInInputNamespaceMap() {
    SinkTaskDefinition definition = createSinkTaskDefinition("batchSink", "git");
    WorkflowConfiguration config = createWorkflowConfiguration(false);

    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("testProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    SubProcess subProcess = findSubProcess(process, "batchSink");
    assertNotNull(subProcess, "Subprocess should exist");

    ServiceTask serviceTask = (ServiceTask) subProcess.getFlowElement("batchSink.executeSink");
    assertNotNull(serviceTask, "Service task should exist");

    // Find the inputNamespaceMapExpr field extension
    FieldExtension namespaceMapExt =
        serviceTask.getFieldExtensions().stream()
            .filter(ext -> "inputNamespaceMapExpr".equals(ext.getFieldName()))
            .findFirst()
            .orElse(null);

    assertNotNull(namespaceMapExt, "inputNamespaceMapExpr field should exist");

    String namespaceMapJson = namespaceMapExt.getStringValue();
    assertNotNull(namespaceMapJson, "Namespace map should not be null");
    assertTrue(
        namespaceMapJson.contains(ENTITY_LIST_VARIABLE),
        "Namespace map should contain entityList variable");
    assertTrue(
        namespaceMapJson.contains(GLOBAL_NAMESPACE),
        "entityList should be mapped to global namespace");
  }

  @Test
  void testBatchModeFieldExtension() {
    SinkTaskDefinition definition = createSinkTaskDefinition("batchModeSink", "git");
    WorkflowConfiguration config = createWorkflowConfiguration(false);

    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("testProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    SubProcess subProcess = findSubProcess(process, "batchModeSink");
    assertNotNull(subProcess, "Subprocess should exist");

    ServiceTask serviceTask = (ServiceTask) subProcess.getFlowElement("batchModeSink.executeSink");
    assertNotNull(serviceTask, "Service task should exist");

    // Find the batchModeExpr field extension
    FieldExtension batchModeExt =
        serviceTask.getFieldExtensions().stream()
            .filter(ext -> "batchModeExpr".equals(ext.getFieldName()))
            .findFirst()
            .orElse(null);

    assertNotNull(batchModeExt, "batchModeExpr field should exist");
    assertEquals("true", batchModeExt.getStringValue(), "batchMode should be true");
  }

  @Test
  void testBatchModeFalse() {
    SinkTaskDefinition definition = createSinkTaskDefinition("singleModeSink", "webhook");
    // Set batch mode to false
    definition.getConfig().setBatchMode(false);
    WorkflowConfiguration config = createWorkflowConfiguration(false);

    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("testProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    SubProcess subProcess = findSubProcess(process, "singleModeSink");
    assertNotNull(subProcess, "Subprocess should exist");

    ServiceTask serviceTask = (ServiceTask) subProcess.getFlowElement("singleModeSink.executeSink");
    assertNotNull(serviceTask, "Service task should exist");

    FieldExtension batchModeExt =
        serviceTask.getFieldExtensions().stream()
            .filter(ext -> "batchModeExpr".equals(ext.getFieldName()))
            .findFirst()
            .orElse(null);

    assertNotNull(batchModeExt, "batchModeExpr field should exist");
    assertEquals("false", batchModeExt.getStringValue(), "batchMode should be false");
  }

  @Test
  void testEntityListDefaultsToGlobalNamespace() {
    String sinkTaskJson =
        """
        {
          "name": "noNamespaceMapSink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "git",
            "syncMode": "overwrite",
            "outputFormat": "yaml",
            "batchMode": true,
            "timeoutSeconds": 300,
            "sinkConfig": {
              "repositoryUrl": "https://github.com/org/repo.git"
            }
          }
        }
        """;
    SinkTaskDefinition definition = JsonUtils.readValue(sinkTaskJson, SinkTaskDefinition.class);

    WorkflowConfiguration config = createWorkflowConfiguration(false);
    SinkTask sinkTask = new SinkTask(definition, config);

    BpmnModel model = new BpmnModel();
    Process process = new Process();
    process.setId("testProcess");
    model.addProcess(process);

    sinkTask.addToWorkflow(model, process);

    SubProcess subProcess = findSubProcess(process, "noNamespaceMapSink");
    ServiceTask serviceTask =
        (ServiceTask) subProcess.getFlowElement("noNamespaceMapSink.executeSink");

    FieldExtension namespaceMapExt =
        serviceTask.getFieldExtensions().stream()
            .filter(ext -> "inputNamespaceMapExpr".equals(ext.getFieldName()))
            .findFirst()
            .orElse(null);

    assertNotNull(
        namespaceMapExt, "inputNamespaceMapExpr field should exist even without explicit map");
    assertTrue(
        namespaceMapExt.getStringValue().contains(ENTITY_LIST_VARIABLE),
        "entityList should be auto-added to namespace map");
  }

  @Test
  void onlyAFailureEdgeLeavingTheNodeCountsAsAFailureBranch() {
    EdgeDefinition failureEdge = edge("gitSink", "notifyOwners", "failure");

    assertTrue(SinkTask.isFailureHandledByBranch("gitSink", List.of(failureEdge)));
    assertFalse(
        SinkTask.isFailureHandledByBranch("gitSink", List.of(edge("gitSink", "end", "success"))));
    assertFalse(
        SinkTask.isFailureHandledByBranch("gitSink", List.of(edge("gitSink", "end", null))));
    assertFalse(
        SinkTask.isFailureHandledByBranch(
            "gitSink", List.of(edge("otherSink", "notifyOwners", "failure"))));
  }

  @Test
  void deployedSinkTaskCarriesWhetherItsFailureIsRoutedToABranch() {
    SinkTaskDefinition definition = createSinkTaskDefinition("gitSink", "git");
    WorkflowConfiguration config = createWorkflowConfiguration(false);
    List<EdgeDefinition> edges =
        List.of(edge("gitSink", "end", "success"), edge("gitSink", "notifyOwners", "failure"));

    assertEquals(
        "true",
        failureHandledByBranchField(NodeFactory.createNode(definition, config, "wf", edges)));
    assertEquals(
        "false",
        failureHandledByBranchField(
            NodeFactory.createNode(
                definition, config, "wf", List.of(edge("gitSink", "end", "success")))));
    assertEquals("false", failureHandledByBranchField(new SinkTask(definition, config)));
  }

  private String failureHandledByBranchField(NodeInterface sinkTask) {
    Process process = new Process();
    sinkTask.addToWorkflow(new BpmnModel(), process);
    ServiceTask serviceTask =
        (ServiceTask) findSubProcess(process, "gitSink").getFlowElement("gitSink.executeSink");
    return serviceTask.getFieldExtensions().stream()
        .filter(ext -> SinkTask.FAILURE_HANDLED_BY_BRANCH_FIELD.equals(ext.getFieldName()))
        .findFirst()
        .map(FieldExtension::getStringValue)
        .orElse(null);
  }

  private static EdgeDefinition edge(String from, String to, String condition) {
    return new EdgeDefinition().withFrom(from).withTo(to).withCondition(condition);
  }

  private SubProcess findSubProcess(Process process, String id) {
    for (FlowElement element : process.getFlowElements()) {
      if (id.equals(element.getId()) && element instanceof SubProcess) {
        return (SubProcess) element;
      }
    }
    return null;
  }

  private SinkTaskDefinition createSinkTaskDefinition(String name, String sinkType) {
    String sinkTaskJson =
        """
        {
          "name": "%s",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "syncMode": "overwrite",
            "outputFormat": "yaml",
            "batchMode": true,
            "timeoutSeconds": 300,
            "sinkConfig": {
              "endpoint": "https://example.com/webhook"
            }
          },
          "inputNamespaceMap": {
            "relatedEntity": "global"
          }
        }
        """
            .formatted(name, sinkType);
    return JsonUtils.readValue(sinkTaskJson, SinkTaskDefinition.class);
  }

  private SinkTaskDefinition createFullSinkTaskDefinition() {
    String fullSinkTaskJson =
        """
        {
          "name": "fullConfigSink",
          "displayName": "Full Config Sink Task",
          "description": "A sink task with all configuration options",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "git",
            "syncMode": "overwrite",
            "outputFormat": "yaml",
            "batchMode": true,
            "timeoutSeconds": 600,
            "sinkConfig": {
              "repositoryUrl": "https://github.com/org/repo.git",
              "branch": "main",
              "basePath": "metadata"
            },
            "entityFilter": {
              "entityTypes": ["table", "dashboard"],
              "domains": ["marketing"]
            },
            "hierarchyConfig": {
              "preserveHierarchy": true,
              "rootPath": "metadata"
            }
          },
          "inputNamespaceMap": {
            "relatedEntity": "global"
          }
        }
        """;
    return JsonUtils.readValue(fullSinkTaskJson, SinkTaskDefinition.class);
  }

  private WorkflowConfiguration createWorkflowConfiguration(boolean storeStageStatus) {
    WorkflowConfiguration config = new WorkflowConfiguration();
    config.setStoreStageStatus(storeStageStatus);
    return config;
  }
}
