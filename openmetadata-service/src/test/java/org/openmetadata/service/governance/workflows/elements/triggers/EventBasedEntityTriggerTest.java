/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.governance.workflows.elements.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.List;
import java.util.Set;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.IOParameter;
import org.flowable.bpmn.model.SignalEventDefinition;
import org.flowable.bpmn.model.StartEvent;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;

class EventBasedEntityTriggerTest {

  @Test
  void callActivityPassesChangedByBotToMainWorkflow() {
    EventBasedEntityTriggerDefinition definition =
        new EventBasedEntityTriggerDefinition()
            .withConfig(
                new Config()
                    .withEntityTypes(Set.of("glossaryTerm"))
                    .withEvents(Set.of(Event.UPDATED)))
            .withOutput(Set.of("relatedEntity", "updatedBy"));

    EventBasedEntityTrigger trigger =
        new EventBasedEntityTrigger("MainWorkflow", "MainWorkflowTrigger", definition);
    BpmnModel model = new BpmnModel();
    trigger.addToWorkflow(model);

    CallActivity callActivity =
        model.getMainProcess().findFlowElementsOfType(CallActivity.class).getFirst();
    String expected = getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGED_BY_BOT_VARIABLE);
    List<IOParameter> matching =
        callActivity.getInParameters().stream()
            .filter(
                param -> expected.equals(param.getSource()) && expected.equals(param.getTarget()))
            .toList();

    assertEquals(1, matching.size());
    assertTrue(
        callActivity.getInParameters().stream()
            .anyMatch(param -> expected.equals(param.getTarget())));
  }

  @Test
  void aWorkflowListeningToUpdatesAlsoStartsOnInheritedChanges() {
    BpmnModel model = deploy(definition(Set.of(Event.UPDATED)), false);

    List<StartEvent> inherited = startEventsOn(model, inheritedSignal());
    assertEquals(1, inherited.size());
    assertTrue(inherited.getFirst().isAsynchronousLeave());
    assertTrue(passes(model, INHERITED_CHANGE_VARIABLE));
    assertFalse(startEventsOn(model, ownChangeSignal()).getFirst().isAsynchronousLeave());
  }

  @Test
  void aWorkflowListeningOnlyToCreatesNeverStartsOnInheritedChanges() {
    BpmnModel model = deploy(definition(Set.of(Event.CREATED)), false);

    assertTrue(startEventsOn(model, inheritedSignal()).isEmpty());
    assertFalse(passes(model, INHERITED_CHANGE_VARIABLE));
  }

  @Test
  void aWorkflowHoldingEditsNeverStartsOnInheritedChanges() {
    BpmnModel model = deploy(definition(Set.of(Event.UPDATED)), true);

    assertTrue(startEventsOn(model, inheritedSignal()).isEmpty());
    assertFalse(passes(model, INHERITED_CHANGE_VARIABLE));
  }

  @Test
  void theFanOutAndTheDeployedTriggerAgreeOnWhichWorkflowsStart() {
    assertTrue(
        EventBasedEntityTrigger.startsOnInheritedChanges(List.of("Created", "Updated"), false));
    assertFalse(EventBasedEntityTrigger.startsOnInheritedChanges(List.of("Created"), false));
    assertFalse(EventBasedEntityTrigger.startsOnInheritedChanges(List.of("Updated"), true));
    assertFalse(EventBasedEntityTrigger.startsOnInheritedChanges(null, false));
    assertEquals(
        !startEventsOn(deploy(definition(Set.of(Event.UPDATED)), false), inheritedSignal())
            .isEmpty(),
        EventBasedEntityTrigger.startsOnInheritedChanges(List.of("Updated"), false));
  }

  private static EventBasedEntityTriggerDefinition definition(Set<Event> events) {
    return new EventBasedEntityTriggerDefinition()
        .withConfig(new Config().withEntityTypes(Set.of("table")).withEvents(events))
        .withOutput(Set.of("relatedEntity", "updatedBy"));
  }

  private static BpmnModel deploy(
      EventBasedEntityTriggerDefinition definition, boolean changeRequestHook) {
    BpmnModel model = new BpmnModel();
    new EventBasedEntityTrigger(
            "MainWorkflow", "MainWorkflowTrigger", definition, changeRequestHook, Set.of())
        .addToWorkflow(model);
    return model;
  }

  private static String inheritedSignal() {
    return EventBasedEntityTrigger.getInheritedChangeSignalId("table");
  }

  private static String ownChangeSignal() {
    return EventBasedEntityTrigger.getEntitySignalId("table", Event.UPDATED.toString());
  }

  private static List<StartEvent> startEventsOn(BpmnModel model, String signalId) {
    return model.getMainProcess().findFlowElementsOfType(StartEvent.class).stream()
        .filter(
            start ->
                start.getEventDefinitions().stream()
                    .anyMatch(
                        definition ->
                            definition instanceof SignalEventDefinition signal
                                && signalId.equals(signal.getSignalRef())))
        .toList();
  }

  private static boolean passes(BpmnModel model, String variable) {
    String namespaced = getNamespacedVariableName(GLOBAL_NAMESPACE, variable);
    return model
        .getMainProcess()
        .findFlowElementsOfType(CallActivity.class)
        .getFirst()
        .getInParameters()
        .stream()
        .anyMatch(param -> namespaced.equals(param.getTarget()));
  }
}
