package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.HashMap;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.RollbackEntityTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.RollbackEntityImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

public class RollbackEntityTask extends SingleServiceTaskNode {

  public RollbackEntityTask(
      RollbackEntityTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    this(nodeDefinition, config, NodeMode.PER_ENTITY);
  }

  public RollbackEntityTask(
      RollbackEntityTaskDefinition nodeDefinition,
      WorkflowConfiguration config,
      NodeMode batchMode) {
    super(
        nodeDefinition.getName(),
        buildServiceTask(nodeDefinition, batchMode),
        config.getStoreStageStatus(),
        false);
  }

  private static ServiceTask buildServiceTask(
      RollbackEntityTaskDefinition nodeDefinition, NodeMode batchMode) {
    ServiceTask rollbackEntityTask =
        getRollbackEntityServiceTask(nodeDefinition.getName(), nodeDefinition);
    batchMode.addTo(rollbackEntityTask);
    return rollbackEntityTask;
  }

  private static ServiceTask getRollbackEntityServiceTask(
      String subProcessId, RollbackEntityTaskDefinition nodeDefinition) {

    // Pass the input namespace map so RollbackEntityImpl can access namespaced variables
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(
                JsonUtils.pojoToJson(
                    nodeDefinition.getInputNamespaceMap() != null
                        ? nodeDefinition.getInputNamespaceMap()
                        : new HashMap<>()))
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "rollbackEntity"))
        .implementation(RollbackEntityImpl.class.getName())
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
