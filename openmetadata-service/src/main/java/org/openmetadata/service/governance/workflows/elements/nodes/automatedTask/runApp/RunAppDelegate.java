package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;

import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait;
import org.openmetadata.service.resources.feeds.MessageParser;

/** One pass of the node: starts the app's run, or checks it; see {@link RunWait}. */
public class RunAppDelegate extends RunWait.Step {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression appNameExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  @Override
  protected RunWait.Pass pass(DelegateExecution execution, WorkflowVariableHandler variables) {
    InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
    MessageParser.EntityLink entityLink =
        MessageParser.EntityLink.parse(
            (String)
                variables.getNamespacedVariable(
                    inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                    RELATED_ENTITY_VARIABLE));
    return new RunAppImpl()
        .step(
            variables,
            (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution),
            (String) appNameExpr.getValue(execution),
            Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution)),
            Long.parseLong((String) timeoutSecondsExpr.getValue(execution)) * 1000,
            entityLink);
  }
}
