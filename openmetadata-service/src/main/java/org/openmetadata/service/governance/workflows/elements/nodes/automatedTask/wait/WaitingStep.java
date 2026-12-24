/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait;

import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.service.jdbi3.DeadlockRetry;

/**
 * The delegate of a step that waits, wired by {@link WaitLoop}. A subclass decides one pass; this
 * keeps the decision for the loop and ends the node once it is done. A permanent failure sends the
 * node down its error path and fails the run; a transient one is rethrown, so the unit rolls back
 * and Flowable runs the job again.
 */
@Slf4j
public abstract class WaitingStep implements JavaDelegate {

  /** What one pass decided: run the step again after a wait, or end the node. */
  public sealed interface Pass {
    record Wait(Duration interval) implements Pass {}

    record Done(boolean succeeded) implements Pass {}
  }

  /** One pass of the step. */
  protected abstract Pass pass(DelegateExecution execution, NodeRun run);

  @Override
  public final void execute(DelegateExecution execution) {
    NodeRun run = NodeRun.of(execution);
    try {
      requireLoop(execution);
      run.record(pass(execution, run));
    } catch (RuntimeException failure) {
      if (DeadlockRetry.isTransient(failure) || isRemoteFailure(failure)) {
        throw failure;
      }
      LOG.error(
          "[{}] Failure: ",
          getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()),
          failure);
      run.variables().setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(failure));
      // The error ends the run at its Error end event, so no failure branch runs. A periodic
      // batch's trigger reads this persisted flag, not the exception, to record the failure.
      run.variables().setGlobalVariable(FAILURE_VARIABLE, true);
      OutsideStep.fail(execution, failure.getMessage());
    }
  }

  /** Another system answering 503 or timing out. */
  private static boolean isRemoteFailure(Throwable failure) {
    return ExceptionUtils.getThrowableList(failure).stream()
        .anyMatch(
            link ->
                link instanceof SocketTimeoutException
                    || link instanceof HttpTimeoutException
                    || link instanceof WebApplicationException web
                        && web.getResponse() != null
                        && web.getResponse().getStatus()
                            == Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
  }

  // A run of a definition deployed before nodes waited on a timer has no loop: its node would end
  // right after the first pass, waiting or not. It fails before the pass starts anything.
  private static void requireLoop(DelegateExecution execution) {
    if (!WaitLoop.isIn(execution)) {
      throw new IllegalStateException(
          "This workflow run was deployed before its nodes could wait: run it again");
    }
  }
}
