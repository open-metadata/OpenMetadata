package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;

import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.type.Include;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunPort;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunningStep;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * One pass of the node: starts the app's run for the service, or checks the run it started. An app
 * this node does not run succeeds at once.
 */
@Slf4j
public class RunAppDelegate extends WaitingStep {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression appNameExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  @Override
  protected Pass pass(DelegateExecution execution, NodeRun run) {
    InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
    MessageParser.EntityLink entityLink =
        MessageParser.EntityLink.parse(
            (String)
                run.variables()
                    .getNamespacedVariable(
                        inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                        RELATED_ENTITY_VARIABLE));
    RunAppImpl apps =
        new RunAppImpl(
            (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution));
    boolean waitForCompletion =
        Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution));
    long timeoutMillis = Long.parseLong((String) timeoutSecondsExpr.getValue(execution)) * 1000;
    return apps.findRunnableApp((String) appNameExpr.getValue(execution))
        .map(
            app ->
                new RunningStep(new AppRun(apps, app, entityLink, waitForCompletion, timeoutMillis))
                    .pass(run))
        .orElse(new Pass.Done(true));
  }

  // The values of this pass: Flowable shares a delegate between the executions of its task.
  private record AppRun(
      RunAppImpl apps,
      App app,
      MessageParser.EntityLink entityLink,
      boolean waitForCompletion,
      long timeoutMillis)
      implements RunPort {

    @Override
    public Start start(NodeRun run) {
      ServiceEntityInterface service = Entity.getEntity(entityLink, "owners", Include.NON_DELETED);
      return apps.start(app, service, run);
    }

    @Override
    public Optional<Boolean> outcomeSince(NodeRun run, long startedAt) {
      return apps.outcome(app, run, startedAt, timeoutMillis);
    }

    @Override
    public long timeoutMillis(NodeRun run) {
      return timeoutMillis;
    }

    @Override
    public boolean waitsForCompletion(NodeRun run) {
      return waitForCompletion;
    }

    @Override
    public void onDone(NodeRun run, boolean succeeded) {
      if (!RunAppImpl.isInternal(app)) {
        apps.restorePipeline(app);
      }
      if (!succeeded) {
        LOG.warn(
            "[GovernanceWorkflows] '{}' failed for '{}'",
            app.getDisplayName(),
            entityLink.getEntityFQN());
      }
    }
  }
}
