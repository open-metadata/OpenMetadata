package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.SetGlossaryTermStatusTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.SetGlossaryTermStatusImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

@Deprecated
public class SetGlossaryTermStatusTask extends SingleServiceTaskNode {

  public SetGlossaryTermStatusTask(
      SetGlossaryTermStatusTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    this(nodeDefinition, config, NodeMode.PER_ENTITY);
  }

  public SetGlossaryTermStatusTask(
      SetGlossaryTermStatusTaskDefinition nodeDefinition,
      WorkflowConfiguration config,
      NodeMode batchMode) {
    super(
        nodeDefinition.getName(),
        buildServiceTask(nodeDefinition, batchMode),
        config.getStoreStageStatus(),
        config.getStoreStageStatus());
  }

  private static ServiceTask buildServiceTask(
      SetGlossaryTermStatusTaskDefinition nodeDefinition, NodeMode batchMode) {
    ServiceTask setGlossaryTermStatus =
        getSetGlossaryTermStatusServiceTask(
            nodeDefinition.getName(),
            nodeDefinition.getConfig().getGlossaryTermStatus().toString(),
            JsonUtils.pojoToJson(nodeDefinition.getInputNamespaceMap()));
    batchMode.addTo(setGlossaryTermStatus);
    return setGlossaryTermStatus;
  }

  private static ServiceTask getSetGlossaryTermStatusServiceTask(
      String subProcessId, String status, String inputNamespaceMap) {
    FieldExtension statusExpr =
        new FieldExtensionBuilder().fieldName("statusExpr").fieldValue(status).build();
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(inputNamespaceMap)
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "setGlossaryTermStatus"))
        .implementation(SetGlossaryTermStatusImpl.class.getName())
        .addFieldExtension(statusExpr)
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
