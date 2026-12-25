package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.openmetadata.service.governance.workflows.Workflow.INGESTION_PIPELINE_ID_VARIABLE;

import java.util.Optional;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunPort;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunningStep;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep;

/** One pass of the node: deploys the pipeline and starts its run, or checks the run it started. */
public class RunIngestionPipelineDelegate extends WaitingStep {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression shouldRunExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  @Override
  protected Pass pass(DelegateExecution execution, NodeRun run) {
    return new RunningStep(
            new PipelineRun(
                new RunIngestionPipelineImpl(
                    (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution)),
                (UUID) run.variables().getNodeVariable(INGESTION_PIPELINE_ID_VARIABLE),
                Boolean.parseBoolean((String) shouldRunExpr.getValue(execution)),
                Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution)),
                Long.parseLong((String) timeoutSecondsExpr.getValue(execution)) * 1000))
        .pass(run);
  }

  // The values of this pass: Flowable shares a delegate between the executions of its task.
  private record PipelineRun(
      RunIngestionPipelineImpl pipelines,
      UUID pipelineId,
      boolean shouldRun,
      boolean waitForCompletion,
      long timeoutMillis)
      implements RunPort {

    @Override
    public Start start(NodeRun run) {
      Start start = Start.NOT_NEEDED;
      if (shouldRun) {
        run.ingestionRun(pipelines.deployAndRun(pipelineId, run.idempotencyKey()));
        start = Start.STARTED;
      } else {
        pipelines.deploy(pipelineId);
      }
      return start;
    }

    @Override
    public Optional<Boolean> outcomeSince(NodeRun run, long startedAt) {
      return pipelines.outcome(run.ingestionRun().orElseThrow(), startedAt, timeoutMillis);
    }

    @Override
    public long timeoutMillis(NodeRun run) {
      return timeoutMillis;
    }

    @Override
    public boolean waitsForCompletion(NodeRun run) {
      return waitForCompletion;
    }
  }
}
