package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.openmetadata.service.governance.workflows.Workflow.INGESTION_PIPELINE_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.getResultFromBoolean;

import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowDelegateFailure;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineMapper;

@Slf4j
public class CreateIngestionPipelineDelegate implements JavaDelegate {
  private Expression pipelineTypeExpr;
  private Expression deployExpr;
  private Expression inputNamespaceMapExpr;
  private Expression ingestionPipelineMapperExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);

      PipelineType pipelineType =
          PipelineType.fromValue((String) pipelineTypeExpr.getValue(execution));
      boolean deploy = Boolean.parseBoolean((String) deployExpr.getValue(execution));
      IngestionPipelineMapper mapper =
          (IngestionPipelineMapper) ingestionPipelineMapperExpr.getValue(execution);

      MessageParser.EntityLink entityLink =
          MessageParser.EntityLink.parse(
              (String)
                  varHandler.getNamespacedVariable(
                      inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                      RELATED_ENTITY_VARIABLE));

      ServiceEntityInterface service =
          Entity.getEntity(entityLink, "owners,ingestionRunner", Include.NON_DELETED);

      CreateIngestionPipelineImpl.CreateIngestionPipelineResult result =
          new CreateIngestionPipelineImpl(mapper).execute(service, pipelineType, deploy);

      varHandler.setNodeVariable(RESULT_VARIABLE, getResultFromBoolean(result.isSuccessful()));
      varHandler.setNodeVariable(INGESTION_PIPELINE_ID_VARIABLE, result.getIngestionPipelineId());

      if (!result.isSuccessful()) {
        varHandler.setFailure(true);
      }

    } catch (Exception exc) {
      throw WorkflowDelegateFailure.raise(LOG, execution, varHandler, exc);
    }
  }
}
