package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait;
import org.openmetadata.service.resources.feeds.MessageParser;

@Slf4j
public class RunAppDelegate implements JavaDelegate {
  private Expression inputNamespaceMapExpr;
  private Expression pipelineServiceClientExpr;
  private Expression appNameExpr;
  private Expression waitForCompletionExpr;
  private Expression timeoutSecondsExpr;

  /** One pass of the node: starts the app's run, or checks it; see {@link RunWait}. */
  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      RunWait.requireWait(execution);
      InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);

      String appName = (String) appNameExpr.getValue(execution);
      boolean waitForCompletion =
          Boolean.parseBoolean((String) waitForCompletionExpr.getValue(execution));
      long timeoutMillis = Long.parseLong((String) timeoutSecondsExpr.getValue(execution)) * 1000;

      PipelineServiceClientInterface pipelineServiceClient =
          (PipelineServiceClientInterface) pipelineServiceClientExpr.getValue(execution);

      MessageParser.EntityLink entityLink =
          MessageParser.EntityLink.parse(
              (String)
                  varHandler.getNamespacedVariable(
                      inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                      RELATED_ENTITY_VARIABLE));

      RunWait.record(
          varHandler,
          new RunAppImpl()
              .step(
                  varHandler,
                  pipelineServiceClient,
                  appName,
                  waitForCompletion,
                  timeoutMillis,
                  entityLink));
    } catch (Exception exc) {
      LOG.error(
          "[{}] Failure: ", getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()), exc);
      varHandler.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(exc));
      throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, exc.getMessage());
    }
  }
}
