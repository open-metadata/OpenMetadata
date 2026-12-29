package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.slf4j.Logger;

/**
 * How a node's delegate reports a failure: logged by the delegate's own logger, the stack trace
 * kept in {@code global_exception} for the run's failure record, and the node's runtime error
 * raised, which its error boundary routes to the error end.
 */
public final class WorkflowDelegateFailure {
  private WorkflowDelegateFailure() {}

  /** Records {@code failure} and returns the error for the caller to throw. */
  public static BpmnError raise(
      Logger log,
      DelegateExecution execution,
      WorkflowVariableHandler varHandler,
      Exception failure) {
    log.error(
        "[{}] Failure: ",
        getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()),
        failure);
    varHandler.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(failure));
    return new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, failure.getMessage());
  }
}
