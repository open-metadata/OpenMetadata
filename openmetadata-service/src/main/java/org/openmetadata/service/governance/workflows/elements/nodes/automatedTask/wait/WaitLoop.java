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

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.flowable.engine.delegate.DelegateExecution;

/**
 * Builds a waiting step's loop in its node: while a pass waits, a timer of the interval it asked
 * for leads back to the step; once a pass is done the step goes on to the end. Each pass is a job
 * of its own that commits, so a wait holds no thread, connection, transaction or row, and a call
 * to another system runs in a job that holds no subject or task row.
 */
public final class WaitLoop {
  private static final String TIMER = "wait";

  private WaitLoop() {}

  /** Adds {@code step}'s loop between it and {@code end}. Its delegate must be a WaitingStep. */
  public static void add(SubProcess node, ServiceTask step, FlowNode end) {
    requireWaitingStep(step);
    step.setAsynchronous(true);
    String id = node.getId();
    // Looked up by a quoted name: a node name may hold '-' or '.', which would not parse as a
    // variable reference. It is a BPMN id, an XML NCName, so it holds no quote to escape.
    String waiting = variable(id, NodeRun.WAITING);
    IntermediateCatchEvent timer =
        timer(getFlowableElementId(id, TIMER), "${" + variable(id, NodeRun.INTERVAL) + "}");
    node.addFlowElement(timer);
    node.addFlowElement(flow(step, timer, "${" + waiting + "}"));
    node.addFlowElement(flow(step, end, "${!" + waiting + "}"));
    node.addFlowElement(new SequenceFlow(timer.getId(), step.getId()));
  }

  /** Whether the step {@code execution} runs was deployed inside a loop. */
  static boolean isIn(DelegateExecution execution) {
    return hasTimer(execution.getCurrentFlowElement().getParentContainer());
  }

  /** Whether {@code model} holds a waiting step deployed without its loop. */
  static boolean isMissingIn(BpmnModel model) {
    return model.getProcesses().stream()
        .flatMap(process -> process.findFlowElementsOfType(ServiceTask.class, true).stream())
        .anyMatch(step -> isWaitingStep(step) && !hasTimer(step.getParentContainer()));
  }

  private static boolean hasTimer(FlowElementsContainer node) {
    return node instanceof SubProcess subProcess
        && subProcess.getFlowElement(getFlowableElementId(subProcess.getId(), TIMER)) != null;
  }

  private static void requireWaitingStep(ServiceTask step) {
    if (!isWaitingStep(step)) {
      throw new IllegalArgumentException(
          "Step '%s' waits, so its delegate must extend WaitingStep".formatted(step.getId()));
    }
  }

  private static boolean isWaitingStep(ServiceTask step) {
    boolean waits;
    try {
      waits =
          step.getImplementation() != null
              && WaitingStep.class.isAssignableFrom(Class.forName(step.getImplementation()));
    } catch (ClassNotFoundException e) {
      waits = false;
    }
    return waits;
  }

  private static String variable(String node, String name) {
    return "variables:get('" + getNamespacedVariableName(node, name) + "')";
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
