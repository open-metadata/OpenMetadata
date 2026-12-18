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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.DEADLINE_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.INTERVAL_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.RUN_POLL_INTERVAL;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.STARTED_AT_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.WAITING_VARIABLE;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Start;

/** A node waits on a timer and runs its step again, each pass a short job of its own. */
class RunWaitTest {
  private static final RunWait.Pass WAIT = new RunWait.Pass.Wait(RUN_POLL_INTERVAL);
  private static final RunWait.Pass SUCCEEDED = new RunWait.Pass.Done(true);
  private static final RunWait.Pass FAILED = new RunWait.Pass.Done(false);
  private final WorkflowVariableHandler variables = mock(WorkflowVariableHandler.class);

  @Test
  void aStepThatWaitsKeepsTheNodeWaitingOnTheIntervalItAskedForWithNoResult() {
    DelegateExecution execution = executionAt(runNode(true));

    run(new RunWait.Pass.Wait("PT5M"), execution);

    DelegateExecution node = execution.getParent();
    verify(node).setVariableLocal("Run-Metadata_" + WAITING_VARIABLE, true);
    verify(node).setVariableLocal("Run-Metadata_" + INTERVAL_VARIABLE, "PT5M");
    verify(execution, never()).setVariable(eq("Run-Metadata_" + RESULT_VARIABLE), any());
    verify(execution, never()).setTransientVariable(eq(FAILURE_VARIABLE), any());
  }

  @Test
  void aStepThatIsDoneEndsTheWaitWithItsResult() {
    DelegateExecution execution = executionAt(runNode(true));

    run(new RunWait.Pass.Done(false), execution);

    verify(execution.getParent()).setVariableLocal("Run-Metadata_" + WAITING_VARIABLE, false);
    verify(execution).setVariable("Run-Metadata_" + RESULT_VARIABLE, "failure");
    verify(execution).setTransientVariable(FAILURE_VARIABLE, true);
  }

  @Test
  void aStepThatThrowsSendsTheNodeDownItsErrorPathAndFailsTheRun() {
    DelegateExecution execution = executionAt(runNode(true));
    PassingStep step = new PassingStep();
    PassingStep.next = null;

    assertThrows(BpmnError.class, () -> step.execute(execution));
    verify(execution).setVariable(eq("global_" + EXCEPTION_VARIABLE), anyString());
    verify(execution).setVariable("global_" + FAILURE_VARIABLE, true);
    verify(execution.getParent(), never())
        .setVariableLocal(eq("Run-Metadata_" + WAITING_VARIABLE), any());
  }

  @Test
  void aStepTriesToStartUntilTheRunStartsThenWaitsForTheRunToEnd() {
    Map<String, Object> store = variablesIn(new HashMap<>());
    Deque<Start> starts = new ArrayDeque<>(List.of(Start.NOT_YET, Start.STARTED));
    Deque<Optional<Boolean>> outcomes =
        new ArrayDeque<>(List.of(Optional.empty(), Optional.of(true)));
    List<Long> readSince = new ArrayList<>();

    List<RunWait.Pass> passes = new ArrayList<>();
    for (int pass = 0; pass < 4; pass++) {
      passes.add(
          RunWait.runStep(
              variables,
              60_000,
              true,
              starts::pop,
              startedAt -> {
                readSince.add(startedAt);
                return outcomes.pop();
              }));
    }

    assertEquals(List.of(WAIT, WAIT, WAIT, new RunWait.Pass.Done(true)), passes);
    assertTrue(starts.isEmpty());
    assertEquals(
        List.of(store.get(STARTED_AT_VARIABLE), store.get(STARTED_AT_VARIABLE)), readSince);
  }

  @Test
  void aStepPastTheNodeTimeoutFailsWhetherOrNotItsRunStarted() {
    Map<String, Object> store = variablesIn(new HashMap<>());
    store.put(DEADLINE_VARIABLE, System.currentTimeMillis() - 1);

    assertEquals(
        FAILED,
        RunWait.runStep(variables, 60_000, true, () -> Start.NOT_YET, since -> Optional.empty()));

    store.put(STARTED_AT_VARIABLE, 1L);
    assertEquals(
        FAILED,
        RunWait.runStep(variables, 60_000, true, () -> Start.STARTED, since -> Optional.empty()));
  }

  @Test
  void aRunNotStartedByTheNodeTimeoutIsNeverStarted() {
    Map<String, Object> store = variablesIn(new HashMap<>());
    store.put(DEADLINE_VARIABLE, System.currentTimeMillis() - 1);
    List<Start> starts = new ArrayList<>();

    RunWait.Pass outcome =
        RunWait.runStep(
            variables,
            60_000,
            false,
            () -> {
              starts.add(Start.STARTED);
              return Start.STARTED;
            },
            since -> Optional.empty());

    assertEquals(FAILED, outcome);
    assertTrue(starts.isEmpty(), "the app freed up too late to be started");
  }

  @Test
  void aRunThatNeedsNoWaitingEndsTheNodeOnTheFirstPass() {
    assertEquals(SUCCEEDED, firstPass(Start.NOT_NEEDED, true));
    assertEquals(FAILED, firstPass(Start.REFUSED, true));
    assertEquals(SUCCEEDED, firstPass(Start.STARTED, false));
  }

  @Test
  void theStepGoesToTheTimerWhileWaitingAndToTheEndOnceNotAndTheTimerLeadsBackToIt() {
    SubProcess node = new SubProcess();
    node.setId("Run-Metadata");
    ServiceTask run = task("Run-Metadata.run");
    run.setAsynchronous(true);
    EndEvent end = new EndEvent();
    end.setId("Run-Metadata.end");
    node.addFlowElement(run);
    node.addFlowElement(end);

    RunWait.add(node, run, end);

    IntermediateCatchEvent timer =
        assertInstanceOf(IntermediateCatchEvent.class, node.getFlowElement("Run-Metadata.wait"));
    TimerEventDefinition interval =
        assertInstanceOf(TimerEventDefinition.class, timer.getEventDefinitions().getFirst());
    assertEquals("${variables:get('Run-Metadata_waitInterval')}", interval.getTimeDuration());
    String waiting = "variables:get('Run-Metadata_waiting')";
    assertEquals(
        Map.of(
            "Run-Metadata.run->Run-Metadata.wait", "${" + waiting + "}",
            "Run-Metadata.run->Run-Metadata.end", "${!" + waiting + "}",
            "Run-Metadata.wait->Run-Metadata.run", ""),
        flows(node));
  }

  @Test
  void aStepWhoseDelegateCannotWaitIsRejectedWhenTheNodeIsBuilt() {
    SubProcess node = new SubProcess();
    node.setId("Run-Metadata");
    ServiceTask run = task("Run-Metadata.run");
    run.setImplementation(Object.class.getName());
    EndEvent end = new EndEvent();
    end.setId("Run-Metadata.end");

    assertThrows(IllegalArgumentException.class, () -> RunWait.add(node, run, end));
  }

  @Test
  void aNodeOfADefinitionDeployedBeforeTheWaitFailsBeforeItsStepStarts() {
    assertTrue(RunWait.canWait(executionAt(runNode(true))));
    DelegateExecution oldRun = executionAt(runNode(false));
    assertFalse(RunWait.canWait(oldRun));
    PassingStep.next = WAIT;
    PassingStep.passes = 0;

    assertThrows(BpmnError.class, () -> new PassingStep().execute(oldRun));
    assertEquals(0, PassingStep.passes, "the step started nothing it could not wait for");
  }

  /** A step that returns {@link #next}, or throws when it is null. */
  public static class PassingStep extends RunWait.Step {
    static RunWait.Pass next;
    static int passes;

    @Override
    protected RunWait.Pass pass(DelegateExecution execution, WorkflowVariableHandler variables) {
      passes++;
      return Optional.ofNullable(next).orElseThrow(() -> new IllegalStateException("broken"));
    }
  }

  private static void run(RunWait.Pass pass, DelegateExecution execution) {
    PassingStep.next = pass;
    new PassingStep().execute(execution);
  }

  /** The step of a node whose subprocess has the wait, or not. */
  private static ServiceTask runNode(boolean withWait) {
    SubProcess node = new SubProcess();
    node.setId("Run-Metadata");
    ServiceTask run = task("Run-Metadata.run");
    EndEvent end = new EndEvent();
    end.setId("Run-Metadata.end");
    node.addFlowElement(run);
    node.addFlowElement(end);
    if (withWait) {
      RunWait.add(node, run, end);
    }
    return run;
  }

  /** An execution at {@code step}, inside the execution of its node's subprocess. */
  private static DelegateExecution executionAt(ServiceTask step) {
    DelegateExecution node = mock(DelegateExecution.class);
    when(node.getCurrentActivityId()).thenReturn("Run-Metadata");
    DelegateExecution execution = mock(DelegateExecution.class);
    when(execution.getCurrentFlowElement()).thenReturn(step);
    when(execution.getCurrentActivityId()).thenReturn(step.getId());
    when(execution.getParent()).thenReturn(node);
    when(execution.getProcessDefinitionId()).thenReturn("Workflow:1:id");
    return execution;
  }

  private RunWait.Pass firstPass(Start start, boolean waitForCompletion) {
    variablesIn(new HashMap<>());
    return RunWait.runStep(
        variables, 60_000, waitForCompletion, () -> start, since -> Optional.empty());
  }

  /** Backs the node-run variables of {@link #variables} with {@code store}. */
  private Map<String, Object> variablesIn(Map<String, Object> store) {
    when(variables.getNodeRunVariable(anyString()))
        .thenAnswer(read -> store.get(read.getArgument(0)));
    doAnswer(write -> store.put(write.getArgument(0), write.getArgument(1)))
        .when(variables)
        .setNodeRunVariable(anyString(), any());
    return store;
  }

  private static ServiceTask task(String id) {
    ServiceTask task = new ServiceTask();
    task.setId(id);
    task.setImplementation(PassingStep.class.getName());
    return task;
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
