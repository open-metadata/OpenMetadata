package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.openmetadata.service.governance.workflows.Workflow.INGESTION_PIPELINE_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.getResultFromBoolean;

import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.workflows.WorkflowDelegateFailure;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;

@Slf4j
public class RunIngestionPipelineDelegate implements JavaDelegate {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression shouldRunExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      boolean shouldRun = Boolean.parseBoolean((String) shouldRunExpr.getValue(execution));

      boolean waitForCompletion =
          Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution));
      long timeoutSeconds = Long.parseLong((String) timeoutSecondsExpr.getValue(execution));

      boolean result = true;

      if (shouldRun) {
        PipelineServiceClientInterface pipelineServiceClient =
            (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution);

        UUID ingestionPipelineId =
            (UUID) varHandler.getNodeVariable(INGESTION_PIPELINE_ID_VARIABLE);

        result =
            new RunIngestionPipelineImpl(pipelineServiceClient)
                .execute(ingestionPipelineId, waitForCompletion, timeoutSeconds);
      }

      varHandler.setNodeVariable(RESULT_VARIABLE, getResultFromBoolean(result));
      if (!result) {
        varHandler.setFailure(true);
      }
    } catch (Exception exc) {
      throw WorkflowDelegateFailure.raise(LOG, execution, varHandler, exc);
    }
  }
}
