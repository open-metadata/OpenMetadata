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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.List;
import java.util.Set;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.IOParameter;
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
}
