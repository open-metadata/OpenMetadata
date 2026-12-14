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
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.IOParameter;
import org.flowable.bpmn.model.ServiceTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.utils.JsonUtils;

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

  // What the trigger process's filter task judges: the include, exclude and JSON logic filter its
  // trigger declares, as field extensions. The dispatcher judges the same declarations as filter
  // records (TriggerIndexTest), and the filter task turns these into those records.
  @ParameterizedTest(name = "{0}")
  @MethodSource("declarations")
  void theFilterTaskCarriesTheFiltersItsTriggerDeclares(
      String declaration, String config, Map<String, String> extensions) {
    assertEquals(extensions, filterTaskExtensions(config), declaration);
  }

  static Stream<Arguments> declarations() {
    return Stream.of(
        Arguments.of(
            "a seeded approval workflow's exclude",
            """
            {"entityTypes":["glossaryTerm"],"events":["Created","Updated"],
             "exclude":["entityStatus"],"include":[],"filter":{}}
            """,
            Map.of(
                "excludedFieldsExpr", "[\"entityStatus\"]",
                "includeFieldsExpr", "[]",
                "filterExpr", "{}")),
        Arguments.of(
            "no exclude carries none",
            """
            {"entityTypes":["aiApplication"],"events":["Created","Updated"],
             "exclude":[],"include":[],"filter":{}}
            """,
            Map.of("includeFieldsExpr", "[]", "filterExpr", "{}")),
        Arguments.of(
            "include, exclude and a filter by type",
            """
            {"entityTypes":["table"],"events":["Created"],
             "include":["description"],"exclude":["owners"],
             "filter":{"table":"{\\"==\\":[{\\"var\\":\\"description\\"},\\"Draft\\"]}"}}
            """,
            Map.of(
                "excludedFieldsExpr", "[\"owners\"]",
                "includeFieldsExpr", "[\"description\"]",
                "filterExpr",
                    "{\"table\":\"{\\\"==\\\":[{\\\"var\\\":\\\"description\\\"},\\\"Draft\\\"]}\"}")),
        Arguments.of(
            "no filter carries none",
            """
            {"entityTypes":["table"],"events":["Created"]}
            """,
            Map.of("includeFieldsExpr", "[]")));
  }

  private static Map<String, String> filterTaskExtensions(String config) {
    EventBasedEntityTriggerDefinition definition =
        new EventBasedEntityTriggerDefinition()
            .withConfig(JsonUtils.readValue(config, Config.class))
            .withOutput(Set.of("relatedEntity"));
    BpmnModel model = new BpmnModel();
    new EventBasedEntityTrigger("MainWorkflow", "MainWorkflowTrigger", definition)
        .addToWorkflow(model);
    return model
        .getMainProcess()
        .findFlowElementsOfType(ServiceTask.class)
        .getFirst()
        .getFieldExtensions()
        .stream()
        .collect(Collectors.toMap(FieldExtension::getFieldName, FieldExtension::getStringValue));
  }
}
