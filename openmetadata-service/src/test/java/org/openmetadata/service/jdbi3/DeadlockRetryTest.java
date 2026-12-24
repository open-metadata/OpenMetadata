/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ServiceUnavailableException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Behavioural tests for {@link DeadlockRetry}. The exception shape mirrors production: a runtime
 * exception (Flowable / MyBatis {@code PersistenceException}) wrapping a {@link SQLException} whose
 * cause chain carries the MySQL deadlock (errno 1213). A bare checked {@code SQLException} cannot
 * escape a {@code Supplier}/{@code Runnable}, so it would never exercise the real path.
 */
class DeadlockRetryTest {

  private static final int MAX_ATTEMPTS = 4;

  private static RuntimeException deadlock() {
    SQLException sql =
        new SQLException(
            "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213);
    return new RuntimeException("### Error updating database", sql);
  }

  @Test
  void executeReturnsWithoutRetryOnSuccess() {
    AtomicInteger calls = new AtomicInteger();
    String result =
        DeadlockRetry.execute(
            () -> {
              calls.incrementAndGet();
              return "ok";
            });
    assertEquals("ok", result);
    assertEquals(1, calls.get(), "no retry on the happy path");
  }

  @Test
  void executeRetriesDeadlockThenSucceeds() {
    AtomicInteger calls = new AtomicInteger();
    String result =
        DeadlockRetry.execute(
            () -> {
              if (calls.incrementAndGet() < 3) {
                throw deadlock();
              }
              return "ok";
            });
    assertEquals("ok", result);
    assertEquals(3, calls.get(), "replays until the deadlock clears");
  }

  @Test
  void executeDoesNotRetryNonDeadlock() {
    AtomicInteger calls = new AtomicInteger();
    IllegalStateException boom = new IllegalStateException("not a deadlock");
    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                DeadlockRetry.execute(
                    () -> {
                      calls.incrementAndGet();
                      throw boom;
                    }));
    assertSame(boom, thrown, "non-deadlock errors propagate unchanged");
    assertEquals(1, calls.get(), "no retry for a non-deadlock error");
  }

  @Test
  void executeStopsAfterMaxAttemptsWhenDeadlockPersists() {
    AtomicInteger calls = new AtomicInteger();
    assertThrows(
        RuntimeException.class,
        () ->
            DeadlockRetry.execute(
                () -> {
                  calls.incrementAndGet();
                  throw deadlock();
                }));
    assertEquals(MAX_ATTEMPTS, calls.get(), "bounded at the configured max attempts");
  }

  @Test
  void runReplaysVoidCommandOnDeadlock() {
    AtomicInteger calls = new AtomicInteger();
    DeadlockRetry.run(
        () -> {
          if (calls.incrementAndGet() < 2) {
            throw deadlock();
          }
        });
    assertEquals(2, calls.get(), "void command replays once then commits");
  }

  @Test
  void isDeadlockRecognisesRetryableCodesAndMessage() {
    assertTrue(DeadlockRetry.isDeadlock(deadlock()), "errno 1213 in the cause chain");
    assertTrue(
        DeadlockRetry.isDeadlock(new SQLException("lock wait timeout", "HY000", 1205)),
        "MySQL lock-wait timeout");
    assertTrue(
        DeadlockRetry.isDeadlock(new SQLException("deadlock detected", "40P01")),
        "Postgres deadlock SQLState");
    assertTrue(
        DeadlockRetry.isDeadlock(
            new RuntimeException("Deadlock found when trying to get lock; try restarting")),
        "message match without a SQLException");
    assertFalse(DeadlockRetry.isDeadlock(new IllegalStateException("unrelated")), "not a deadlock");
    assertFalse(DeadlockRetry.isDeadlock(null), "null is not a deadlock");
  }

  @Test
  void isTransientReplaysLockConflictsAndLostConnections() {
    assertTrue(DeadlockRetry.isTransient(deadlock()), "MySQL deadlock");
    assertTrue(
        DeadlockRetry.isTransient(new SQLException("Lock wait timeout exceeded", "40001", 1205)),
        "MySQL lock wait timeout");
    assertTrue(
        DeadlockRetry.isTransient(new SQLException("canceling statement", "55P03")),
        "Postgres lock_timeout");
    assertTrue(
        DeadlockRetry.isTransient(
            new RuntimeException(new SQLException("Communications link failure", "08S01"))),
        "a dropped connection");
  }

  @Test
  void anotherSystemsFailureIsNotTransientBecauseAReplayWouldCallItAgain() {
    assertFalse(
        DeadlockRetry.isTransient(new RuntimeException(new SocketTimeoutException("read"))),
        "another system timing out");
    assertFalse(
        DeadlockRetry.isTransient(new HttpTimeoutException("request timed out")),
        "an HTTP client timing out");
    assertFalse(
        DeadlockRetry.isTransient(new ServiceUnavailableException()),
        "another system answering 503");
  }

  @Test
  void aLockWaitTimeoutIsTheOnlyRefusalThatLeavesTheTransactionOpen() {
    assertTrue(DeadlockRetry.undidTransaction(deadlock()), "a deadlock");
    assertTrue(
        DeadlockRetry.undidTransaction(new SQLException("link failure", "08S01")),
        "a dropped connection");
    assertFalse(
        DeadlockRetry.undidTransaction(new SQLException("Lock wait timeout", "40001", 1205)),
        "MySQL lock wait timeout");
    assertFalse(
        DeadlockRetry.undidTransaction(new SQLException("canceling statement", "55P03")),
        "Postgres lock_timeout");
  }

  @Test
  void isTransientLeavesEveryOtherFailurePermanent() {
    assertFalse(
        DeadlockRetry.isTransient(new SQLException("Duplicate entry", "23000", 1062)),
        "a constraint violation fails the same way again");
    assertFalse(DeadlockRetry.isTransient(new BadRequestException()), "a 400 is the caller's");
    assertFalse(DeadlockRetry.isTransient(new IllegalStateException("unrelated")), "unrelated");
    assertFalse(DeadlockRetry.isTransient(null), "null");
  }

  @Test
  void onlyAStatementWhoseOwnErrorRolledBackTheTransactionCounts() {
    SQLException postgresDeadlock = new SQLException("deadlock detected", "40P01");
    SQLException lockWaitTimeout = new SQLException("Lock wait timeout exceeded", "40001", 1205);
    SQLException rejectedAfterDeadlock =
        new SQLException("current transaction is aborted", "25P02", postgresDeadlock);

    assertTrue(
        DeadlockRetry.rollsBackTransaction((SQLException) deadlock().getCause()),
        "MySQL deadlock, errno 1213");
    assertTrue(DeadlockRetry.rollsBackTransaction(postgresDeadlock), "Postgres deadlock");
    assertTrue(
        DeadlockRetry.rollsBackTransaction(new SQLException("could not serialize", "40001")),
        "Postgres serialization failure");
    assertFalse(
        DeadlockRetry.rollsBackTransaction(lockWaitTimeout),
        "a MySQL lock wait timeout rolls back only its statement, although Connector/J reports"
            + " it as 40001");
    assertFalse(
        DeadlockRetry.rollsBackTransaction(rejectedAfterDeadlock),
        "the Postgres driver chains the deadlock into every statement it rejects afterwards");
    assertTrue(DeadlockRetry.isLockWaitTimeout(lockWaitTimeout), "MySQL errno 1205");
    assertTrue(
        DeadlockRetry.isLockWaitTimeout(new SQLException("canceling statement", "55P03")),
        "Postgres lock_timeout");
    assertFalse(DeadlockRetry.isLockWaitTimeout(postgresDeadlock), "not a lock wait timeout");
  }
}
