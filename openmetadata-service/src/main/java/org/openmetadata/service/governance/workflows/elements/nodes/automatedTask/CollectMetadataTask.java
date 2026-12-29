package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import java.util.LinkedHashMap;
import java.util.Map;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.CollectMetadataTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.CollectMetadataImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;

public class CollectMetadataTask extends SingleServiceTaskNode {

  public CollectMetadataTask(
      final CollectMetadataTaskDefinition node,
      final WorkflowConfiguration configuration,
      final String workflowName) {
    super(
        node.getName(),
        serviceTask(node, workflowName),
        Boolean.TRUE.equals(configuration.getStoreStageStatus()),
        configuration.getStoreStageStatus());
  }

  private static ServiceTask serviceTask(
      final CollectMetadataTaskDefinition node, final String workflowName) {
    final var builder =
        new ServiceTaskBuilder()
            .id(getFlowableElementId(node.getName(), "collectMetadata"))
            .implementation(CollectMetadataImpl.class.getName());
    // Ordered: the fields are written into the BPMN in this order, and the server compares that
    // BPMN
    // byte for byte with its deployment on every start, so it must be the same in every JVM.
    final Map<String, String> fields = new LinkedHashMap<>();
    fields.put("configurationExpr", JsonUtils.pojoToJson(node.getConfig()));
    fields.put(
        "inputNamespaceMapExpr",
        JsonUtils.pojoToJson(
            node.getInputNamespaceMap() != null ? node.getInputNamespaceMap() : Map.of()));
    fields.put("workflowNameExpr", workflowName);
    fields.put("nodeNameExpr", node.getName());
    fields.forEach(
        (name, value) ->
            builder.addFieldExtension(
                new FieldExtensionBuilder().fieldName(name).fieldValue(value).build()));
    return builder.build();
  }
}
