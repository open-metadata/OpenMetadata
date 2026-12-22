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
package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.LifecycleRestart;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TaskFormSchemaRepository;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * Unit tests for the {@link TaskWorkflowHandler} behavior that is specific to {@code
 * StatusUpdate} tasks. A StatusUpdate approval's sole effect is moving the entity to a new
 * lifecycle stage; if that move fails, the task must stay open rather than be recorded as
 * Approved — the same invariant the codebase already enforces for table-constraint suggestions.
 */
class StatusUpdateTaskWorkflowTest {
  private static final String ORDERS = "svc.db.schema.orders";

  private MockedStatic<Entity> entity;
  private Table orders;
  private EntityRepository<?> tableRepository;
  private TaskFormSchemaRepository formRepository;

  @BeforeEach
  void setUp() {
    orders =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName(ORDERS)
            .withEntityStatus(EntityStatus.DRAFT);
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", Entity.TABLE);
    tableRepository = mock(EntityRepository.class);
    formRepository = mock(TaskFormSchemaRepository.class);
    entity = mockStatic(Entity.class);
    entity
        .when(() -> Entity.getEntityRepository(eq(Entity.TABLE)))
        .thenAnswer(i -> tableRepository);
    entity
        .when(() -> Entity.getEntityRepository(eq(Entity.TASK_FORM_SCHEMA)))
        .thenAnswer(i -> formRepository);
    TaskRepository taskRepository = mock(TaskRepository.class);
    entity.when(() -> Entity.getEntityRepository(eq(Entity.TASK))).thenAnswer(i -> taskRepository);
    entity
        .when(() -> Entity.getEntity(any(EntityReference.class), anyString(), any(Include.class)))
        .thenAnswer(invocation -> orders);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  /**
   * The core regression: when the entity-status patch throws (e.g. optimistic-lock race, DB error
   * after retries, or an invalid status enum on a misconfigured playbook), the exception must
   * escape {@code applyEntityChanges} so the task is not finalized as Approved while the entity
   * stays in its old stage.
   */
  @Test
  void aFailureWhileApplyingAStatusMove_escapesSoTheTaskStaysOpen() throws Exception {
    doThrow(new IllegalStateException("write failed"))
        .when(tableRepository)
        .patch(any(), any(UUID.class), anyString(), any(), any(), anyString(), anyString());

    Task task = statusUpdateTask("Deprecated");

    InvocationTargetException thrown =
        assertThrows(InvocationTargetException.class, () -> invokeApplyEntityChanges(task, true));

    assertEquals("write failed", thrown.getCause().getMessage());
  }

  /**
   * When the stage move fails, the lifecycle restart must not be scheduled — there is nothing to
   * restart. This also verifies the exception escapes before the {@code
   * LifecycleRestart.afterApprovedRequest} call.
   */
  @Test
  void aFailureWhileApplyingAStatusMove_doesNotRestartTheLifecycle() throws Exception {
    try (MockedStatic<LifecycleRestart> restart = mockStatic(LifecycleRestart.class)) {
      doThrow(new IllegalStateException("write failed"))
          .when(tableRepository)
          .patch(any(), any(UUID.class), anyString(), any(), any(), anyString(), anyString());

      Task task = statusUpdateTask("Deprecated");

      assertThrows(InvocationTargetException.class, () -> invokeApplyEntityChanges(task, true));

      restart.verify(
          () ->
              LifecycleRestart.afterApprovedRequest(
                  any(EntityReference.class), anyString(), anyString()),
          never());
    }
  }

  /**
   * A task of another type that happens to use the same {@code patchEntityField} action must still
   * fail open — only StatusUpdate approvals propagate the failure, mirroring the table-constraint
   * carve-out that only applies to key-restricted suggestions.
   */
  @Test
  void aFailureOnAnotherTaskTypeUsingPatchEntityField_isNotPropagated() throws Exception {
    doThrow(new IllegalStateException("write failed"))
        .when(tableRepository)
        .patch(any(), any(UUID.class), anyString(), any(), any(), anyString(), anyString());

    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withType(TaskEntityType.RequestApproval)
            .withAbout(tableRef())
            .withPayload(Map.of("entityStatus", "Approved"));

    assertDoesNotThrow(() -> invokeApplyEntityChanges(task, true));
    // The patch was attempted (the action ran) but the exception did not escape.
    verify(tableRepository, atLeastOnce())
        .patch(any(), any(UUID.class), anyString(), any(), any(), anyString(), anyString());
  }

  private static Task statusUpdateTask(String newStatus) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("newStatus", newStatus);
    payload.put("currentStatus", "Draft");
    payload.put("reason", "No longer used");
    return new Task()
        .withId(UUID.randomUUID())
        .withType(TaskEntityType.StatusUpdate)
        .withAbout(tableRef())
        .withPayload(payload);
  }

  private static EntityReference tableRef() {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.TABLE)
        .withFullyQualifiedName(ORDERS);
  }

  private static void invokeApplyEntityChanges(Task task, boolean approved) throws Exception {
    Method applyEntityChanges =
        TaskWorkflowHandler.class.getDeclaredMethod(
            "applyEntityChanges",
            Task.class,
            boolean.class,
            String.class,
            Object.class,
            String.class);
    applyEntityChanges.setAccessible(true);
    applyEntityChanges.invoke(
        TaskWorkflowHandler.getInstance(), task, approved, null, null, "approver");
  }
}
