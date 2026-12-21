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

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.tasks.TaskStatusRules;

/**
 * The only way code takes workflow locks. A caller names its target (a task, a subject); the unit
 * plans the locks ({@link LockPlan}), takes them in the one lock order, reads the rows fresh under
 * them and hands the caller what it asked for.
 */
public final class WorkflowUnit {
  private static final WorkflowUnit OM = new WorkflowUnit(Units.OM, WorkflowRows.OM);

  private final Units units;
  private final WorkflowRows rows;

  WorkflowUnit(Units units, WorkflowRows rows) {
    this.units = units;
    this.rows = rows;
  }

  /** A task by id. Outside a unit of work its methods open one, on the thread's pool. */
  public static TaskUnit forTask(UUID taskId) {
    return OM.task(taskId, null);
  }

  /** A task as the caller read it, so a decision made since then is noticed. */
  public static TaskUnit forTask(Task asRead) {
    return OM.task(asRead.getId(), asRead);
  }

  /**
   * Locks the entity a workflow is about and reads it. Only inside a unit of work, which holds the
   * lock until it commits: a lock taken outside one would end with its own statement.
   */
  public static <T> T lockedSubject(EntityLink subject, String fields) {
    return OM.subject(subject, fields);
  }

  TaskUnit task(UUID taskId, Task asRead) {
    return new TaskUnit(taskId, asRead);
  }

  <T> T subject(EntityLink link, String fields) {
    UnitOfWork unit = openUnit();
    new LockPlan(List.of(rows.subjectOf(link)), List.of()).take(unit, rows);
    return rows.readSubject(link, fields);
  }

  private Task lockTask(UUID taskId) {
    EntityReference subject = rows.subjectOf(taskId);
    List<Task> locked =
        new LockPlan(subject == null ? List.of() : List.of(subject), List.of(taskId))
            .take(openUnit(), rows);
    return locked.isEmpty() ? null : locked.get(0);
  }

  private UnitOfWork openUnit() {
    return units
        .current()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "A workflow lock is taken inside a unit of work, which holds it until it ends"));
  }

  /** One task: its subject locked first, then the task, read as committed now. */
  public final class TaskUnit {
    private final UUID taskId;
    private final Task asRead;

    private TaskUnit(UUID taskId, Task asRead) {
      this.taskId = taskId;
      this.asRead = asRead;
    }

    /**
     * Runs {@code work} on the task as committed now while no one has decided it; returns whether
     * it ran. A task decided meanwhile keeps its decision.
     */
    public boolean ifUndecided(Consumer<Task> work) {
      return units.run(
          () -> {
            Task current = lockTask(taskId);
            boolean undecided = TaskStatusRules.isUndecided(current);
            if (undecided) {
              work.accept(current);
            }
            return undecided;
          });
    }

    /**
     * Runs {@code work} on the task as the caller read it, refusing with {@link
     * TaskStateConflictException} a task Cancelled, or moved to another status, since then.
     */
    public <R> R requireUndecided(Function<Task, R> work) {
      return units.run(
          () -> {
            Task current = lockTask(taskId);
            Task target = asRead == null ? current : asRead;
            requireUnchanged(current, target);
            return work.apply(target);
          });
    }

    private void requireUnchanged(Task current, Task target) {
      boolean changed =
          current != null
              && (current.getStatus() == TaskEntityStatus.Cancelled
                  || current.getStatus() != target.getStatus());
      if (changed) {
        throw TaskStateConflictException.of(
            "Task '%s' is already in status '%s'".formatted(taskId, current.getStatus()));
      }
    }
  }
}
