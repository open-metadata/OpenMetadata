package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.DataCompletenessTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.DataCompletenessImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

@Slf4j
public class DataCompletenessTask extends SingleServiceTaskNode {

  public DataCompletenessTask(
      DataCompletenessTaskDefinition nodeDefinition, WorkflowConfiguration workflowConfig) {
    super(
        nodeDefinition.getName(),
        getDataCompletenessServiceTask(nodeDefinition.getName(), nodeDefinition),
        workflowConfig.getStoreStageStatus(),
        workflowConfig.getStoreStageStatus());
  }

  private static ServiceTask getDataCompletenessServiceTask(
      String parentId, DataCompletenessTaskDefinition nodeDefinition) {

    // Get configuration with defaults if null
    var config = nodeDefinition.getConfig();

    List<FieldExtension> fieldExtensions =
        List.of(
            new FieldExtensionBuilder()
                .fieldName("fieldsToCheckExpr")
                .fieldValue(JsonUtils.pojoToJson(config.getFieldsToCheck()))
                .build(),
            new FieldExtensionBuilder()
                .fieldName("qualityBandsExpr")
                .fieldValue(JsonUtils.pojoToJson(config.getQualityBands()))
                .build(),
            new FieldExtensionBuilder()
                .fieldName("inputNamespaceMapExpr")
                .fieldValue(
                    JsonUtils.pojoToJson(
                        nodeDefinition.getInputNamespaceMap() != null
                            ? nodeDefinition.getInputNamespaceMap()
                            : new java.util.HashMap<>()))
                .build());

    ServiceTaskBuilder builder =
        new ServiceTaskBuilder()
            .id(getFlowableElementId(parentId, "dataCompletenessTask"))
            .implementation(DataCompletenessImpl.class.getName());

    for (FieldExtension fieldExtension : fieldExtensions) {
      builder.addFieldExtension(fieldExtension);
    }

    return builder.build();
  }
}
