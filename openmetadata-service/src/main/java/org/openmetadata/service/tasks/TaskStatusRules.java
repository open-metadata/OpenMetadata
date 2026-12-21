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

import java.util.Set;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskEntityStatus;

/** Which tasks still wait for a decision. */
public final class TaskStatusRules {
  private static final Set<TaskEntityStatus> UNDECIDED =
      Set.of(TaskEntityStatus.Open, TaskEntityStatus.InProgress, TaskEntityStatus.Pending);

  private TaskStatusRules() {}

  /**
   * Whether no one has decided the task yet. Approved, Granted and ManualRevoke are not terminal,
   * since a data access workflow goes on from them, but each carries a decision that a close must
   * not erase. An expiry still acts on them: it ends access that was granted.
   */
  public static boolean isUndecided(Task task) {
    return task != null
        && !Boolean.TRUE.equals(task.getDeleted())
        && UNDECIDED.contains(task.getStatus());
  }
}
