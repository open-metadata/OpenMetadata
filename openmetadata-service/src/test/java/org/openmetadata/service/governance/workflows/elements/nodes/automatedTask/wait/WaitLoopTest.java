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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ErrorEventDefinition;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep.Pass;

/** A node waits on a timer and runs its step again, each pass a short job of its own. */
class WaitLoopTest {
  private static final String NODE = "Run-Metadata";
  private static final String FAILED = NODE + "_failed";

  @Test
  void aStepThatWaitsKeepsTheNodeWaitingOnTheIntervalItAskedForWithNoResult() {
    DelegateExecution execution = executionAt(runNode(true));

    run(new Pass.Wait(Duration.ofMinutes(5)), execution);

    DelegateExecution node = execution.getParent();
    verify(node).setVariableLocal(NODE + "_" + NodeRun.WAITING, true);
    verify(node).setVariableLocal(NODE + "_" + NodeRun.INTERVAL, "PT5M");
    verify(execution, never()).setVariable(eq(NODE + "_" + RESULT_VARIABLE), any());
    verify(execution, never()).setTransientVariable(eq(FAILURE_VARIABLE), any());
  }

  @Test
  void aStepThatIsDoneEndsTheWaitWithItsResult() {
    DelegateExecution execution = executionAt(runNode(true));

    run(new Pass.Done(false), execution);

    verify(execution.getParent()).setVariableLocal(NODE + "_" + NodeRun.WAITING, false);
    verify(execution).setVariable(NODE + "_" + RESULT_VARIABLE, "failure");
    verify(execution).setTransientVariable(FAILURE_VARIABLE, true);
  }

  @Test
  void aStepThatFailsLeavesTheErrorToTheNextJobAndFailsTheRun() {
    DelegateExecution execution = executionAt(runNode(true));
    PassingStep step = PassingStep.failing(new IllegalStateException("broken"));

    step.execute(execution);

    verify(execution).setVariable(eq("global_" + EXCEPTION_VARIABLE), anyString());
    verify(execution).setVariable("global_" + FAILURE_VARIABLE, true);
    verify(execution.getParent()).setVariableLocal(FAILED, true);
    verify(execution.getParent(), never())
        .setVariableLocal(eq(NODE + "_" + NodeRun.WAITING), any());
  }

  /** The unit rolls back and Flowable runs the job again: the node neither fails nor moves on. */
  @Test
  void aStepThatHitsATransientFailureIsRunAgainByFlowable() {
    DelegateExecution execution = executionAt(runNode(true));
    RuntimeException deadlock =
        new IllegalStateException(new SQLException("Deadlock found", "40001", 1213));
    PassingStep step = PassingStep.failing(deadlock);

    assertSame(deadlock, assertThrows(RuntimeException.class, () -> step.execute(execution)));
    verify(execution, never()).setVariable(eq("global_" + FAILURE_VARIABLE), any());
    verify(execution.getParent(), never())
        .setVariableLocal(eq(NODE + "_" + NodeRun.WAITING), any());
  }

  @Test
  void theStepGoesToTheTimerWhileWaitingAndToTheEndOnceNotAndTheTimerLeadsBackToIt() {
    SubProcess node = node();
    ServiceTask run = task();
    EndEvent end = end();
    node.addFlowElement(run);
    node.addFlowElement(end);

    WaitLoop.add(node, run, end);

    assertTrue(run.isAsynchronous(), "each pass is a job of its own");
    assertFalse(run.isExclusive(), "that job holds no lock while it calls another system");
    assertTrue(run.isAsynchronousLeave(), "what follows runs in the next job");
    assertTrue(run.isAsynchronousLeaveExclusive(), "which takes the run's lock");
    EndEvent error = assertInstanceOf(EndEvent.class, node.getFlowElement(NODE + ".failed"));
    ErrorEventDefinition raised =
        assertInstanceOf(ErrorEventDefinition.class, error.getEventDefinitions().getFirst());
    assertEquals(WORKFLOW_RUNTIME_EXCEPTION, raised.getErrorCode());
    IntermediateCatchEvent timer =
        assertInstanceOf(IntermediateCatchEvent.class, node.getFlowElement(NODE + ".wait"));
    TimerEventDefinition interval =
        assertInstanceOf(TimerEventDefinition.class, timer.getEventDefinitions().getFirst());
    assertEquals("${variables:get('Run-Metadata_waitInterval')}", interval.getTimeDuration());
    String waiting = "variables:get('Run-Metadata_waiting')";
    String failed = "variables:exists('" + FAILED + "')";
    assertEquals(
        Map.of(
            "Run-Metadata.run->Run-Metadata.wait", "${!" + failed + " && " + waiting + "}",
            "Run-Metadata.run->Run-Metadata.end", "${!" + failed + " && !" + waiting + "}",
            "Run-Metadata.run->Run-Metadata.failed", "${" + failed + "}",
            "Run-Metadata.wait->Run-Metadata.run", ""),
        flows(node));
  }

  @Test
  void aStepWhoseDelegateCannotWaitIsRejectedWhenTheNodeIsBuilt() {
    ServiceTask run = task();
    run.setImplementation(Object.class.getName());

    assertThrows(IllegalArgumentException.class, () -> WaitLoop.add(node(), run, end()));
  }

  @Test
  void aNodeOfADefinitionDeployedBeforeTheWaitFailsBeforeItsStepStarts() {
    assertTrue(WaitLoop.isIn(executionAt(runNode(true))));
    DelegateExecution oldRun = executionAt(runNode(false));
    assertFalse(WaitLoop.isIn(oldRun));
    PassingStep step = new PassingStep();

    BpmnError refused = assertThrows(BpmnError.class, () -> step.execute(oldRun));
    assertTrue(refused.getMessage().contains("run it again"), refused.getMessage());
    assertEquals(0, step.passes(), "the step started nothing it could not wait for");
  }

  /** What migrate moves the runs of, and what is refused at deploy. */
  @Test
  void aDiagramIsMissingAnOutsideStepOnlyWhenAStepThatWaitsOrRunsABatchIsNotOne() {
    assertFalse(OutsideStep.isMissingIn(diagramOf(runNode(true))));
    assertTrue(OutsideStep.isMissingIn(diagramOf(runNode(false))));
    assertFalse(OutsideStep.isMissingIn(diagramOf(batchNode(true))));
    assertTrue(OutsideStep.isMissingIn(diagramOf(batchNode(false))));
    ServiceTask other = task();
    other.setImplementation(Object.class.getName());
    node().addFlowElement(other);
    assertFalse(OutsideStep.isMissingIn(diagramOf(other)), "a step that does neither may stay in");
  }

  /** A batch action whose node was built with an outside step, or as before it. */
  private static ServiceTask batchNode(boolean outside) {
    NodeMode batch = new NodeMode(true, null);
    SubProcess node = node();
    ServiceTask action = task();
    action.setImplementation(Object.class.getName());
    batch.addTo(action);
    EndEvent end = end();
    node.addFlowElement(action);
    node.addFlowElement(end);
    if (outside) {
      batch.connect(node, action, end);
    }
    return action;
  }

  private static BpmnModel diagramOf(ServiceTask step) {
    Process process = new Process();
    process.addFlowElement((SubProcess) step.getParentContainer());
    BpmnModel model = new BpmnModel();
    model.addProcess(process);
    return model;
  }

  /** A step whose pass returns what it was given, or throws it; counts its passes. */
  public static class PassingStep extends WaitingStep {
    private final Supplier<Pass> next;
    private int passes;

    public PassingStep() {
      this(() -> new Pass.Done(true));
    }

    private PassingStep(Supplier<Pass> next) {
      this.next = next;
    }

    static PassingStep failing(RuntimeException failure) {
      return new PassingStep(
          () -> {
            throw failure;
          });
    }

    int passes() {
      return passes;
    }

    @Override
    protected Pass pass(DelegateExecution execution, NodeRun run) {
      passes++;
      return next.get();
    }
  }

  private static void run(Pass pass, DelegateExecution execution) {
    new PassingStep(() -> pass).execute(execution);
  }

  /** The step of a node whose subprocess has the wait, or not. */
  static ServiceTask runNode(boolean withWait) {
    SubProcess node = node();
    ServiceTask run = task();
    EndEvent end = end();
    node.addFlowElement(run);
    node.addFlowElement(end);
    if (withWait) {
      WaitLoop.add(node, run, end);
    }
    return run;
  }

  /** An execution at {@code step}, inside the execution of its node's subprocess. */
  static DelegateExecution executionAt(ServiceTask step) {
    DelegateExecution node = mock(DelegateExecution.class);
    when(node.getCurrentActivityId()).thenReturn(NODE);
    DelegateExecution execution = mock(DelegateExecution.class);
    when(execution.getCurrentFlowElement()).thenReturn(step);
    when(execution.getCurrentActivityId()).thenReturn(step.getId());
    when(execution.getParent()).thenReturn(node);
    when(execution.getProcessDefinitionId()).thenReturn("Workflow:1:id");
    return execution;
  }

  private static SubProcess node() {
    SubProcess node = new SubProcess();
    node.setId(NODE);
    return node;
  }

  private static ServiceTask task() {
    ServiceTask task = new ServiceTask();
    task.setId(NODE + ".run");
    task.setImplementation(PassingStep.class.getName());
    return task;
  }

  private static EndEvent end() {
    EndEvent end = new EndEvent();
    end.setId(NODE + ".end");
    return end;
  }

  private static Map<String, String> flows(SubProcess node) {
    return node.getFlowElements().stream()
        .filter(SequenceFlow.class::isInstance)
        .map(SequenceFlow.class::cast)
        .collect(
            Collectors.toMap(
                flow -> flow.getSourceRef() + "->" + flow.getTargetRef(),
                flow ->
                    flow.getConditionExpression() == null ? "" : flow.getConditionExpression()));
  }
}
