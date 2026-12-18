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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;

class ExpireOnTimerImplTest {

  private final UUID taskId = UUID.randomUUID();
  private final DelegateExecution execution = mock(DelegateExecution.class);
  private final TaskRepository taskRepository = mock(TaskRepository.class);
  private final Task task = new Task().withId(taskId);
  private MockedStatic<Entity> entity;
  private ExpireOnTimerImpl delegate;

  @BeforeEach
  void setUp() throws Exception {
    delegate = new ExpireOnTimerImpl();
    inject("transitionIdExpr", expression("expired"));
    inject("resolutionTypeExpr", expression("Expired"));
    when(execution.getCurrentActivityId()).thenReturn("approval.expiryTimer");
    when(execution.getVariable("taskEntityId")).thenReturn(taskId.toString());
    when(taskRepository.get(any(), eq(taskId), any())).thenReturn(task);
    entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityRepository(Entity.TASK)).thenReturn(taskRepository);
    entity
        .when(() -> Entity.getEntityReferenceByName(eq(Entity.USER), anyString(), any()))
        .thenReturn(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER));
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void aTaskClosedWhileTheTimerWaitedForItKeepsThatClose() {
    task.setStatus(TaskEntityStatus.Cancelled);

    delegate.execute(execution);

    InOrder order = inOrder(taskRepository);
    order.verify(taskRepository).lockForWorkflow(taskId);
    order.verify(taskRepository).get(any(), eq(taskId), any());
    verify(taskRepository, never()).resolveTask(any(), any(), anyString());
  }

  @Test
  void aFailedCloseFailsTheTimerJobSoTheEngineRetriesIt() {
    task.setStatus(TaskEntityStatus.Open);
    IllegalStateException failure = new IllegalStateException("write failed");
    doThrow(failure).when(taskRepository).resolveTask(any(), any(), anyString());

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
