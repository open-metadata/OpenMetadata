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

import static java.util.stream.Collectors.collectingAndThen;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toCollection;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * The rows one workflow write locks, in the order every unit takes them: the subjects' guard rows
 * grouped by entity type, types and ids sorted, then the tasks by id. Two units that lock the same
 * rows therefore never wait on each other in a cycle. Each row is locked once per unit: a row the
 * unit already holds is skipped. Every lock is held until the unit ends. A subject is locked by its
 * guard row, never by its own row, so a plain edit of it does not wait for the unit
 * (ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first).
 */
record LockPlan(List<EntityReference> subjects, List<UUID> tasks) {
  private static final String TASK_ROW = Entity.TASK + ":";

  /**
   * Takes the locks and returns the tasks that exist, as committed now. A plan that would lock a new
   * subject once the unit holds a task row is refused before it waits: that order deadlocks against
   * a unit that follows the rule. A refused lock fails the unit even where the caller catches it, so
   * the attempt replays.
   */
  List<Task> take(UnitOfWork unit, WorkflowRows rows) {
    Map<String, List<String>> newSubjects = newSubjectsByType(unit);
    if (!newSubjects.isEmpty() && unit.holdsAny(row -> row.startsWith(TASK_ROW))) {
      throw new IllegalStateException(
          "Locking %s after a task row breaks the workflow lock order: subjects first, then tasks"
              .formatted(newSubjects));
    }
    newSubjects.forEach((type, ids) -> lockSubjects(unit, rows, type, ids));
    return lockTasks(unit, rows);
  }

  /**
   * Locks the guard rows that exist of entities about to be deleted, before the delete locks their
   * rows: an entity no workflow acted on has none and nothing to wait for. Unlike {@link #take} it
   * never refuses: a delete a workflow step runs after locking its task still deletes, and its
   * cascade reaches entities no step locks first.
   */
  static void takeExisting(UnitOfWork unit, WorkflowRows rows, String type, List<UUID> ids) {
    List<String> unheld =
        ids.stream()
            .map(UUID::toString)
            .filter(id -> !unit.holds(row(type, id)))
            .distinct()
            .sorted()
            .toList();
    if (!unheld.isEmpty()) {
      failsTheUnitIfRefused(unit, () -> rows.lockExistingSubjects(unheld))
          .forEach(id -> unit.hold(row(type, id)));
    }
  }

  private Map<String, List<String>> newSubjectsByType(UnitOfWork unit) {
    return subjects.stream()
        .filter(subject -> !unit.holds(row(subject.getType(), subject.getId().toString())))
        .collect(
            groupingBy(
                EntityReference::getType,
                TreeMap::new,
                mapping(
                    subject -> subject.getId().toString(),
                    collectingAndThen(toCollection(TreeSet::new), List::copyOf))));
  }

  private static void lockSubjects(
      UnitOfWork unit, WorkflowRows rows, String type, List<String> ids) {
    failsTheUnitIfRefused(
        unit,
        () -> {
          rows.lockSubjects(type, ids);
          return null;
        });
    ids.forEach(id -> unit.hold(row(type, id)));
  }

  // Read even when held: the caller needs the task as committed now, and the row costs one read.
  private List<Task> lockTasks(UnitOfWork unit, WorkflowRows rows) {
    List<String> ids = tasks.stream().map(UUID::toString).distinct().sorted().toList();
    List<Task> locked =
        ids.isEmpty() ? List.of() : failsTheUnitIfRefused(unit, () -> rows.lockTasks(ids));
    ids.forEach(id -> unit.hold(row(Entity.TASK, id)));
    return locked;
  }

  private static <T> T failsTheUnitIfRefused(UnitOfWork unit, Supplier<T> lock) {
    try {
      return lock.get();
    } catch (RuntimeException refused) {
      unit.markRollbackOnly(refused);
      throw refused;
    }
  }

  private static String row(String type, String id) {
    return type + ":" + id;
  }
}
