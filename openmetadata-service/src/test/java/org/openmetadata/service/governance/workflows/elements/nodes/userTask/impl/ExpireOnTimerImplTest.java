/*
 *  Copyright 2026 Collate.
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
package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.governance.workflows.FakeWorkflowUnit;
import org.openmetadata.service.jdbi3.TaskRepository;

class ExpireOnTimerImplTest {

  private final UUID taskId = UUID.randomUUID();
  private final DelegateExecution execution = mock(DelegateExecution.class);
  private final TaskRepository taskRepository = mock(TaskRepository.class);
  private final Task task = new Task().withId(taskId);
  private final List<String> calls = new ArrayList<>();
  private ExpireOnTimerImpl delegate;

  @BeforeEach
  void setUp() throws Exception {
    FakeWorkflowUnit units =
        new FakeWorkflowUnit(
            id -> {
              calls.add("lock");
              return task;
            });
    delegate = new ExpireOnTimerImpl(units::forTask, () -> taskRepository);
    inject("transitionIdExpr", expression("expired"));
    inject("resolutionTypeExpr", expression("Expired"));
    when(execution.getCurrentActivityId()).thenReturn("approval.expiryTimer");
    when(execution.getVariable("taskEntityId")).thenReturn(taskId.toString());
    when(taskRepository.get(any(), eq(taskId), any()))
        .thenAnswer(
            invocation -> {
              calls.add("read");
              return task;
            });
  }

  @Test
  void aTaskClosedWhileTheTimerWaitedForItKeepsThatClose() {
    task.setStatus(TaskEntityStatus.Cancelled);

    delegate.execute(execution);

    assertEquals(List.of("lock", "read"), calls);
    verify(taskRepository, never()).resolveTask(any(), any(), anyString());
  }

  @Test
  void aFailedCloseFailsTheTimerJobSoTheEngineRetriesIt() {
    IllegalStateException failure = new IllegalStateException("read failed");
    when(taskRepository.get(any(), eq(taskId), any())).thenThrow(failure);

    assertSame(
        failure, assertThrows(IllegalStateException.class, () -> delegate.execute(execution)));
  }

  private Expression expression(String value) {
    Expression expression = mock(Expression.class);
    when(expression.getValue(execution)).thenReturn(value);
    return expression;
  }

  private void inject(String name, Object value) throws Exception {
    Field field = ExpireOnTimerImpl.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(delegate, value);
  }
}
