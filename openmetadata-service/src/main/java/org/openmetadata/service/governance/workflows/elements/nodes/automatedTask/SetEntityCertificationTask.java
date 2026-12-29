package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.Optional;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.CertificationConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.SetEntityCertificationTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.SetEntityCertificationImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

@Deprecated
public class SetEntityCertificationTask extends SingleServiceTaskNode {

  public SetEntityCertificationTask(
      SetEntityCertificationTaskDefinition nodeDefinition, WorkflowConfiguration config) {
    this(nodeDefinition, config, NodeMode.PER_ENTITY);
  }

  public SetEntityCertificationTask(
      SetEntityCertificationTaskDefinition nodeDefinition,
      WorkflowConfiguration config,
      NodeMode batchMode) {
    super(
        nodeDefinition.getName(),
        buildServiceTask(nodeDefinition, batchMode),
        config.getStoreStageStatus(),
        config.getStoreStageStatus());
  }

  private static ServiceTask buildServiceTask(
      SetEntityCertificationTaskDefinition nodeDefinition, NodeMode batchMode) {
    ServiceTask setEntityCertification =
        getSetEntityCertificationServiceTask(
            nodeDefinition.getName(),
            nodeDefinition.getConfig().getCertification(),
            JsonUtils.pojoToJson(nodeDefinition.getInputNamespaceMap()));
    batchMode.addTo(setEntityCertification);
    return setEntityCertification;
  }

  private static ServiceTask getSetEntityCertificationServiceTask(
      String subProcessId,
      CertificationConfiguration.CertificationEnum certification,
      String inputNamespaceMap) {
    FieldExtension certificationExpr =
        new FieldExtensionBuilder()
            .fieldName("certificationExpr")
            .fieldValue(
                Optional.ofNullable(certification)
                    .map(CertificationConfiguration.CertificationEnum::value)
                    .orElse(""))
            .build();
    FieldExtension inputNamespaceMapExpr =
        new FieldExtensionBuilder()
            .fieldName("inputNamespaceMapExpr")
            .fieldValue(inputNamespaceMap)
            .build();

    return new ServiceTaskBuilder()
        .id(getFlowableElementId(subProcessId, "setGlossaryTermStatus"))
        .implementation(SetEntityCertificationImpl.class.getName())
        .addFieldExtension(certificationExpr)
        .addFieldExtension(inputNamespaceMapExpr)
        .build();
  }
}
