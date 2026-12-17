package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.INGESTION_PIPELINE_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Start;

@Slf4j
public class RunIngestionPipelineDelegate implements JavaDelegate {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression shouldRunExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  /** One pass of the node: starts the run, or checks the run it started; see {@link RunWait}. */
  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      RunWait.requireWait(execution);
      boolean shouldRun = Boolean.parseBoolean((String) shouldRunExpr.getValue(execution));
      boolean waitForCompletion =
          Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution));
      long timeoutMillis = Long.parseLong((String) timeoutSecondsExpr.getValue(execution)) * 1000;
      UUID ingestionPipelineId = (UUID) varHandler.getNodeVariable(INGESTION_PIPELINE_ID_VARIABLE);
      RunWait.record(
          varHandler,
          RunWait.runStep(
              varHandler,
              timeoutMillis,
              waitForCompletion,
              () -> shouldRun ? start(execution, ingestionPipelineId) : Start.NOT_NEEDED,
              startedAt ->
                  RunIngestionPipelineImpl.outcome(ingestionPipelineId, startedAt, timeoutMillis)));
    } catch (Exception exc) {
      LOG.error(
          "[{}] Failure: ", getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()), exc);
      varHandler.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(exc));
      throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, exc.getMessage());
    }
  }

  private Start start(DelegateExecution execution, UUID ingestionPipelineId) {
    PipelineServiceClientInterface pipelineServiceClient =
        (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution);
    return new RunIngestionPipelineImpl(pipelineServiceClient).start(ingestionPipelineId);
  }
}
