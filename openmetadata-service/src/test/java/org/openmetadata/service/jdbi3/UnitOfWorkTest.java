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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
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

/** The only mock is the JDBC boundary; the unit runs over a real Jdbi. */
class UnitOfWorkTest {

  /** Matches {@code DeadlockRetry}'s configured {@code maxAttempts}. */
  private static final int MAX_ATTEMPTS = 4;

  private Jdbi previousJdbi;

  @BeforeEach
  void setUp() throws SQLException {
    Connection connection = mock(Connection.class);
    when(connection.getAutoCommit()).thenReturn(true);
    DataSource dataSource = mock(DataSource.class);
    when(dataSource.getConnection()).thenReturn(connection);
    previousJdbi = Entity.getJdbi();
    Entity.setJdbi(Jdbi.create(dataSource).installPlugin(new SqlObjectPlugin()));
    Entity.setCollectionDAO(Entity.getJdbi().onDemand(CollectionDAO.class));
  }

  @AfterEach
  void tearDown() {
    Entity.setJdbi(previousJdbi);
    Entity.setCollectionDAO(null);
  }

  @Test
  void aUnitWhoseTransactionWasRolledBackFailsWithAReplayableError() {
    AtomicInteger attempts = new AtomicInteger();

    TransactionException refused =
        assertThrows(
            TransactionException.class,
            () ->
                UnitOfWork.run(
                    () -> {
                      attempts.incrementAndGet();
                      UnitOfWork.recordRollback(deadlock());
                      return "caught and carried on";
                    }));

    assertTrue(DeadlockRetry.isDeadlock(refused), "DeadlockRetry must replay the attempt");
    assertEquals(MAX_ATTEMPTS, attempts.get(), "every attempt is replayed whole");
    assertTrue(
        refused.getMessage().contains("Deadlock found when trying to get lock"),
        "the database's message must reach the caller");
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
                      UnitOfWork.recordRollback(deadlock());
                      throw thrown;
                    })));
  }

  @Test
  void aRollbackSwallowedInsideANestedRunFailsTheEnclosingUnit() {
    assertThrows(
        TransactionException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  UnitOfWork.run(() -> UnitOfWork.recordRollback(deadlock()));
                  return "outer";
                }));
  }

  @Test
  void aNestedRunJoinsTheOpenUnitAndItsHandle() {
    List<UnitOfWork> seen = new ArrayList<>();

    UnitOfWork.run(
        () -> {
          seen.add(UnitOfWork.current().orElseThrow());
          UnitOfWork.run(() -> seen.add(UnitOfWork.current().orElseThrow()));
        });

    assertSame(seen.get(0), seen.get(1), "a nested run joins the open unit");
    assertTrue(UnitOfWork.current().isEmpty(), "the unit closes with its outermost run");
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
  void aQueuedActionRunsOnlyAfterTheUnitCommits() {
    AtomicInteger ran = new AtomicInteger();

    UnitOfWork.run(
        () -> {
          PostCommitActionQueue.runOrDefer(ran::incrementAndGet);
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
    assertEquals(1, ran.get(), "a rolled-back unit drops its actions");

    PostCommitActionQueue.runOrDefer(ran::incrementAndGet);
    assertEquals(2, ran.get(), "the queue closes with the unit, so an action outside one runs now");
  }

  private static SQLException deadlock() {
    return new SQLException(
        "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213);
  }
}
