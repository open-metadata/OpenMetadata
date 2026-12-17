/*
 *  Copyright 2024 Collate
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

import org.jdbi.v3.core.Handle;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.resources.databases.DatasourceConfig;

/**
 * Generates human-readable task identifiers (e.g. {@code TASK-00001}) from the one-row {@code
 * new_task_sequence} table. Each number is committed at once on its own connection, as a database
 * sequence is: taken in the caller's transaction, the row would stay locked until that transaction
 * commits, serializing every task creation behind the slowest workflow command. A rolled-back
 * caller leaves a gap.
 */
public final class TaskIdGenerator {

  private TaskIdGenerator() {}

  /**
   * Allocate the next sequential task ID, formatted as {@code TASK-XXXXX}.
   * The number portion is zero-padded to 5 digits and grows beyond 5 digits if exhausted.
   */
  public static String generateTaskId() {
    return String.format("TASK-%05d", getNextSequenceId());
  }

  private static long getNextSequenceId() {
    try (Handle handle = Entity.getJdbi().open()) {
      CollectionDAO.TaskDAO tasks = handle.attach(CollectionDAO.class).taskDAO();
      long next;
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        tasks.incrementSequenceMysql();
        next = tasks.getLastInsertIdMysql();
      } else {
        next = tasks.getNextTaskIdPostgres();
      }
      return next;
    }
  }
}
