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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TransactionRollbackTracker;

class WorkflowLocksTest {

  private final EntityDAO<?> glossaryTerms = daoOn("glossary_term_entity");
  private final EntityDAO<?> tables = daoOn("table_entity");
  private final EntityDAO<?> tasks = daoOn("task_entity");
  private MockedStatic<Entity> entity;

  @BeforeEach
  void setUp() {
    entity = mockStatic(Entity.class);
    stubRepository(Entity.GLOSSARY_TERM, glossaryTerms);
    stubRepository(Entity.TABLE, tables);
    stubRepository(Entity.TASK, tasks);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void locksSubjectsGroupedByTypeInTypeOrder() {
    UUID table = UUID.randomUUID();
    UUID term = UUID.randomUUID();
    UUID otherTerm = UUID.randomUUID();

    WorkflowLocks.lockSubjects(
        List.of(
            reference(Entity.TABLE, table),
            reference(Entity.GLOSSARY_TERM, term),
            reference(Entity.GLOSSARY_TERM, otherTerm)));

    InOrder order = inOrder(glossaryTerms, tables);
    order
        .verify(glossaryTerms)
        .lockIdsForUpdate("glossary_term_entity", List.of(term.toString(), otherTerm.toString()));
    order.verify(tables).lockIdsForUpdate("table_entity", List.of(table.toString()));
  }

  @Test
  void locksTaskRowsInOneStatement() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();

    WorkflowLocks.lockTasks(List.of(first, second));

    verify(tasks).lockIdsForUpdate("task_entity", List.of(first.toString(), second.toString()));
  }

  @Test
  void aRefusedLockFailsTheAttemptEvenWhereTheCallerCatchesIt() {
    UUID task = UUID.randomUUID();
    RuntimeException refused =
        new RuntimeException(
            "lock refused",
            new SQLException(
                "Lock wait timeout exceeded; try restarting transaction", "40001", 1205));
    doThrow(refused).when(tasks).lockIdsForUpdate(any(), any());

    try (MockedStatic<TransactionRollbackTracker> tracker =
        mockStatic(TransactionRollbackTracker.class)) {
      assertSame(
          refused,
          assertThrows(RuntimeException.class, () -> WorkflowLocks.lockTasks(List.of(task))));
      tracker.verify(() -> TransactionRollbackTracker.recordRollback(refused));
    }
  }

  @Test
  void noTasksLockNothing() {
    WorkflowLocks.lockTasks(List.of());

    verify(tasks, never()).lockIdsForUpdate(any(), any());
  }

  private static EntityDAO<?> daoOn(String table) {
    EntityDAO<?> dao = mock(EntityDAO.class);
    when(dao.getTableName()).thenReturn(table);
    return dao;
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private void stubRepository(String type, EntityDAO<?> dao) {
    EntityRepository repository = mock(EntityRepository.class);
    when(repository.getDao()).thenReturn(dao);
    entity.when(() -> Entity.getEntityRepository(type)).thenReturn(repository);
  }

  private static EntityReference reference(String type, UUID id) {
    return new EntityReference().withType(type).withId(id);
  }
}
