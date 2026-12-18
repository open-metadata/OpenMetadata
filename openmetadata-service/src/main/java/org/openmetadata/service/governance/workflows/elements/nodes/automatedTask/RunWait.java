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

import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.Workflow.getResultFromBoolean;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.Optional;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;

/**
 * A node step that waits without holding its job: for an ingestion or app run to end, or before it
 * tries again. Both halves live here, so a node cannot get one without the other: {@link #add}
 * builds the step's loop in the node's subprocess, and the step's delegate extends {@link Step},
 * whose passes decide whether to wait and for how long. While a pass waits, a timer leads back to
 * the step. Each pass is a short job that commits, so a wait holds no thread, connection,
 * transaction or row (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction). The wait's
 * state is a node-run variable, so it ends with the node.
 */
@Slf4j
public final class RunWait {
  static final String WAITING_VARIABLE = "waiting";
  static final String INTERVAL_VARIABLE = "waitInterval";
  public static final String STARTED_AT_VARIABLE = "runStartedAt";
  static final String DEADLINE_VARIABLE = "waitDeadline";
  private static final String TIMER = "wait";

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

  /** What one pass of a step decided: run again after a wait, or end the node. */
  public sealed interface Pass {
    /** Run the step again after {@code interval}, an ISO-8601 duration. */
    record Wait(String interval) implements Pass {}

    /** End the node with this result. */
    record Done(boolean succeeded) implements Pass {}
  }

  /**
   * The delegate of a step that waits. A subclass decides one pass; this records the decision for
   * the loop {@link #add} built, sets the node's result once it is done, and sends an error down
   * the node's error path, failing the run.
   */
  public abstract static class Step implements JavaDelegate {
    /** One pass of the step. */
    protected abstract Pass pass(DelegateExecution execution, WorkflowVariableHandler variables);

    @Override
    public final void execute(DelegateExecution execution) {
      WorkflowVariableHandler variables = new WorkflowVariableHandler(execution);
      try {
        requireWait(execution);
        record(variables, pass(execution, variables));
      } catch (RuntimeException exc) {
        LOG.error(
            "[{}] Failure: ",
            getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()),
            exc);
        variables.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(exc));
        // The error ends the run at its Error end event, so no failure branch runs. A periodic
        // batch's trigger reads this persisted flag, not the exception, to record the failure.
        variables.setGlobalVariable(FAILURE_VARIABLE, true);
        throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, exc.getMessage());
      }
    }
  }

  private RunWait() {}

  /**
   * Adds {@code step}'s loop between it and {@code end}: while a pass waits, a timer of the
   * interval it asked for leads back to the step. The step's delegate must be a {@link Step}.
   */
  public static void add(SubProcess subProcess, ServiceTask step, FlowNode end) {
    requireStepDelegate(step);
    String node = subProcess.getId();
    // Looked up by a quoted name: a node name may hold '-' or '.', which would not parse as a
    // variable reference. It is a BPMN id, an XML NCName, so it holds no quote to escape.
    String isWaiting = nodeRunVariable(node, WAITING_VARIABLE);
    IntermediateCatchEvent timer =
        timer(
            getFlowableElementId(node, TIMER),
            "${" + nodeRunVariable(node, INTERVAL_VARIABLE) + "}");
    subProcess.addFlowElement(timer);
    subProcess.addFlowElement(flow(step, timer, "${" + isWaiting + "}"));
    subProcess.addFlowElement(flow(step, end, "${!" + isWaiting + "}"));
    subProcess.addFlowElement(new SequenceFlow(timer.getId(), step.getId()));
  }

  /**
   * One pass of a step that starts a run and waits for it: tries to start the run until it starts,
   * then reads how it went since, until it has ended or {@code timeoutMillis} since the first pass
   * have gone by. A run not started by then is never started.
   */
  public static Pass runStep(
      WorkflowVariableHandler variables,
      long timeoutMillis,
      boolean waitForCompletion,
      Supplier<Start> start,
      LongFunction<Optional<Boolean>> outcomeSince) {
    long now = System.currentTimeMillis();
    Long deadline = (Long) variables.getNodeRunVariable(DEADLINE_VARIABLE);
    if (deadline == null) {
      deadline = now + timeoutMillis;
      variables.setNodeRunVariable(DEADLINE_VARIABLE, deadline);
    }
    Long startedAt = (Long) variables.getNodeRunVariable(STARTED_AT_VARIABLE);
    boolean open = now < deadline;
    Optional<Boolean> outcome;
    if (startedAt != null) {
      outcome = outcomeSince.apply(startedAt);
    } else {
      // Past the deadline a run that has not started is not started: the node fails.
      outcome =
          open ? afterStart(variables, now, start.get(), waitForCompletion) : Optional.empty();
    }
    return outcome
        .or(() -> open ? Optional.empty() : Optional.of(false))
        .<Pass>map(Pass.Done::new)
        .orElse(new Pass.Wait(RUN_POLL_INTERVAL));
  }

  /**
   * Whether the node running {@code execution} has the loop. A run of a definition deployed before
   * nodes waited on a timer has none: such a node would end right after its step, waiting or not.
   */
  static boolean canWait(DelegateExecution execution) {
    FlowElementsContainer node = execution.getCurrentFlowElement().getParentContainer();
    return node instanceof SubProcess subProcess
        && subProcess.getFlowElement(getFlowableElementId(subProcess.getId(), TIMER)) != null;
  }

  /** Fails a step with no loop before its pass starts anything it could not wait for. */
  private static void requireWait(DelegateExecution execution) {
    if (!canWait(execution)) {
      throw new IllegalStateException(
          "This workflow run was deployed before its nodes could wait: run it again");
    }
  }

  private static void record(WorkflowVariableHandler variables, Pass pass) {
    variables.setNodeRunVariable(WAITING_VARIABLE, pass instanceof Pass.Wait);
    switch (pass) {
      case Pass.Wait wait -> variables.setNodeRunVariable(INTERVAL_VARIABLE, wait.interval());
      case Pass.Done done -> {
        variables.setNodeVariable(RESULT_VARIABLE, getResultFromBoolean(done.succeeded()));
        variables.setFailure(!done.succeeded());
      }
    }
  }

  private static void requireStepDelegate(ServiceTask step) {
    boolean isStep;
    try {
      isStep = Step.class.isAssignableFrom(Class.forName(step.getImplementation()));
    } catch (ClassNotFoundException e) {
      isStep = false;
    }
    if (!isStep) {
      throw new IllegalArgumentException(
          "Step '%s' waits, so its delegate must extend RunWait.Step".formatted(step.getId()));
    }
  }

  private static String nodeRunVariable(String node, String name) {
    return "variables:get('" + getNamespacedVariableName(node, name) + "')";
  }

  private static Optional<Boolean> afterStart(
      WorkflowVariableHandler variables, long now, Start start, boolean waitForCompletion) {
    if (start == Start.STARTED) {
      variables.setNodeRunVariable(STARTED_AT_VARIABLE, now);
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
