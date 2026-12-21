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

package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLTransactionRollbackException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.delegate.invocation.ExecutionListenerInvocation;
import org.flowable.engine.impl.delegate.invocation.JavaDelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.TaskListenerInvocation;
import org.flowable.task.service.delegate.DelegateTask;
import org.flowable.task.service.delegate.TaskListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.UnitOfWork;

/** Which workflow invocations run in a savepoint of their own, and what a failed one does. */
class StepSavepointsTest {
  private final List<String> events = new ArrayList<>();
  private final UnitOfWork unit = mock(UnitOfWork.class);
  private final Units units = mock(Units.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final StepSavepoints savepoints = new StepSavepoints(units, registry);
  private final DelegateExecution execution = mock(DelegateExecution.class);

  @BeforeEach
  void setUp() {
    when(unit.savepoint(any()))
        .thenAnswer(
            invocation -> {
              events.add("savepoint");
              return invocation.<Supplier<?>>getArgument(0).get();
            });
    when(units.current()).thenReturn(Optional.of(unit));
  }

  @Test
  void aServiceTaskDelegateRunsInASavepoint() {
    JavaDelegate step = ignored -> events.add("step");

    savepoints.handleInvocation(new JavaDelegateInvocation(step, execution));

    assertEquals(List.of("savepoint", "step"), events);
  }

  @Test
  void aUserTaskListenerRunsInASavepoint() {
    TaskListener listener = task -> events.add("listener");

    savepoints.handleInvocation(new TaskListenerInvocation(listener, mock(DelegateTask.class)));

    assertEquals(List.of("savepoint", "listener"), events);
  }

  @Test
  void anExecutionListenerTakesNoErrorPathAndRunsAsItIs() {
    ExecutionListener listener = ignored -> events.add("listener");

    savepoints.handleInvocation(new ExecutionListenerInvocation(listener, execution));

    assertEquals(List.of("listener"), events);
    verify(unit, never()).savepoint(any());
  }

  @Test
  void withNoUnitOpenAStepRunsAsItIs() {
    when(units.current()).thenReturn(Optional.empty());
    JavaDelegate step = ignored -> events.add("step");

    savepoints.handleInvocation(new JavaDelegateInvocation(step, execution));

    assertEquals(List.of("step"), events);
  }

  @Test
  void aPermanentFailureGoesOnToTheNodesErrorPathAndLeavesTheUnitAlone() {
    BpmnError refused = new BpmnError("workflowRuntimeException", "the entity is gone");
    JavaDelegate step = new RefusingStep(refused);

    BpmnError thrown =
        assertThrows(
            BpmnError.class,
            () -> savepoints.handleInvocation(new JavaDelegateInvocation(step, execution)));

    assertSame(refused, thrown);
    verify(unit, never()).markRollbackOnly(any());
    assertEquals(1.0, failures("permanent"));
  }

  @Test
  void aTransientFailureFailsTheUnitEvenIfTheNodeCatchesIt() {
    BpmnError deadlocked = new BpmnError("workflowRuntimeException", "deadlock");
    deadlocked.initCause(new SQLTransactionRollbackException("Deadlock found", "40001", 1213));
    JavaDelegate step = new RefusingStep(deadlocked);

    assertThrows(
        BpmnError.class,
        () -> savepoints.handleInvocation(new JavaDelegateInvocation(step, execution)));

    verify(unit).markRollbackOnly(deadlocked);
    assertEquals(1.0, failures("transient"));
  }

  private double failures(String kind) {
    return registry
        .get(StepSavepoints.FAILURES)
        .tag("step", RefusingStep.class.getSimpleName())
        .tag("kind", kind)
        .counter()
        .count();
  }

  /** A step that fails as told; named, since the metric tags a step by its class. */
  private record RefusingStep(RuntimeException failure) implements JavaDelegate {
    @Override
    public void execute(DelegateExecution execution) {
      throw failure;
    }
  }
}
