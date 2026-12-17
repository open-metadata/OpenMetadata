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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.DEADLINE_VARIABLE;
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
import org.junit.jupiter.api.Test;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Start;

/** A node waits on a timer and runs its step again, each pass a short job of its own. */
class RunWaitTest {
  private final WorkflowVariableHandler variables = mock(WorkflowVariableHandler.class);

  @Test
  void aRunStillGoingKeepsTheNodeWaitingWithNoResult() {
    RunWait.record(variables, Optional.empty());

    verify(variables).setNodeVariable(WAITING_VARIABLE, true);
    verify(variables, never()).setNodeVariable(RESULT_VARIABLE, "success");
    verify(variables, never()).setNodeVariable(RESULT_VARIABLE, "failure");
    verify(variables, never()).setFailure(anyBoolean());
  }

  @Test
  void aRunThatEndedEndsTheWaitWithItsResult() {
    RunWait.record(variables, Optional.of(false));

    verify(variables).setNodeVariable(WAITING_VARIABLE, false);
    verify(variables).setNodeVariable(RESULT_VARIABLE, "failure");
    verify(variables).setFailure(true);
  }

  @Test
  void aStepTriesToStartUntilTheRunStartsThenWaitsForTheRunToEnd() {
    Map<String, Object> store = variablesIn(new HashMap<>());
    Deque<Start> starts = new ArrayDeque<>(List.of(Start.NOT_YET, Start.STARTED));
    Deque<Optional<Boolean>> outcomes =
        new ArrayDeque<>(List.of(Optional.empty(), Optional.of(true)));
    List<Long> readSince = new ArrayList<>();

    List<Optional<Boolean>> passes = new ArrayList<>();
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

    assertEquals(
        List.of(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(true)), passes);
    assertTrue(starts.isEmpty());
    assertEquals(
        List.of(store.get(STARTED_AT_VARIABLE), store.get(STARTED_AT_VARIABLE)), readSince);

    RunWait.record(variables, passes.getLast());
    assertNull(store.get(STARTED_AT_VARIABLE), "a workflow back at the node starts a new run");
    assertNull(store.get(DEADLINE_VARIABLE), "with a new deadline");
  }

  @Test
  void aStepPastTheNodeTimeoutFailsWhetherOrNotItsRunStarted() {
    Map<String, Object> store = variablesIn(new HashMap<>());
    store.put(DEADLINE_VARIABLE, System.currentTimeMillis() - 1);

    assertEquals(
        Optional.of(false),
        RunWait.runStep(variables, 60_000, true, () -> Start.NOT_YET, since -> Optional.empty()));

    store.put(STARTED_AT_VARIABLE, 1L);
    assertEquals(
        Optional.of(false),
        RunWait.runStep(variables, 60_000, true, () -> Start.STARTED, since -> Optional.empty()));
  }

  @Test
  void aRunThatNeedsNoWaitingEndsTheNodeOnTheFirstPass() {
    assertEquals(Optional.of(true), firstPass(Start.NOT_NEEDED, true));
    assertEquals(Optional.of(false), firstPass(Start.REFUSED, true));
    assertEquals(Optional.of(true), firstPass(Start.STARTED, false));
  }

  @Test
  void theStepAndItsCopyAfterTheTimerGoToTheTimerWhileWaitingAndToTheEndOnceNot() {
    SubProcess node = new SubProcess();
    node.setId("Run-Metadata");
    ServiceTask run = task("Run-Metadata.run");
    run.setImplementation("RunDelegate");
    run.setAsynchronous(true);
    EndEvent end = new EndEvent();
    end.setId("Run-Metadata.end");
    node.addFlowElement(run);
    node.addFlowElement(end);

    RunWait.add(node, run, end, "PT30S");

    IntermediateCatchEvent timer =
        assertInstanceOf(IntermediateCatchEvent.class, node.getFlowElement("Run-Metadata.wait"));
    TimerEventDefinition interval =
        assertInstanceOf(TimerEventDefinition.class, timer.getEventDefinitions().getFirst());
    assertEquals("PT30S", interval.getTimeDuration());
    ServiceTask again =
        assertInstanceOf(ServiceTask.class, node.getFlowElement("Run-Metadata.runAgain"));
    assertEquals("RunDelegate", again.getImplementation());
    assertFalse(again.isAsynchronous());
    String waiting = "variables:get('Run-Metadata_waiting')";
    assertEquals(
        Map.of(
            "Run-Metadata.run->Run-Metadata.wait", "${" + waiting + "}",
            "Run-Metadata.run->Run-Metadata.end", "${!" + waiting + "}",
            "Run-Metadata.wait->Run-Metadata.runAgain", "",
            "Run-Metadata.runAgain->Run-Metadata.wait", "${" + waiting + "}",
            "Run-Metadata.runAgain->Run-Metadata.end", "${!" + waiting + "}"),
        flows(node));
  }

  private Optional<Boolean> firstPass(Start start, boolean waitForCompletion) {
    variablesIn(new HashMap<>());
    return RunWait.runStep(
        variables, 60_000, waitForCompletion, () -> start, since -> Optional.empty());
  }

  /** Backs the node variables of {@link #variables} with {@code store}. */
  private Map<String, Object> variablesIn(Map<String, Object> store) {
    when(variables.getNodeVariable(anyString())).thenAnswer(read -> store.get(read.getArgument(0)));
    doAnswer(write -> store.put(write.getArgument(0), write.getArgument(1)))
        .when(variables)
        .setNodeVariable(anyString(), any());
    return store;
  }

  private static ServiceTask task(String id) {
    ServiceTask task = new ServiceTask();
    task.setId(id);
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
