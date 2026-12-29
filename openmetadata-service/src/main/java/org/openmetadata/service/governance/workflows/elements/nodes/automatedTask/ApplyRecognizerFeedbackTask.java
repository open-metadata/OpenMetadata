package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.HashMap;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.ApplyRecognizerFeedbackTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.ApplyRecognizerFeedbackImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

public class ApplyRecognizerFeedbackTask extends SingleServiceTaskNode {

  public ApplyRecognizerFeedbackTask(
      ApplyRecognizerFeedbackTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    super(
        nodeDefinition.getName(),
        getApplyRecognizerFeedbackServiceTask(
            nodeDefinition.getName(),
            JsonUtils.pojoToJson(
                nodeDefinition.getInputNamespaceMap() != null
                    ? nodeDefinition.getInputNamespaceMap()
                    : new HashMap<>())),
        config.getStoreStageStatus(),
        config.getStoreStageStatus());
  }

  private static ServiceTask getApplyRecognizerFeedbackServiceTask(
      String subProcessId, String inputNamespaceMap) {
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(inputNamespaceMap)
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "applyRecognizerFeedback"))
        .implementation(ApplyRecognizerFeedbackImpl.class.getName())
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
