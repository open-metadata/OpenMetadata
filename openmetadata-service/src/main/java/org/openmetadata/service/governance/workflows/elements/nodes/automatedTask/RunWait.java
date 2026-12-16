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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.Workflow.getResultFromBoolean;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.Optional;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;

/**
 * Waits for an ingestion or app run as a BPMN loop: a timer, then one status check, until the check
 * finds the run over or past its timeout. Each check is a short job that commits, so a run holds no
 * connection, transaction or row while it waits
 * (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction).
 *
 * <p>A step records its outcome with {@link #record}: empty while the run goes on, else whether it
 * succeeded, which becomes the node's result.
 */
public final class RunWait {
  public static final String WAITING_VARIABLE = "waitingForRun";
  public static final String STARTED_AT_VARIABLE = "runStartedAt";
  static final String POLL_INTERVAL = "PT30S";

  private RunWait() {}

  /** Adds the wait after {@code start}, the step that starts the run, and before {@code end}. */
  public static void add(SubProcess subProcess, FlowNode start, ServiceTask check, FlowNode end) {
    String waiting = getNamespacedVariableName(subProcess.getId(), WAITING_VARIABLE);
    IntermediateCatchEvent timer = timer(getFlowableElementId(subProcess.getId(), "waitForRun"));
    subProcess.addFlowElement(timer);
    subProcess.addFlowElement(check);
    subProcess.addFlowElement(new SequenceFlow(timer.getId(), check.getId()));
    // Looked up by a quoted name: a node name may hold '-' or '.', which would not parse as a
    // variable reference. It is a BPMN id, an XML NCName, so it holds no quote to escape.
    String isWaiting = "variables:get('" + waiting + "')";
    for (FlowNode step : new FlowNode[] {start, check}) {
      subProcess.addFlowElement(flow(step, timer, "${" + isWaiting + "}"));
      subProcess.addFlowElement(flow(step, end, "${!" + isWaiting + "}"));
    }
  }

  /** Records a step's outcome: empty keeps the node waiting, a value ends it with that result. */
  public static void record(WorkflowVariableHandler variables, Optional<Boolean> succeeded) {
    variables.setNodeVariable(WAITING_VARIABLE, succeeded.isEmpty());
    succeeded.ifPresent(
        success -> {
          variables.setNodeVariable(RESULT_VARIABLE, getResultFromBoolean(success));
          variables.setFailure(!success);
        });
  }

  /** {@code outcome}, or a failure once {@code deadline} (epoch millis) has passed without one. */
  public static Optional<Boolean> orFailedAfter(Optional<Boolean> outcome, long deadline) {
    return outcome.or(
        () -> System.currentTimeMillis() < deadline ? Optional.empty() : Optional.of(false));
  }

  private static IntermediateCatchEvent timer(String id) {
    TimerEventDefinition interval = new TimerEventDefinition();
    interval.setTimeDuration(POLL_INTERVAL);
    IntermediateCatchEvent timer = new IntermediateCatchEvent();
    timer.setId(id);
    timer.setName(id);
    timer.addEventDefinition(interval);
    return timer;
  }

  private static SequenceFlow flow(FlowNode from, FlowNode to, String condition) {
    SequenceFlow flow = new SequenceFlow(from.getId(), to.getId());
    flow.setConditionExpression(condition);
    return flow;
  }
}
