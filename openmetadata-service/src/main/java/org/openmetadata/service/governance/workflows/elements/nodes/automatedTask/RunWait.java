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
import java.util.function.LongFunction;
import java.util.function.Supplier;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;

/**
 * Lets a node's step wait without holding its job: for an ingestion or app run to end, or before
 * it tries again. While the step leaves {@link #WAITING_VARIABLE} set, the node waits on a timer and
 * then runs the step again, in the timer's job. Each pass is a short job that commits, so a wait
 * holds no thread, connection, transaction or row
 * (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction).
 */
public final class RunWait {
  public static final String WAITING_VARIABLE = "waiting";
  public static final String STARTED_AT_VARIABLE = "runStartedAt";
  static final String DEADLINE_VARIABLE = "waitDeadline";

  /** How often a node waiting for a run checks it, or tries again to start it. */
  public static final String RUN_POLL_INTERVAL = "PT30S";

  /** How a step's attempt to start its run went. */
  public enum Start {
    STARTED,
    /** Not started yet, such as an app still running for someone else: try again later. */
    NOT_YET,
    /** The node has no run to start; it succeeds. */
    NOT_NEEDED,
    /** The run would not start and trying again will not help; the node fails. */
    REFUSED
  }

  private RunWait() {}

  /**
   * Adds the wait after {@code step}, which the node reaches first, and before {@code end}: a timer
   * of {@code interval} (an ISO-8601 duration, or an expression for one), then a copy of the step
   * that runs in the timer's job.
   */
  public static void add(SubProcess subProcess, ServiceTask step, FlowNode end, String interval) {
    String isWaiting =
        // Looked up by a quoted name: a node name may hold '-' or '.', which would not parse as a
        // variable reference. It is a BPMN id, an XML NCName, so it holds no quote to escape.
        "variables:get('" + getNamespacedVariableName(subProcess.getId(), WAITING_VARIABLE) + "')";
    IntermediateCatchEvent timer =
        timer(getFlowableElementId(subProcess.getId(), "wait"), interval);
    ServiceTask again = step.clone();
    again.setId(step.getId() + "Again");
    again.setName(again.getId());
    again.setAsynchronous(false);
    subProcess.addFlowElement(timer);
    subProcess.addFlowElement(again);
    subProcess.addFlowElement(new SequenceFlow(timer.getId(), again.getId()));
    for (FlowNode pass : new FlowNode[] {step, again}) {
      subProcess.addFlowElement(flow(pass, timer, "${" + isWaiting + "}"));
      subProcess.addFlowElement(flow(pass, end, "${!" + isWaiting + "}"));
    }
  }

  /**
   * One pass of a step that starts a run and waits for it: tries to start the run until it starts,
   * then reads how it went since, until it has ended or {@code timeoutMillis} since the first pass
   * have gone by. Returns empty while the node should wait, else whether it succeeded.
   */
  public static Optional<Boolean> runStep(
      WorkflowVariableHandler variables,
      long timeoutMillis,
      boolean waitForCompletion,
      Supplier<Start> start,
      LongFunction<Optional<Boolean>> outcomeSince) {
    long now = System.currentTimeMillis();
    Long deadline = (Long) variables.getNodeVariable(DEADLINE_VARIABLE);
    if (deadline == null) {
      deadline = now + timeoutMillis;
      variables.setNodeVariable(DEADLINE_VARIABLE, deadline);
    }
    Long startedAt = (Long) variables.getNodeVariable(STARTED_AT_VARIABLE);
    Optional<Boolean> outcome =
        startedAt == null
            ? afterStart(variables, now, start.get(), waitForCompletion)
            : outcomeSince.apply(startedAt);
    long due = deadline;
    return outcome.or(() -> now < due ? Optional.empty() : Optional.of(false));
  }

  /**
   * Records a step's outcome: empty keeps the node waiting, a value ends it with that result and
   * clears the wait, so a workflow that comes back to the node starts it afresh.
   */
  public static void record(WorkflowVariableHandler variables, Optional<Boolean> succeeded) {
    variables.setNodeVariable(WAITING_VARIABLE, succeeded.isEmpty());
    succeeded.ifPresent(
        success -> {
          variables.setNodeVariable(DEADLINE_VARIABLE, null);
          variables.setNodeVariable(STARTED_AT_VARIABLE, null);
          variables.setNodeVariable(RESULT_VARIABLE, getResultFromBoolean(success));
          variables.setFailure(!success);
        });
  }

  private static Optional<Boolean> afterStart(
      WorkflowVariableHandler variables, long now, Start start, boolean waitForCompletion) {
    if (start == Start.STARTED) {
      variables.setNodeVariable(STARTED_AT_VARIABLE, now);
    }
    return switch (start) {
      case STARTED -> waitForCompletion ? Optional.empty() : Optional.of(true);
      case NOT_YET -> Optional.empty();
      case NOT_NEEDED -> Optional.of(true);
      case REFUSED -> Optional.of(false);
    };
  }

  private static IntermediateCatchEvent timer(String id, String interval) {
    TimerEventDefinition duration = new TimerEventDefinition();
    duration.setTimeDuration(interval);
    IntermediateCatchEvent timer = new IntermediateCatchEvent();
    timer.setId(id);
    timer.setName(id);
    timer.addEventDefinition(duration);
    return timer;
  }

  private static SequenceFlow flow(FlowNode from, FlowNode to, String condition) {
    SequenceFlow flow = new SequenceFlow(from.getId(), to.getId());
    flow.setConditionExpression(condition);
    return flow;
  }
}
