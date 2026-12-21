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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.HttpHeaders;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionException;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * The only mock is the JDBC boundary: a connection that records commits, rollbacks and the
 * statements sent to it. The unit runs over a real Jdbi.
 */
class UnitOfWorkTest {

  private final List<String> statements = new ArrayList<>();
  private Jdbi previousJdbi;
  private Connection connection;

  @BeforeEach
  void setUp() throws SQLException {
    previousJdbi = Entity.getJdbi();
    connection = recordingConnection();
    DataSource dataSource = mock(DataSource.class);
    when(dataSource.getConnection()).thenReturn(connection);
    Entity.setJdbi(Jdbi.create(dataSource).installPlugin(new SqlObjectPlugin()));
    Entity.setCollectionDAO(Entity.getJdbi().onDemand(CollectionDAO.class));
  }

  @AfterEach
  void tearDown() {
    Entity.setJdbi(previousJdbi);
    Entity.setCollectionDAO(null);
  }

  @Test
  void aUnitWhoseTransactionKeepsRollingBackAnswers503AfterItsLastAttempt() throws SQLException {
    AtomicInteger attempts = new AtomicInteger();

    ServiceUnavailableException busy =
        assertThrows(
            ServiceUnavailableException.class,
            () ->
                UnitOfWork.run(
                    () -> {
                      attempts.incrementAndGet();
                      UnitOfWork.recordRollback(deadlock());
                      return "caught and carried on";
                    }));

    assertEquals(DeadlockRetry.REQUEST.attempts(), attempts.get(), "every attempt replays whole");
    assertEquals("5", busy.getResponse().getHeaderString(HttpHeaders.RETRY_AFTER));
    TransactionException refused = assertInstanceOf(TransactionException.class, busy.getCause());
    assertTrue(
        refused.getMessage().contains("Deadlock found when trying to get lock"),
        "the database's message must reach the log");
    verify(connection, never()).commit();
  }

  @Test
  void anEngineThreadsUnitGetsTheEngineBudgetAndRethrowsTheDatabaseFailure() {
    DataSource enginePool = mock(DataSource.class);
    AtomicInteger attempts = new AtomicInteger();
    WorkflowConnections.register(enginePool);
    try {
      TransactionException refused =
          assertThrows(
              TransactionException.class,
              () ->
                  WorkflowConnections.onEnginePool(
                      () ->
                          UnitOfWork.run(
                              () -> {
                                attempts.incrementAndGet();
                                UnitOfWork.recordRollback(deadlock());
                                return "caught and carried on";
                              })));
      assertTrue(DeadlockRetry.isTransient(refused), "the engine retries the job itself");
    } finally {
      WorkflowConnections.unregister(enginePool);
    }

    assertEquals(DeadlockRetry.ENGINE.attempts(), attempts.get());
  }

  @Test
  void replaysTheWholeUnitAfterADeadlock() throws SQLException {
    AtomicInteger attempts = new AtomicInteger();

    UnitOfWork.run(
        () -> {
          if (attempts.incrementAndGet() == 1) {
            throw new IllegalStateException(deadlock());
          }
        });

    assertEquals(2, attempts.get());
    verify(connection).rollback();
    verify(connection).commit();
  }

  @Test
  void aUnitMarkedRollbackOnlyFailsAtCommitAndIsNotReplayed() throws SQLException {
    AtomicInteger attempts = new AtomicInteger();

    assertThrows(
        TransactionException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  attempts.incrementAndGet();
                  UnitOfWork.current()
                      .orElseThrow()
                      .markRollbackOnly(new IllegalStateException("a joined command failed"));
                }));

    assertEquals(1, attempts.get(), "a permanent cause is not replayed");
    verify(connection, never()).commit();
    verify(connection, times(1)).rollback();
  }

  @Test
  void aUnitWithoutARollbackReturnsItsResult() {
    assertEquals("done", UnitOfWork.run(() -> "done"));
  }

  @Test
  void aRollbackOutsideAUnitIsNotCarriedIntoTheNextOne() {
    UnitOfWork.recordRollback(deadlock());

    assertEquals("clean", UnitOfWork.run(() -> "clean"));
  }

  @Test
  void aFailingBodyIsRethrownUnchanged() {
    IllegalStateException thrown = new IllegalStateException("refused");

    assertSame(
        thrown,
        assertThrows(
            IllegalStateException.class,
            () ->
                UnitOfWork.run(
                    () -> {
                      throw thrown;
                    })));
  }

  @Test
  void aRollbackSwallowedInsideANestedRunFailsTheEnclosingUnit() {
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  UnitOfWork.run(() -> UnitOfWork.recordRollback(deadlock()));
                  return "outer";
                }));
  }

  @Test
  void aNestedRunJoinsTheOpenUnitAndTakesNoSavepoint() throws SQLException {
    List<UnitOfWork> seen = new ArrayList<>();

    UnitOfWork.run(
        () -> {
          seen.add(UnitOfWork.current().orElseThrow());
          UnitOfWork.run(() -> seen.add(UnitOfWork.current().orElseThrow()));
        });

    assertSame(seen.get(0), seen.get(1), "a nested run joins the open unit");
    assertTrue(UnitOfWork.current().isEmpty(), "the unit closes with its outermost run");
    verify(connection, never()).setSavepoint(anyString());
    verify(connection).commit();
  }

  @Test
  void aDeadlockRetryInsideAUnitRunsOnceAndLeavesTheReplayToTheUnit() {
    AtomicInteger inner = new AtomicInteger();
    AtomicInteger outer = new AtomicInteger();

    UnitOfWork.run(
        () -> {
          if (outer.incrementAndGet() == 1) {
            DeadlockRetry.run(
                () -> {
                  inner.incrementAndGet();
                  throw new IllegalStateException(deadlock());
                });
          }
        });

    assertEquals(1, inner.get(), "replaying a fragment would commit it without the rest");
    assertEquals(2, outer.get());
  }

  @Test
  void theUnitExposesItsTransactionHandleAndDaoOnlyWhileOpen() {
    UnitOfWork.run(
        () -> {
          UnitOfWork unit = UnitOfWork.current().orElseThrow();
          assertTrue(unit.handle().isInTransaction());
          assertNotNull(unit.dao());
        });

    assertThrows(
        IllegalStateException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  throw new IllegalStateException("mutation failed");
                }));
    assertTrue(UnitOfWork.current().isEmpty(), "a failed unit must not stay open on the thread");
  }

  @Test
  void anEffectRunsOnlyAfterTheUnitCommits() {
    AtomicInteger ran = new AtomicInteger();

    UnitOfWork.run(
        () -> {
          UnitOfWork.current().orElseThrow().afterCommit(ran::incrementAndGet);
          assertEquals(0, ran.get(), "nothing runs before the commit");
        });
    assertEquals(1, ran.get());

    assertThrows(
        IllegalStateException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  PostCommitActionQueue.runOrDefer(ran::incrementAndGet);
                  throw new IllegalStateException("rolled back");
                }));
    assertEquals(1, ran.get(), "a rolled-back unit drops its effects");

    PostCommitActionQueue.runOrDefer(ran::incrementAndGet);
    assertEquals(2, ran.get(), "the queue closes with the unit, so an action outside one runs now");
  }

  @Test
  void aFailedStepRollsBackToItsSavepointAndReleasesIt() throws SQLException {
    UnitOfWork.run(
        () ->
            assertThrows(
                IllegalStateException.class,
                () ->
                    UnitOfWork.current()
                        .orElseThrow()
                        .savepoint(
                            () -> {
                              throw new IllegalStateException("a step's write failed");
                            })));

    verify(connection).rollback(any(Savepoint.class));
    assertTrue(statements.stream().anyMatch(sql -> sql.startsWith("RELEASE SAVEPOINT om_step_")));
    verify(connection).commit();
  }

  @Test
  void aFailedStepDropsTheEffectsItQueued() {
    List<String> ran = new ArrayList<>();

    UnitOfWork.run(
        () -> {
          UnitOfWork unit = UnitOfWork.current().orElseThrow();
          unit.afterCommit(() -> ran.add("before the step"));
          assertThrows(
              IllegalStateException.class,
              () ->
                  unit.savepoint(
                      () -> {
                        unit.afterCommit(() -> ran.add("in the failed step"));
                        throw new IllegalStateException("a step's write failed");
                      }));
        });

    assertEquals(List.of("before the step"), ran);
  }

  @Test
  void anErrorWhileRollingBackAStepStillDropsItsEffects() throws SQLException {
    List<String> ran = new ArrayList<>();
    doThrow(new OutOfMemoryError("rolling back")).when(connection).rollback(any(Savepoint.class));

    UnitOfWork.run(
        () -> {
          UnitOfWork unit = UnitOfWork.current().orElseThrow();
          unit.afterCommit(() -> ran.add("before the step"));
          assertThrows(
              OutOfMemoryError.class,
              () ->
                  unit.savepoint(
                      () -> {
                        unit.afterCommit(() -> ran.add("in the failed step"));
                        throw new IllegalStateException("a step's write failed");
                      }));
        });

    assertEquals(List.of("before the step"), ran);
  }

  @Test
  void aStepThatReturnsNothingRunsOnceInItsSavepoint() throws SQLException {
    AtomicInteger runs = new AtomicInteger();

    UnitOfWork.run(
        () ->
            UnitOfWork.current()
                .orElseThrow()
                .savepoint(
                    () -> {
                      runs.incrementAndGet();
                      return null;
                    }));

    assertEquals(1, runs.get());
    verify(connection).setSavepoint(anyString());
  }

  @Test
  void aReplayedAttemptHoldsNoRowFromTheAttemptBefore() {
    List<Boolean> heldAtStart = new ArrayList<>();
    AtomicInteger attempts = new AtomicInteger();

    UnitOfWork.run(
        () -> {
          UnitOfWork unit = UnitOfWork.current().orElseThrow();
          heldAtStart.add(unit.holds("task:1"));
          unit.hold("task:1");
          if (attempts.incrementAndGet() == 1) {
            throw new IllegalStateException(deadlock());
          }
        });

    assertEquals(List.of(false, false), heldAtStart, "the rolled-back attempt released its locks");
  }

  @Test
  void aFailedStepNoLongerHoldsTheRowsItLocked() {
    UnitOfWork.run(
        () -> {
          UnitOfWork unit = UnitOfWork.current().orElseThrow();
          unit.hold("glossaryTerm:1");
          assertThrows(
              IllegalStateException.class,
              () ->
                  unit.savepoint(
                      () -> {
                        unit.hold("task:1");
                        throw new IllegalStateException("a step's write failed");
                      }));

          assertTrue(unit.holds("glossaryTerm:1"));
          assertFalse(unit.holds("task:1"), "Postgres releases them with the savepoint");
        });
  }

  private static SQLException deadlock() {
    return new SQLException(
        "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213);
  }

  /** Records every statement. */
  private Connection recordingConnection() throws SQLException {
    ResultSet resultSet = mock(ResultSet.class);
    PreparedStatement statement = mock(PreparedStatement.class);
    when(statement.execute()).thenReturn(true);
    when(statement.getResultSet()).thenReturn(resultSet);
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
