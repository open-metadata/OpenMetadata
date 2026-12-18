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

import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.resources.databases.DatasourceConfig;

/**
 * Generates human-readable task identifiers (e.g. {@code TASK-00001}) from a database sequence: {@code
 * task_number_seq} on Postgres, the auto-increment {@code task_number} table on MySQL. The number
 * is taken in the caller's transaction and holds no lock until it commits, so task creations never
 * queue behind each other and never need a second connection
 * (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction). A rolled-back caller leaves a
 * gap.
 */
public final class TaskIdGenerator {

  private TaskIdGenerator() {}

  /**
   * Allocate the next sequential task ID, formatted as {@code TASK-XXXXX}.
   * The number portion is zero-padded to 5 digits and grows beyond 5 digits if exhausted.
   */
  public static String generateTaskId() {
    return String.format("TASK-%05d", nextTaskNumber());
  }

  private static long nextTaskNumber() {
    CollectionDAO.TaskDAO tasks = Entity.getCollectionDAO().taskDAO();
    long next;
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      next = tasks.takeTaskNumberMysql();
      tasks.releaseTaskNumberRowMysql(next);
    } else {
      next = tasks.takeTaskNumberPostgres();
    }
    return next;
  }
}
