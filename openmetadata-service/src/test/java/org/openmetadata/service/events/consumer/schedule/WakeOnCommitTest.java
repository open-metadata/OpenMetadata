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

package org.openmetadata.service.events.consumer.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.util.jdbi.LazySqlObjectFactory;

/**
 * A change event wakes the alerts once the transaction that wrote it commits, through the DAO every
 * event is written with. The transactions are Jdbi's own, on a connection standing in for the
 * database. AlertWake is process-wide, so each test installs its own and removes it after.
 */
class WakeOnCommitTest {
  private static final String EVENT = "{}";
  private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";

  private final AtomicBoolean batchFails = new AtomicBoolean();
  private RecordingAlertWakes wakes;
  private Jdbi jdbi;
  private ChangeEventDAO changeEvents;

  @BeforeEach
  void startAlertWakes() {
    wakes = RecordingAlertWakes.install();
    jdbi = jdbiOver(connection());
    changeEvents = jdbi.onDemand(CollectionDAO.class).changeEventDAO();
  }

  @AfterEach
  void stopAlertWakes() {
    wakes.close();
  }

  @Test
  void anEventWrittenUnderAutocommitWakesAtOnce() {
    changeEvents.insert(EVENT);

    assertEquals(1, wakes.requested(), "the event is committed as it is written");
  }

  @Test
  void anEventWrittenInATransactionWakesOnlyOnceItCommits() {
    int wakesBeforeCommit =
        jdbi.inTransaction(
            handle -> {
              changeEvents.insert(EVENT);
              return wakes.requested();
            });

    assertEquals(0, wakesBeforeCommit, "nothing is woken before the commit");
    assertEquals(1, wakes.requested(), "the commit wakes the alerts");
  }

  @Test
  void anEventWhoseTransactionRollsBackWakesNothing() {
    assertThrows(
        IllegalStateException.class,
        () ->
            jdbi.useTransaction(
                handle -> {
                  changeEvents.insert(EVENT);
                  throw new IllegalStateException("rolled back");
                }));

    assertEquals(0, wakes.requested(), "a rolled back event wakes nothing");
  }

  @Test
  void aBatchCommittedOnItsOwnWakesOnce() {
    changeEvents.insertBatch(List.of(EVENT, EVENT));

    assertEquals(1, wakes.requested(), "the batch commits in its own transaction");
  }

  @Test
  void aBatchThatFailsWakesNothing() {
    batchFails.set(true);

    assertThrows(RuntimeException.class, () -> changeEvents.insertBatch(List.of(EVENT, EVENT)));

    assertEquals(0, wakes.requested(), "a batch that rolled back wakes nothing");
  }

  @Test
  void aBatchInATransactionThatRollsBackWakesNothing() {
    assertThrows(
        IllegalStateException.class,
        () ->
            jdbi.useTransaction(
                handle -> {
                  changeEvents.insertBatch(List.of(EVENT, EVENT));
                  throw new IllegalStateException("rolled back");
                }));

    assertEquals(0, wakes.requested(), "the outer rollback takes the batch with it");
  }

  private Connection connection() {
    AtomicBoolean autoCommit = new AtomicBoolean(true);
    PreparedStatement statement =
        mock(
            PreparedStatement.class,
            call ->
                call.getMethod().getName().equals("executeBatch")
                    ? batchResult()
                    : RETURNS_DEFAULTS.answer(call));
    return mock(
        Connection.class,
        call ->
            switch (call.getMethod().getName()) {
              case "prepareStatement" -> statement;
              case "getAutoCommit" -> autoCommit.get();
              case "setAutoCommit" -> {
                autoCommit.set(call.getArgument(0));
                yield null;
              }
              default -> RETURNS_DEFAULTS.answer(call);
            });
  }

  private int[] batchResult() throws SQLException {
    if (batchFails.get()) {
      throw new SQLException("batch failed");
    }
    return new int[] {1, 1};
  }

  private static Jdbi jdbiOver(Connection connection) {
    Jdbi jdbi = Jdbi.create(() -> connection).installPlugin(new SqlObjectPlugin());
    LazySqlObjectFactory.install(jdbi);
    jdbi.getConfig(SqlStatements.class).setUnusedBindingAllowed(true);
    jdbi.getConfig(SqlObjects.class)
        .setSqlLocator(new ConnectionAwareAnnotationSqlLocator(MYSQL_DRIVER));
    return jdbi;
  }
}
