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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.ServiceUnavailableException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowUnit;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * A unit on the request pool waits at most the request budget's lock wait for a row, then replays
 * within the budget and answers 503. The held row lives in a table of this test's own, so holding
 * it blocks no other test.
 */
@Execution(ExecutionMode.CONCURRENT)
class UnitOfWorkLockWaitIT {

  private static final String TABLE =
      "lock_wait_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
  private static final String UPDATE_ROW = "UPDATE " + TABLE + " SET n = n + 1 WHERE id = 1";

  @BeforeAll
  static void createTable() {
    Entity.getJdbi()
        .useHandle(
            handle -> {
              handle.execute("CREATE TABLE " + TABLE + " (id INT PRIMARY KEY, n INT NOT NULL)");
              handle.execute("INSERT INTO " + TABLE + " (id, n) VALUES (1, 0)");
            });
  }

  @AfterAll
  static void dropTable() {
    Entity.getJdbi().useHandle(handle -> handle.execute("DROP TABLE " + TABLE));
  }

  @Test
  void aUnitOnTheRequestPoolWaitsAtMostTheRequestBudgetForARowLock() {
    boolean mysql = TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
    String sql = mysql ? "SELECT @@innodb_lock_wait_timeout" : "SHOW lock_timeout";

    String lockWait =
        UnitOfWork.run(
            () ->
                UnitOfWork.current()
                    .orElseThrow()
                    .handle()
                    .createQuery(sql)
                    .mapTo(String.class)
                    .one()
                    .toLowerCase(Locale.ROOT));

    assertEquals(mysql ? "5" : "5s", lockWait);
  }

  @Test
  void aSecondWriterOnAHeldRowGivesUpAndAnswers503() {
    Duration lockWait = DeadlockRetry.REQUEST.lockWait();
    try (Handle holder = Entity.getJdbi().open()) {
      holder.begin();
      holder.execute(UPDATE_ROW);
      long started = System.nanoTime();

      ServiceUnavailableException busy =
          assertThrows(
              ServiceUnavailableException.class,
              () ->
                  UnitOfWork.run(
                      () -> UnitOfWork.current().orElseThrow().handle().execute(UPDATE_ROW)));

      Duration waited = Duration.ofNanos(System.nanoTime() - started);
      holder.rollback();
      assertTrue(waited.compareTo(lockWait) >= 0, "waited " + waited + ", at least one lock wait");
      assertTrue(DeadlockRetry.isTransient(busy.getCause()), "a lock wait timeout replays");
    }
  }

  /** Given the ids as one list, MySQL scanned the small guard table and waited on every row. */
  @Test
  void aDeleteOfManyEntitiesDoesNotWaitForAStepOnAnotherEntity() {
    List<UUID> deleted = Stream.generate(UUID::randomUUID).limit(1000).toList();
    try (Handle step = Entity.getJdbi().open()) {
      step.begin();
      step.execute(
          "INSERT INTO workflow_subject_guard (entityId) VALUES (?)", UUID.randomUUID().toString());

      assertDoesNotThrow(
          () ->
              UnitOfWork.run(
                  () -> WorkflowUnit.lockDeletedSubjects(Entity.GLOSSARY_TERM, deleted)));

      step.rollback();
    }
  }
}
