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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flowable.common.engine.impl.context.Context;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionException;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

/**
 * The boundary every workflow command runs in, through the production {@link
 * EntityRepository#executeInTransaction} path. The only mock is the JDBC boundary: a connection
 * that records commits, rollbacks and the statements sent to it.
 */
class WorkflowTransactionTest {

  private final List<String> statements = new ArrayList<>();
  private Jdbi previousJdbi;
  private MockedStatic<DatasourceConfig> datasource;
  private Connection connection;

  /** Lets {@link WorkflowTransaction} reach the boundary; it persists nothing of its own. */
  private static class BoundaryRepo extends EntityRepository<Pipeline> {
    BoundaryRepo() {
      super("tasks", Entity.TASK, Pipeline.class, mock(CollectionDAO.PipelineDAO.class), "", "");
    }

    @Override
    protected void setFields(Pipeline entity, Fields fields, RelationIncludes includes) {}

    @Override
    protected void clearFields(Pipeline entity, Fields fields) {}

    @Override
    protected void prepare(Pipeline entity, boolean update) {}

    @Override
    protected void storeEntity(Pipeline entity, boolean update) {}

    @Override
    protected void storeRelationships(Pipeline entity) {}
  }

  @BeforeEach
  void setUp() throws SQLException {
    previousJdbi = Entity.getJdbi();
    datasource = mockStatic(DatasourceConfig.class);
    datasource.when(DatasourceConfig::getConnectionType).thenReturn(null);
    connection = recordingConnection();
    DataSource dataSource = mock(DataSource.class);
    when(dataSource.getConnection()).thenReturn(connection);
    Jdbi jdbi = Jdbi.create(dataSource).installPlugin(new SqlObjectPlugin());
    Entity.setJdbi(jdbi);
    Entity.setCollectionDAO(jdbi.onDemand(CollectionDAO.class));
    new BoundaryRepo();
  }

  @AfterEach
  void tearDown() {
    datasource.close();
    Entity.cleanup();
    Entity.setJdbi(previousJdbi);
    // Hygiene only: a boundary stranded by a failing test would confuse the next one.
    EntityRepository.exitRetryableBoundary(true);
  }

  @Test
  void opensOneReadCommittedTransaction() throws SQLException {
    WorkflowTransaction.run(() -> null);

    verify(connection, atLeastOnce())
        .setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
    verify(connection).commit();
  }

  @Test
  void hasNoConnectionOutsideATransaction() {
    assertTrue(WorkflowTransaction.currentConnection().isEmpty());
  }

  @Test
  void aNestedRunJoinsTheOpenTransaction() throws SQLException {
    WorkflowTransaction.run(
        () -> {
          Connection outer = WorkflowTransaction.currentConnection().orElseThrow();
          WorkflowTransaction.run(
              () -> {
                assertSame(outer, WorkflowTransaction.currentConnection().orElseThrow());
                return null;
              });
          return null;
        });

    verify(connection).commit();
  }

  @Test
  void aFailedNestedRunInAnEngineCommandRollsBackAndReleasesItsSavepoint() throws SQLException {
    Context.setCommandContext(mock(CommandContext.class));
    try {
      WorkflowTransaction.run(
          () -> {
            assertThrows(
                IllegalStateException.class,
                () ->
                    WorkflowTransaction.run(
                        () -> {
                          throw new IllegalStateException("nested write failed");
                        }));
            return null;
          });
    } finally {
      Context.removeCommandContext();
    }

    verify(connection).rollback(any(Savepoint.class));
    assertTrue(statements.stream().anyMatch(sql -> sql.startsWith("RELEASE SAVEPOINT om_nested_")));
    verify(connection).commit();
  }

  @Test
  void joinsATransactionOpenAtAnotherIsolationLevel() throws SQLException {
    Entity.getJdbi()
        .useTransaction(
            TransactionIsolationLevel.SERIALIZABLE,
            handle ->
                WorkflowTransaction.run(
                    () -> {
                      assertSame(
                          handle.getConnection(),
                          WorkflowTransaction.currentConnection().orElseThrow());
                      return null;
                    }));

    verify(connection, never()).setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
    verify(connection).commit();
  }

  @Test
  void retriesTheWholeUnitAfterADeadlock() throws SQLException {
    AtomicInteger attempts = new AtomicInteger();

    WorkflowTransaction.run(
        () -> {
          if (attempts.incrementAndGet() == 1) {
            throw new RuntimeException(
                new SQLException("Deadlock found when trying to get lock", "40001", 1213));
          }
          return null;
        });

    assertEquals(2, attempts.get());
    verify(connection).rollback();
    verify(connection).commit();
  }

  @Test
  void aRecordedRollbackFailsTheAttemptEvenWhenTheErrorWasCaught() throws SQLException {
    assertThrows(
        TransactionException.class,
        () ->
            WorkflowTransaction.run(
                () -> {
                  TransactionRollbackTracker.recordRollback(
                      new IllegalStateException("a joined engine command failed"));
                  return null;
                }));

    verify(connection, never()).commit();
    verify(connection, times(1)).rollback();
  }

  @Test
  void boundsTheLockWaitForThePostgresTransaction() {
    datasource.when(DatasourceConfig::getConnectionType).thenReturn(ConnectionType.POSTGRES);

    WorkflowTransaction.run(() -> null);

    assertEquals(List.of("SET LOCAL lock_timeout = '10000ms'"), statements);
  }

  @Test
  void boundsTheMySqlLockWaitAndRestoresTheSessionValue() {
    datasource.when(DatasourceConfig::getConnectionType).thenReturn(ConnectionType.MYSQL);

    WorkflowTransaction.run(() -> null);

    assertEquals(
        List.of(
            "SELECT @@SESSION.innodb_lock_wait_timeout",
            "SET SESSION innodb_lock_wait_timeout = 10",
            "SET SESSION innodb_lock_wait_timeout = 50"),
        statements);
  }

  @Test
  void restoresTheMySqlLockWaitWhenTheWorkFails() {
    datasource.when(DatasourceConfig::getConnectionType).thenReturn(ConnectionType.MYSQL);

    assertThrows(
        IllegalStateException.class,
        () ->
            WorkflowTransaction.run(
                () -> {
                  throw new IllegalStateException("work failed");
                }));

    assertEquals("SET SESSION innodb_lock_wait_timeout = 50", statements.getLast());
  }

  /** Records every statement; a query returns the MySQL default lock wait, 50. */
  private Connection recordingConnection() throws SQLException {
    ResultSet resultSet = mock(ResultSet.class);
    when(resultSet.next()).thenReturn(true, false);
    when(resultSet.getLong(1)).thenReturn(50L);
    PreparedStatement statement = mock(PreparedStatement.class);
    when(statement.execute()).thenReturn(true);
    when(statement.getResultSet()).thenReturn(resultSet);
    when(statement.executeQuery()).thenReturn(resultSet);
    Connection recording = mock(Connection.class);
    when(recording.getAutoCommit()).thenReturn(true);
    when(recording.setSavepoint(anyString())).thenReturn(mock(Savepoint.class));
    when(recording.prepareStatement(anyString()))
        .thenAnswer(invocation -> record(invocation.getArgument(0), statement));
    when(recording.prepareStatement(anyString(), anyInt(), anyInt()))
        .thenAnswer(invocation -> record(invocation.getArgument(0), statement));
    return recording;
  }

  private PreparedStatement record(String sql, PreparedStatement statement) {
    statements.add(sql);
    return statement;
  }
}
