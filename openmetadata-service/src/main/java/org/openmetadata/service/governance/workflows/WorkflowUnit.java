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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.tasks.TaskStatusRules;

/**
 * The only way code takes workflow locks. A caller names its target (a task, a subject); the unit
 * plans the locks ({@link LockPlan}), takes them in the one lock order, reads the rows fresh under
 * them and hands the caller what it asked for.
 *
 * <p>A task being resolved is never cancelled by its own entity change
 * (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change). The resolution,
 * its workflow step and the entity change run in one unit, so a close the change asks for on this
 * thread waits until the resolution's body ends and then runs only if the task is still undecided.
 * A close on any other thread waits for the task's row lock, and by then the decision has
 * committed.
 */
public final class WorkflowUnit {
  static final WorkflowUnit OM = new WorkflowUnit(Units.OM, WorkflowRows.OM);

  private final Units units;
  private final WorkflowRows rows;
  // The tasks this thread is resolving, with the closes asked for meanwhile.
  private final ThreadLocal<Map<UUID, List<Runnable>>> resolving =
      ThreadLocal.withInitial(HashMap::new);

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
   * Takes the workflow lock of the entity a workflow is about, then reads it. Only inside a unit of
   * work, which holds the lock until it commits: a lock taken outside one would end with its own
   * statement. The lock is the entity's guard row, so a plain edit of the entity does not wait.
   */
  public static <T> T lockedSubject(EntityLink subject, String fields) {
    return OM.subject(subject, fields);
  }

  /** Takes the workflow lock of the entity a workflow is about; only inside a unit of work. */
  public static void lockSubject(EntityReference subject) {
    OM.lockSubjects(List.of(subject));
  }

  /**
   * Takes the workflow locks of entities about to be deleted, as the delete's first locks: the
   * delete ends their workflows after locking their rows, so it waits for a step on them before it
   * holds anything that step needs. Tasks are never a workflow's subject. Outside a unit of work
   * there is no transaction to hold the locks, so it takes none.
   */
  public static void lockDeletedSubjects(String entityType, List<UUID> ids) {
    OM.lockExistingSubjects(entityType, ids);
  }

  /**
   * Runs {@code work} on one entity of a batch: its subject locked, then read. On a batch helper
   * thread it opens a unit of its own, so the lock is held for the write it guards and one entity's
   * failure never rolls back another's. Run inline, inside the node's unit, it takes a savepoint of
   * that unit instead, so a failure still drops only this entity's work.
   */
  public static <T> void forSubject(EntityLink subject, String fields, Consumer<T> work) {
    OM.onSubject(subject, fields, work);
  }

  /**
   * The open tasks of a run, as {@code openTasks} lists them. Outside a unit of work its method
   * opens one, on the thread's pool.
   */
  public static RunUnit forRun(Supplier<List<UUID>> openTasks) {
    return OM.run(openTasks);
  }

  /** Whether this thread is resolving the task now. */
  public static boolean isResolving(UUID taskId) {
    return OM.resolves(taskId);
  }

  boolean resolves(UUID taskId) {
    return resolving.get().containsKey(taskId);
  }

  TaskUnit task(UUID taskId, Task asRead) {
    return new TaskUnit(taskId, asRead);
  }

  RunUnit run(Supplier<List<UUID>> openTasks) {
    return new RunUnit(openTasks);
  }

  <T> T subject(EntityLink link, String fields) {
    lockSubjects(List.of(rows.subjectOf(link)));
    return rows.readSubject(link, fields);
  }

  <T> void onSubject(EntityLink link, String fields, Consumer<T> work) {
    Supplier<Void> step =
        () -> {
          work.accept(subject(link, fields));
          return null;
        };
    units.current().ifPresentOrElse(unit -> unit.savepoint(step), () -> units.run(step));
  }

  void lockExistingSubjects(String type, List<UUID> ids) {
    if (!Entity.TASK.equals(type) && !ids.isEmpty()) {
      units.current().ifPresent(unit -> LockPlan.takeExisting(unit, rows, type, ids));
    }
  }

  void lockSubjects(List<EntityReference> subjects) {
    new LockPlan(subjects, List.of()).take(openUnit(), rows);
  }

  private Task lockTask(UUID taskId) {
    EntityReference subject = rows.subjectOf(taskId);
    List<Task> locked =
        new LockPlan(subject == null ? List.of() : List.of(subject), List.of(taskId))
            .take(openUnit(), rows);
    return locked.isEmpty() ? null : locked.get(0);
  }

  private void lockTasks(List<EntityReference> subjects, List<UUID> taskIds) {
    new LockPlan(subjects, taskIds).take(openUnit(), rows);
  }

  private List<EntityReference> subjectsOf(List<UUID> taskIds) {
    return taskIds.stream().map(rows::subjectOf).filter(Objects::nonNull).toList();
  }

  private <R> R whileResolving(UUID taskId, Supplier<R> resolution) {
    Map<UUID, List<Runnable>> open = resolving.get();
    boolean outermost = open.putIfAbsent(taskId, new ArrayList<>()) == null;
    R result;
    try {
      result = resolution.get();
    } catch (RuntimeException | Error failure) {
      if (outermost) {
        open.remove(taskId);
      }
      throw failure;
    }
    if (outermost) {
      open.remove(taskId).forEach(Runnable::run);
    }
    return result;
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
     * it ran. A task decided meanwhile keeps its decision. Asked during the task's resolution on
     * this thread, it runs once the resolution ends instead, and returns false.
     */
    public boolean ifUndecided(Consumer<Task> work) {
      AtomicBoolean ran = new AtomicBoolean();
      locked(
          current -> {
            if (TaskStatusRules.isUndecided(current)) {
              work.accept(current);
              ran.set(true);
            }
          });
      return ran.get();
    }

    /**
     * Runs {@code work} on the task as committed now, null when it does not exist, for a caller
     * whose rule for acting on it is its own. Asked during the task's resolution on this thread, it
     * runs once the resolution ends instead.
     */
    public void locked(Consumer<Task> work) {
      List<Runnable> deferred = resolving.get().get(taskId);
      if (deferred == null) {
        units.run(
            () -> {
              work.accept(lockTask(taskId));
              return null;
            });
      } else {
        Runnable close = () -> locked(work);
        deferred.add(close);
        units.current().ifPresent(unit -> unit.onUndo(() -> deferred.remove(close)));
      }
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
            return whileResolving(taskId, () -> work.apply(target));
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

  /** The open tasks of one run, each locked after the entity it is about. */
  public final class RunUnit {
    private final Supplier<List<UUID>> openTasks;

    private RunUnit(Supplier<List<UUID>> openTasks) {
      this.openTasks = openTasks;
    }

    /**
     * Locks the subjects of the tasks listed and lists them again, until the listing names no new
     * subject: a resolution this waited for may have opened the next task of the run, about another
     * entity even, and has committed it by then. Only then locks the tasks, since no subject may be
     * locked after a task. Runs {@code work} with the tasks held.
     */
    public void run(Consumer<List<UUID>> work) {
      units.run(
          () -> {
            Set<UUID> lockedSubjects = new HashSet<>();
            List<UUID> listed = openTasks.get();
            List<EntityReference> subjects = subjectsOf(listed);
            while (lockedSubjects.addAll(subjects.stream().map(EntityReference::getId).toList())) {
              lockSubjects(subjects);
              listed = openTasks.get();
              subjects = subjectsOf(listed);
            }
            lockTasks(subjects, listed);
            work.accept(listed);
            return null;
          });
    }
  }
}
