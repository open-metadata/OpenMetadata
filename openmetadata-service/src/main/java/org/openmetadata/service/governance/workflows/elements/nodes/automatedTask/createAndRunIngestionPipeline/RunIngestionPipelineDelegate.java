package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.openmetadata.service.governance.workflows.Workflow.INGESTION_PIPELINE_ID_VARIABLE;

import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Start;

/** One pass of the node: starts the run, or checks the run it started; see {@link RunWait}. */
public class RunIngestionPipelineDelegate extends RunWait.Step {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression shouldRunExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  @Override
  protected RunWait.Pass pass(DelegateExecution execution, WorkflowVariableHandler variables) {
    boolean shouldRun = Boolean.parseBoolean((String) shouldRunExpr.getValue(execution));
    long timeoutMillis = Long.parseLong((String) timeoutSecondsExpr.getValue(execution)) * 1000;
    UUID ingestionPipelineId = (UUID) variables.getNodeVariable(INGESTION_PIPELINE_ID_VARIABLE);
    return RunWait.runStep(
        variables,
        timeoutMillis,
        Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution)),
        () -> shouldRun ? start(execution, ingestionPipelineId) : Start.NOT_NEEDED,
        startedAt ->
            RunIngestionPipelineImpl.outcome(ingestionPipelineId, startedAt, timeoutMillis));
  }

  private Start start(DelegateExecution execution, UUID ingestionPipelineId) {
    PipelineServiceClientInterface pipelineServiceClient =
        (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution);
    return new RunIngestionPipelineImpl(pipelineServiceClient).start(ingestionPipelineId);
  }
}
