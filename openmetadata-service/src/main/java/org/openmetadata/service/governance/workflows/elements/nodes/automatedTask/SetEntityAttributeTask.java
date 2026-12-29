package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.HashMap;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.SetEntityAttributeTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.SetEntityAttributeImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

public class SetEntityAttributeTask extends SingleServiceTaskNode {

  public SetEntityAttributeTask(
      SetEntityAttributeTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    this(nodeDefinition, config, NodeMode.PER_ENTITY);
  }

  public SetEntityAttributeTask(
      SetEntityAttributeTaskDefinition nodeDefinition,
      WorkflowConfiguration config,
      NodeMode batchMode) {
    super(
        nodeDefinition.getName(),
        buildServiceTask(nodeDefinition, batchMode),
        config.getStoreStageStatus(),
        config.getStoreStageStatus());
  }

  private static ServiceTask buildServiceTask(
      SetEntityAttributeTaskDefinition nodeDefinition, NodeMode batchMode) {
    ServiceTask setEntityAttribute =
        getSetEntityAttributeServiceTask(
            nodeDefinition.getName(),
            nodeDefinition.getConfig().getFieldName(),
            nodeDefinition.getConfig().getFieldValue(),
            JsonUtils.pojoToJson(
                nodeDefinition.getInputNamespaceMap() != null
                    ? nodeDefinition.getInputNamespaceMap()
                    : new HashMap<>()));
    batchMode.addTo(setEntityAttribute);
    return setEntityAttribute;
  }

  private static ServiceTask getSetEntityAttributeServiceTask(
      String subProcessId, String fieldName, String fieldValue, String inputNamespaceMap) {
    FieldExtension fieldNameExpr =
        new FieldExtensionBuilder()
            .fieldName("fieldNameExpr")
            .fieldValue(fieldName != null ? fieldName : "")
            .build();
    FieldExtension fieldValueExpr =
        new FieldExtensionBuilder()
            .fieldName("fieldValueExpr")
            .fieldValue(fieldValue != null ? fieldValue : "")
            .build();
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(inputNamespaceMap)
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "setEntityAttribute"))
        .implementation(SetEntityAttributeImpl.class.getName())
        .addFieldExtension(fieldNameExpr)
        .addFieldExtension(fieldValueExpr)
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
