package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.HashMap;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.CheckChangeDescriptionTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.CheckChangeDescriptionTaskImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

@Slf4j
public class CheckChangeDescriptionTask extends SingleServiceTaskNode {

  public CheckChangeDescriptionTask(
      CheckChangeDescriptionTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    this(nodeDefinition, config, NodeMode.PER_ENTITY);
  }

  public CheckChangeDescriptionTask(
      CheckChangeDescriptionTaskDefinition nodeDefinition,
      WorkflowConfiguration config,
      NodeMode batchMode) {
    super(
        nodeDefinition.getName(),
        buildServiceTask(nodeDefinition, batchMode),
        config.getStoreStageStatus(),
        config.getStoreStageStatus());
  }

  private static ServiceTask buildServiceTask(
      CheckChangeDescriptionTaskDefinition nodeDefinition, NodeMode batchMode) {
    ServiceTask checkChangeDescriptionTask =
        getCheckChangeDescriptionServiceTask(
            nodeDefinition.getName(),
            nodeDefinition.getConfig() != null && nodeDefinition.getConfig().getCondition() != null
                ? nodeDefinition.getConfig().getCondition().value()
                : "OR",
            nodeDefinition.getConfig() != null
                ? JsonUtils.pojoToJson(nodeDefinition.getConfig().getRules())
                : "{}",
            JsonUtils.pojoToJson(
                nodeDefinition.getInputNamespaceMap() != null
                    ? nodeDefinition.getInputNamespaceMap()
                    : new HashMap<>()));
    batchMode.addTo(checkChangeDescriptionTask);
    return checkChangeDescriptionTask;
  }

  private static ServiceTask getCheckChangeDescriptionServiceTask(
      String subProcessId, String condition, String rules, String inputNamespaceMap) {
    LOG.debug("CheckChangeDescriptionTask: condition = {}", condition);
    LOG.debug("CheckChangeDescriptionTask: rules = {}", rules);
    LOG.debug("CheckChangeDescriptionTask: inputNamespaceMap = {}", inputNamespaceMap);

    FieldExtension conditionExpr =
        new FieldExtensionBuilder().fieldName("conditionExpr").fieldValue(condition).build();
    FieldExtension rulesExpr =
        new FieldExtensionBuilder().fieldName("rulesExpr").fieldValue(rules).build();
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(inputNamespaceMap)
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "checkChangeDescriptionTask"))
        .implementation(CheckChangeDescriptionTaskImpl.class.getName())
        .addFieldExtension(conditionExpr)
        .addFieldExtension(rulesExpr)
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
