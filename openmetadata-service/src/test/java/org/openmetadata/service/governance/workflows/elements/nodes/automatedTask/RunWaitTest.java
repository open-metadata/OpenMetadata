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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.WAITING_VARIABLE;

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

/** A node waits for its run as timer and check steps, each a short job of its own. */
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
  void aRunWithNoOutcomeByItsDeadlineFails() {
    long now = System.currentTimeMillis();

    assertEquals(Optional.empty(), RunWait.orFailedAfter(Optional.empty(), now + 60_000));
    assertEquals(Optional.of(false), RunWait.orFailedAfter(Optional.empty(), now));
    assertEquals(Optional.of(true), RunWait.orFailedAfter(Optional.of(true), now));
  }

  @Test
  void theStartAndEachCheckGoToTheTimerWhileWaitingAndToTheEndOnceNot() {
    SubProcess node = new SubProcess();
    node.setId("RunMetadata");
    ServiceTask start = task("RunMetadata.start");
    ServiceTask check = task("RunMetadata.check");
    EndEvent end = new EndEvent();
    end.setId("RunMetadata.end");
    node.addFlowElement(start);
    node.addFlowElement(end);

    RunWait.add(node, start, check, end);

    IntermediateCatchEvent timer =
        assertInstanceOf(
            IntermediateCatchEvent.class, node.getFlowElement("RunMetadata.waitForRun"));
    TimerEventDefinition interval =
        assertInstanceOf(TimerEventDefinition.class, timer.getEventDefinitions().getFirst());
    assertEquals("PT30S", interval.getTimeDuration());
    assertEquals(
        Map.of(
            "RunMetadata.start->RunMetadata.waitForRun",
                "${variables:get('RunMetadata_waitingForRun')}",
            "RunMetadata.start->RunMetadata.end", "${!variables:get('RunMetadata_waitingForRun')}",
            "RunMetadata.waitForRun->RunMetadata.check", "",
            "RunMetadata.check->RunMetadata.waitForRun",
                "${variables:get('RunMetadata_waitingForRun')}",
            "RunMetadata.check->RunMetadata.end", "${!variables:get('RunMetadata_waitingForRun')}"),
        flows(node));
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
