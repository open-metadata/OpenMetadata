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

import static org.openmetadata.service.governance.workflows.BatchExecutionPlan.BATCH_EXECUTION_FIELD;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ErrorEventDefinition;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;

/**
 * A step that calls another system or hands work to other threads, so it must hold no lock while it
 * runs. Its job is not exclusive: Flowable leaves the run's row alone, and {@code
 * JobsLockTheirSubjectFirst} leaves the entity's. What the step decided commits with its job, and
 * the next job, which takes both locks, carries on from there.
 *
 * <p>Another job of the run may be at work meanwhile, so an outside step never ends the run: {@link
 * #fail} keeps the failure and the next job raises the error.
 */
public final class OutsideStep {
  private static final String FAILED = "failed";

  private OutsideStep() {}

  /** Runs {@code step} outside and leads it to {@code end}, or to the node's error when it fails. */
  public static void add(SubProcess node, ServiceTask step, FlowNode end) {
    mark(node, step);
    node.addFlowElement(flow(step, end, "${!" + failed(node.getId()) + "}"));
  }

  static void mark(SubProcess node, ServiceTask step) {
    step.setAsynchronous(true);
    step.setExclusive(false);
    step.setAsynchronousLeave(true);
    EndEvent error = error(node.getId());
    node.addFlowElement(error);
    node.addFlowElement(flow(step, error, "${" + failed(node.getId()) + "}"));
  }

  /** The flow {@code step} takes when it did not fail and {@code condition} holds. */
  static SequenceFlow unlessFailed(
      SubProcess node, ServiceTask step, FlowNode target, String condition) {
    return flow(step, target, "${!" + failed(node.getId()) + " && " + condition + "}");
  }

  /**
   * Ends the node with the workflow's runtime error: at once for a step that runs under the run's
   * locks, or in the next job for one that runs outside. The caller returns right after it.
   */
  public static void fail(DelegateExecution step, String message) {
    if (!isOutside(step.getCurrentFlowElement().getParentContainer())) {
      throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, message);
    }
    DelegateExecution node = step.getParent();
    node.setVariableLocal(failure(node.getCurrentActivityId()), true);
  }

  /** Whether {@code model} holds a step that has to run outside and was not deployed that way. */
  public static boolean isMissingIn(BpmnModel model) {
    return model.getProcesses().stream()
        .flatMap(process -> process.findFlowElementsOfType(ServiceTask.class, true).stream())
        .anyMatch(step -> hasToRunOutside(step) && !isOutside(step.getParentContainer()));
  }

  private static boolean hasToRunOutside(ServiceTask step) {
    return WaitLoop.isWaitingStep(step)
        || step.getFieldExtensions().stream()
            .anyMatch(field -> BATCH_EXECUTION_FIELD.equals(field.getFieldName()));
  }

  private static boolean isOutside(FlowElementsContainer node) {
    return node instanceof SubProcess subProcess
        && subProcess.getFlowElement(getFlowableElementId(subProcess.getId(), FAILED)) != null;
  }

  private static EndEvent error(String node) {
    ErrorEventDefinition definition = new ErrorEventDefinition();
    definition.setErrorCode(WORKFLOW_RUNTIME_EXCEPTION);
    EndEvent error = new EndEvent();
    error.setId(getFlowableElementId(node, FAILED));
    error.setName(error.getId());
    error.addEventDefinition(definition);
    return error;
  }

  private static String failed(String node) {
    return "variables:exists('" + failure(node) + "')";
  }

  private static String failure(String node) {
    return getNamespacedVariableName(node, FAILED);
  }

  private static SequenceFlow flow(FlowNode from, FlowNode to, String condition) {
    SequenceFlow flow = new SequenceFlow(from.getId(), to.getId());
    flow.setConditionExpression(condition);
    return flow;
  }
}
