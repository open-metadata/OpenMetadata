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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunPort.Start;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep.Pass;

/** A node starts its run until it starts, then reads how it went, until it ends or times out. */
class RunningStepTest {
  private static final long TIMEOUT = 3_600_000;
  private static final Pass SUCCEEDED = new Pass.Done(true);
  private static final Pass FAILED = new Pass.Done(false);

  private long now = 1_000_000;
  private final Map<String, Object> nodeVariables = new HashMap<>();
  private final NodeRun run = nodeRun(nodeVariables, "run-1");

  @Test
  void aStepTriesToStartUntilTheRunStartsThenWaitsForTheRunToEnd() {
    Port port = new Port(true, Start.NOT_YET, Start.STARTED);
    port.outcomes.addAll(List.of(Optional.empty(), Optional.of(true)));

    List<Pass> passes = new ArrayList<>();
    for (int pass = 0; pass < 4; pass++) {
      passes.add(pass(port));
      now += 10_000;
    }

    assertEquals(List.of(wait(30), wait(60), wait(120), SUCCEEDED), passes, "each wait doubles");
    assertTrue(port.starts.isEmpty());
    assertEquals(List.of(1_010_000L, 1_010_000L), port.readSince, "read since the start");
    assertEquals(List.of(true), port.done);
  }

  @Test
  void theWaitStopsDoublingAtFiveMinutesAndIsCutAtTheDeadline() {
    run.record(new Pass.Wait(Duration.ofMinutes(4)));
    assertEquals(Duration.ofMinutes(5), RunningStep.nextWait(run, TIMEOUT));

    assertEquals(Duration.ofSeconds(7), RunningStep.nextWait(run, 6_500));
    assertEquals(Duration.ofSeconds(1), RunningStep.nextWait(run, 1));
  }

  @Test
  void aStepPastTheNodeTimeoutFailsWhetherOrNotItsRunStarted() {
    Port notStarted = new Port(true, Start.NOT_YET);
    assertEquals(wait(30), pass(notStarted));
    now += TIMEOUT;
    assertEquals(FAILED, pass(notStarted));
    assertEquals(List.of(false), notStarted.done);

    Port running = new Port(true, Start.STARTED);
    running.outcomes.add(Optional.empty());
    NodeRun started = nodeRun(new HashMap<>(), "run-2");
    assertEquals(wait(30), new RunningStep(running, () -> now).pass(started));
    now += TIMEOUT;
    assertEquals(FAILED, new RunningStep(running, () -> now).pass(started));
  }

  @Test
  void aRunNotStartedByTheNodeTimeoutIsNeverStarted() {
    Port port = new Port(true, Start.NOT_YET);
    pass(port);
    now += TIMEOUT;
    port.starts.add(Start.STARTED);

    assertEquals(FAILED, pass(port));
    assertEquals(List.of(Start.STARTED), List.copyOf(port.starts), "freed up too late to start");
  }

  @Test
  void aRunThatNeedsNoWaitingEndsTheNodeOnTheFirstPass() {
    assertEquals(SUCCEEDED, new RunningStep(new Port(true, Start.NOT_NEEDED), () -> now).pass(run));
    NodeRun other = nodeRun(new HashMap<>(), "run-2");
    assertEquals(SUCCEEDED, new RunningStep(new Port(false, Start.STARTED), () -> now).pass(other));
  }

  @Test
  void aPassReplayedByFlowableCarriesTheSameKeyAndALaterRunOfTheNodeAnother() {
    assertEquals("run-1", run.idempotencyKey());
    assertEquals(run.idempotencyKey(), nodeRun(nodeVariables, "run-1").idempotencyKey());
    assertNotEquals(run.idempotencyKey(), nodeRun(new HashMap<>(), "run-2").idempotencyKey());
  }

  // As WaitingStep does: the wait a pass asks for is the one the next pass doubles.
  private Pass pass(Port port) {
    Pass pass = new RunningStep(port, () -> now).pass(run);
    run.record(pass);
    return pass;
  }

  private static Pass wait(int seconds) {
    return new Pass.Wait(Duration.ofSeconds(seconds));
  }

  /** The run of a node whose subprocess execution has id {@code id} and keeps {@code store}. */
  static NodeRun nodeRun(Map<String, Object> store, String id) {
    DelegateExecution step = WaitLoopTest.executionAt(WaitLoopTest.runNode(true));
    DelegateExecution node = step.getParent();
    when(node.getId()).thenReturn(id);
    when(node.getVariableLocal(anyString())).thenAnswer(read -> store.get(read.getArgument(0)));
    doAnswer(write -> store.put(write.getArgument(0), write.getArgument(1)))
        .when(node)
        .setVariableLocal(anyString(), any());
    return NodeRun.of(step);
  }

  /** Answers the starts and outcomes it was given, in order, and records what it was asked. */
  private static final class Port implements RunPort {
    private final boolean waitsForCompletion;
    private final Deque<Start> starts;
    private final Deque<Optional<Boolean>> outcomes = new ArrayDeque<>();
    private final List<Long> readSince = new ArrayList<>();
    private final List<Boolean> done = new ArrayList<>();

    Port(boolean waitsForCompletion, Start... starts) {
      this.waitsForCompletion = waitsForCompletion;
      this.starts = new ArrayDeque<>(List.of(starts));
    }

    @Override
    public Start start(NodeRun run) {
      return starts.pop();
    }

    @Override
    public Optional<Boolean> outcomeSince(NodeRun run, long startedAt) {
      readSince.add(startedAt);
      return outcomes.pop();
    }

    @Override
    public long timeoutMillis(NodeRun run) {
      return TIMEOUT;
    }

    @Override
    public boolean waitsForCompletion(NodeRun run) {
      return waitsForCompletion;
    }

    @Override
    public void onDone(NodeRun run, boolean succeeded) {
      done.add(succeeded);
    }
  }
}
