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

package org.openmetadata.service.jdbi3;

import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.entity.tasks.Task;

/**
 * What a task write asks of governance workflows. {@link TaskRepository} owns this interface and
 * governance implements it, so the repository never depends on governance code. The workflow engine
 * registers its implementation at startup ({@link TaskRepository#useWriteHooks}); until then the
 * defaults below stand in and do nothing.
 */
public interface TaskWriteHooks {
  TaskWriteHooks NONE = new TaskWriteHooks() {};

  /** Checks a new or changed task and fills in what its request decides, before its binding. */
  default void prepare(Task task, boolean update) {}

  /** Checks and fills in the task once it is bound to the workflow definition that runs it. */
  default void prepareBound(Task task, boolean update) {}

  /** Before the task's row is written: a new review locks the entity it reviews. */
  default void beforeStore(Task task, boolean update) {}

  /** After the task and its relationships are written: a review starts. */
  default void afterStore(Task task) {}

  /** Refuses a change the task's workflow does not allow, and ends what a finished one leaves. */
  default void beforeUpdate(Task original, Task updated) {}

  /** Refuses deleting a task its workflow still needs. */
  default void requireDeletable(Task task) {}

  /** Starts the run of the workflow definition {@code workflowFqn} for a new task. */
  default void startRun(Task task, String workflowFqn, Map<String, Object> variables) {}

  /**
   * Closes the task while it is still undecided and returns whether it did. With {@code endRun},
   * the run waiting on it ends too.
   */
  default boolean closeIfStillOpen(UUID taskId, String user, String comment, boolean endRun) {
    return false;
  }

  /** Closes an undecided task on a user's request and ends the run waiting on it. */
  default Task closeAndCancelRun(Task task, String user, String comment) {
    throw new IllegalStateException("Workflows have not started on this server");
  }

  /** Whether this process runs a database migration rather than serving the application. */
  default boolean inMigration() {
    return false;
  }
}
