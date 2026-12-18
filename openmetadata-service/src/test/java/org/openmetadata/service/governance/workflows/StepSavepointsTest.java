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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.delegate.invocation.ExecutionListenerInvocation;
import org.flowable.engine.impl.delegate.invocation.JavaDelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.TaskListenerInvocation;
import org.flowable.task.service.delegate.DelegateTask;
import org.flowable.task.service.delegate.TaskListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

/** Which workflow invocations run in a savepoint of their own. */
class StepSavepointsTest {
  private final List<String> events = new ArrayList<>();
  private final StepSavepoints savepoints = new StepSavepoints();
  private MockedStatic<WorkflowTransaction> transaction;

  @BeforeEach
  void setUp() {
    transaction = mockStatic(WorkflowTransaction.class);
    transaction
        .when(() -> WorkflowTransaction.inSavepoint(any()))
        .thenAnswer(
            invocation -> {
              events.add("savepoint");
              return invocation.<Supplier<?>>getArgument(0).get();
            });
  }

  @AfterEach
  void tearDown() {
    transaction.close();
  }

  @Test
  void aServiceTaskDelegateRunsInASavepoint() {
    JavaDelegate step = execution -> events.add("step");

    savepoints.handleInvocation(new JavaDelegateInvocation(step, mock(DelegateExecution.class)));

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
    ExecutionListener listener = execution -> events.add("listener");

    savepoints.handleInvocation(
        new ExecutionListenerInvocation(listener, mock(DelegateExecution.class)));

    assertEquals(List.of("listener"), events);
    transaction.verify(() -> WorkflowTransaction.inSavepoint(any()), never());
  }
}
