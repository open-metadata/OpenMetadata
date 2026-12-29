package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.HashMap;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.CheckEntityAttributesTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.CheckEntityAttributesImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

@Slf4j
public class CheckEntityAttributesTask extends SingleServiceTaskNode {

  public CheckEntityAttributesTask(
      CheckEntityAttributesTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    this(nodeDefinition, config, NodeMode.PER_ENTITY);
  }

  public CheckEntityAttributesTask(
      CheckEntityAttributesTaskDefinition nodeDefinition,
      WorkflowConfiguration config,
      NodeMode batchMode) {
    super(
        nodeDefinition.getName(),
        buildServiceTask(nodeDefinition, batchMode),
        config.getStoreStageStatus(),
        config.getStoreStageStatus());
  }

  private static ServiceTask buildServiceTask(
      CheckEntityAttributesTaskDefinition nodeDefinition, NodeMode batchMode) {
    ServiceTask checkEntityAttributes =
        getCheckEntityAttributesServiceTask(
            nodeDefinition.getName(),
            nodeDefinition.getConfig().getRules(),
            JsonUtils.pojoToJson(
                nodeDefinition.getInputNamespaceMap() != null
                    ? nodeDefinition.getInputNamespaceMap()
                    : new HashMap<>()));
    batchMode.addTo(checkEntityAttributes);
    return checkEntityAttributes;
  }

  private static ServiceTask getCheckEntityAttributesServiceTask(
      String subProcessId, String rules, String inputNamespaceMap) {
    LOG.debug("CheckEntityAttributesTask: rules = {}", rules);
    LOG.debug("CheckEntityAttributesTask: inputNamespaceMap = {}", inputNamespaceMap);
    FieldExtension rulesExpr =
        new FieldExtensionBuilder().fieldName("rulesExpr").fieldValue(rules).build();
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(inputNamespaceMap)
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "checkEntityAttributes"))
        .implementation(CheckEntityAttributesImpl.class.getName())
        .addFieldExtension(rulesExpr)
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
