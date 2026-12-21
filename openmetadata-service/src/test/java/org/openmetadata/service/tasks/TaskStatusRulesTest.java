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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskEntityStatus;

class TaskStatusRulesTest {
  private static final Set<TaskEntityStatus> UNDECIDED =
      Set.of(TaskEntityStatus.Open, TaskEntityStatus.InProgress, TaskEntityStatus.Pending);

  @ParameterizedTest
  @EnumSource(TaskEntityStatus.class)
  void onlyATaskNoOneDecidedIsUndecided(TaskEntityStatus status) {
    assertEquals(
        UNDECIDED.contains(status), TaskStatusRules.isUndecided(new Task().withStatus(status)));
  }

  @ParameterizedTest
  @EnumSource(TaskEntityStatus.class)
  void aDeletedTaskIsNeverUndecided(TaskEntityStatus status) {
    assertFalse(TaskStatusRules.isUndecided(new Task().withStatus(status).withDeleted(true)));
  }
}
