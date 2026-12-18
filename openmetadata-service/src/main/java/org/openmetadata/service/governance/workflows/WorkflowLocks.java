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

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

import java.util.Collection;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.TransactionRollbackTracker;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/**
 * The lock order every workflow transaction follows: the subject entities' rows first, then the
 * task rows, each group in id order (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction).
 * Called as the first statements of the transaction; each lock is held until it ends.
 */
public final class WorkflowLocks {

  private WorkflowLocks() {}

  public static void lockSubject(EntityReference subject) {
    lock(List.of(subject), List.of());
  }

  /** Locks the row of the entity a workflow's entity link names. */
  public static void lockSubject(EntityLink subject) {
    lockSubject(
        Entity.getEntityReferenceByName(
            subject.getEntityType(), subject.getEntityFQN(), Include.ALL));
  }

  /**
   * Locks each subject's own row, ordered by entity type, then id; then the task rows, ordered by
   * id. One call takes both, so no caller can lock a task before its subject. Returns the task rows
   * it locked, as committed now.
   */
  public static List<String> lock(Collection<EntityReference> subjects, Collection<UUID> taskIds) {
    subjects.stream()
        .collect(
            groupingBy(
                EntityReference::getType,
                TreeMap::new,
                mapping(subject -> subject.getId().toString(), toList())))
        .forEach((type, ids) -> lockSubjects(Entity.getEntityRepository(type).getDao(), ids));
    List<String> tasks = taskIds.stream().map(UUID::toString).toList();
    EntityDAO<?> taskDao = Entity.getEntityRepository(Entity.TASK).getDao();
    return tasks.isEmpty()
        ? List.of()
        : lockRows(() -> taskDao.lockJsonForUpdate(taskDao.getTableName(), tasks));
  }

  private static void lockSubjects(EntityDAO<?> dao, List<String> ids) {
    lockRows(() -> dao.lockIdsForUpdate(dao.getTableName(), ids));
  }

  // A lock refused past LOCK_WAIT fails the attempt, so the boundary replays the whole unit even
  // where a workflow node catches the error and routes the run to its failure path.
  private static List<String> lockRows(Supplier<List<String>> lock) {
    try {
      return lock.get();
    } catch (RuntimeException refused) {
      TransactionRollbackTracker.recordRollback(refused);
      throw refused;
    }
  }
}
