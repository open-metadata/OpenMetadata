/*
 *  Copyright 2021 Collate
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
package org.openmetadata.service.util.jdbi;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.ServiceUnavailableException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.UnitOfWork;

class OMSqlLoggerTest {

  private long originalThreshold;

  @BeforeEach
  void setUp() {
    originalThreshold = OMSqlLogger.getSlowQueryThresholdMs();
  }

  @AfterEach
  void tearDown() {
    OMSqlLogger.setSlowQueryThresholdMs(originalThreshold);
  }

  @Test
  void testDefaultSlowQueryThreshold() {
    assertEquals(100, OMSqlLogger.getSlowQueryThresholdMs());
  }

  @Test
  void testSetSlowQueryThreshold() {
    OMSqlLogger.setSlowQueryThresholdMs(500);
    assertEquals(500, OMSqlLogger.getSlowQueryThresholdMs());

    OMSqlLogger.setSlowQueryThresholdMs(50);
    assertEquals(50, OMSqlLogger.getSlowQueryThresholdMs());
  }

  @Test
  void countsEachDeadlockOnceAgainstTheStatementThatLostIt() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    Metrics.addRegistry(meters);
    try {
      StatementContext statement = mock(StatementContext.class);
      when(statement.getRenderedSql()).thenReturn("/* OMSqlLoggerTest.lose */ SELECT 1");
      OMSqlLogger logger = new OMSqlLogger();
      SQLException postgresDeadlock = new SQLException("deadlock detected", "40P01");

      logger.logException(statement, postgresDeadlock);
      logger.logException(
          statement, new SQLException("current transaction is aborted", "25P02", postgresDeadlock));
      logger.logException(
          statement,
          new SQLException(
              "Lock wait timeout exceeded; try restarting transaction", "40001", 1205));

      assertEquals(
          1.0,
          meters
              .get(OMSqlLogger.DEADLOCK_METRIC)
              .tag(OMSqlLogger.STATEMENT_TAG, "OMSqlLoggerTest.lose")
              .counter()
              .count());
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  @Test
  void aStatementFailsItsUnitOnlyWhenItsErrorUndidTheTransaction() throws SQLException {
    SQLException deadlock = new SQLException("deadlock detected", "40P01");
    SQLException lostConnection = new SQLException("Communications link failure", "08S01");
    SQLException mysqlLockWait = new SQLException("Lock wait timeout exceeded", "40001", 1205);
    SQLException postgresLockWait = new SQLException("canceling statement", "55P03");
    SQLException duplicate = new SQLException("Duplicate entry", "23000", 1062);

    assertTrue(failsItsUnit(deadlock));
    assertTrue(failsItsUnit(lostConnection));
    assertFalse(failsItsUnit(mysqlLockWait));
    assertFalse(failsItsUnit(postgresLockWait));
    assertFalse(failsItsUnit(duplicate));
  }

  /** Whether a unit that catches {@code error} and carries on is still refused at its commit. */
  private static boolean failsItsUnit(SQLException error) throws SQLException {
    StatementContext statement = mock(StatementContext.class);
    Connection connection = mock(Connection.class);
    when(connection.getAutoCommit()).thenReturn(true);
    Jdbi previous = Entity.getJdbi();
    Entity.setJdbi(Jdbi.create(() -> connection).installPlugin(new SqlObjectPlugin()));
    Entity.setCollectionDAO(Entity.getJdbi().onDemand(CollectionDAO.class));
    try {
      UnitOfWork.run(() -> new OMSqlLogger().logException(statement, error));
      return false;
    } catch (ServiceUnavailableException refused) {
      return true;
    } finally {
      Entity.setJdbi(previous);
      Entity.setCollectionDAO(null);
    }
  }

  @Test
  void recordsSubSecondQueriesOnLegacyJdbiTimers() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    Metrics.addRegistry(meters);
    try {
      StatementContext statement = mock(StatementContext.class);
      when(statement.getRenderedSql()).thenReturn("SELECT 1");
      when(statement.getElapsedTime(ChronoUnit.MILLIS)).thenReturn(250L);
      double requestsBefore = totalMillis(meters, "jdbi_requests_seconds");
      double latencyBefore = totalMillis(meters, "jdbi_latency_requests_seconds");

      new OMSqlLogger().logAfterExecution(statement);

      assertEquals(250.0, totalMillis(meters, "jdbi_requests_seconds") - requestsBefore);
      assertEquals(250.0, totalMillis(meters, "jdbi_latency_requests_seconds") - latencyBefore);
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  private static double totalMillis(SimpleMeterRegistry meters, String name) {
    Timer timer = meters.find(name).timer();
    return timer == null ? 0 : timer.totalTime(TimeUnit.MILLISECONDS);
  }
}
