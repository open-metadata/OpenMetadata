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

import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.sql.SQLException;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.HandleScope;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.extension.HandleSupplier;
import org.openmetadata.service.Entity;

/**
 * Retry for a unit of work that can lose a deadlock race on hot rows.
 *
 * <p>The retry scope is the outermost transaction on the thread. When the database rolls a
 * transaction back on a deadlock it has already released every lock it held, so re-invoking the
 * operation that opened it replays the whole unit atomically in a fresh transaction. Inside a
 * transaction that is already open, {@link #execute} runs the operation once: replaying only the
 * inner part against a transaction the database discarded would commit a fragment of the unit, so
 * the error goes up to the boundary that opened it. Workflow engine commands join that transaction
 * too (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction). Do not push this down into
 * {@code CollectionDAO}: retrying one statement outside its transaction would lose the earlier
 * writes in it.
 *
 * <p>Backoff is synchronous: the calling thread waits between attempts, after the transaction has
 * been rolled back, so no database lock is held while it backs off. Exponential base 50 ms ×
 * 2^(attempt-1) with 50% jitter: attempt 1 about 25-75 ms, attempt 2 about 50-150 ms, attempt 3
 * about 100-300 ms.
 */
@Slf4j
public final class DeadlockRetry {
  private static final RetryConfig CONFIG =
      RetryConfig.custom()
          .maxAttempts(4)
          .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(50, 2.0, 0.5))
          .retryOnException(DeadlockRetry::isDeadlock)
          .build();

  private static final Retry RETRY = Retry.of("db-deadlock", CONFIG);
  private static final int MYSQL_LOCK_WAIT_TIMEOUT = 1205;
  private static final int MYSQL_DEADLOCK = 1213;
  private static final String SERIALIZATION_FAILURE = "40001";
  private static final String POSTGRES_DEADLOCK = "40P01";
  private static final String POSTGRES_LOCK_NOT_AVAILABLE = "55P03";
  private static final String DEADLOCK_MESSAGE = "Deadlock found when trying to get lock";

  static {
    RETRY
        .getEventPublisher()
        .onRetry(
            event ->
                LOG.warn(
                    "Retrying transactional operation after deadlock (attempt {}, waiting {})",
                    event.getNumberOfRetryAttempts(),
                    event.getWaitInterval()));
  }

  private DeadlockRetry() {}

  /**
   * Runs {@code operation} with deadlock retry when it opens the transaction, or once as part of
   * the transaction already open on this thread. {@code operation} must open its own transaction
   * (a JDBI {@code inTransaction} or {@code @Transaction} method) so each retry is a fresh, atomic
   * unit of work.
   */
  public static <T> T execute(Supplier<T> operation) {
    return inOpenTransaction() ? operation.get() : RETRY.executeSupplier(operation);
  }

  /** The {@link Runnable} equivalent of {@link #execute(Supplier)}. */
  public static void run(Runnable operation) {
    execute(
        () -> {
          operation.run();
          return null;
        });
  }

  /** {@code true} while a database transaction is open on this thread. Never opens one. */
  public static boolean inOpenTransaction() {
    return openTransaction().isPresent();
  }

  /** The handle of the transaction open on this thread, if any. Never opens one. */
  static Optional<Handle> openTransaction() {
    return Optional.ofNullable(Entity.getJdbi())
        .map(Jdbi::getHandleScope)
        .map(HandleScope::get)
        .map(HandleSupplier::getHandle)
        .filter(Handle::isInTransaction);
  }

  /** {@code true} if {@code throwable} (or any cause in its chain) is a MySQL/Postgres deadlock,
   * lock-wait timeout or serialization failure that is safe to retry as a fresh transaction. */
  public static boolean isDeadlock(Throwable throwable) {
    // Walk every link — JDBI wraps SQLException in UnableToExecuteStatementException, and some
    // drivers wrap the deadlock further with a connection-release or cleanup exception that
    // ends up as the terminal cause. Checking only the leaf would miss those cases and silently
    // skip the retry.
    boolean deadlock = false;
    Throwable current = throwable;
    int guard = 0;
    while (!deadlock && current != null && guard++ < 32) {
      deadlock = isDeadlockLink(current);
      current = current.getCause() == current ? null : current.getCause();
    }
    return deadlock;
  }

  private static boolean isDeadlockLink(Throwable link) {
    String message = link.getMessage();
    return link instanceof SQLException sqlException && isDeadlockSqlException(sqlException)
        || message != null && message.contains(DEADLOCK_MESSAGE);
  }

  private static boolean isDeadlockSqlException(SQLException sqlException) {
    String sqlState = sqlException.getSQLState();
    int errorCode = sqlException.getErrorCode();
    // MySQL: 1213 deadlock, 1205 lock-wait timeout. Postgres: 40P01 deadlock, 55P03 lock_timeout.
    // Generic: 40001.
    return SERIALIZATION_FAILURE.equals(sqlState)
        || POSTGRES_DEADLOCK.equals(sqlState)
        || POSTGRES_LOCK_NOT_AVAILABLE.equals(sqlState)
        || errorCode == MYSQL_DEADLOCK
        || errorCode == MYSQL_LOCK_WAIT_TIMEOUT;
  }

  /**
   * {@code true} if this statement's own error rolled back the whole transaction: a MySQL deadlock,
   * or a Postgres deadlock or serialization failure. Causes are not followed, because the Postgres
   * driver attaches that rollback as the cause of every later statement it rejects. A MySQL lock
   * wait timeout does not count: it rolls back only its statement, although Connector/J reports it
   * with the same SQLState {@code 40001}.
   */
  public static boolean rollsBackTransaction(SQLException statementError) {
    String sqlState = statementError.getSQLState();
    int errorCode = statementError.getErrorCode();
    boolean rollbackState =
        SERIALIZATION_FAILURE.equals(sqlState) || POSTGRES_DEADLOCK.equals(sqlState);
    return errorCode == MYSQL_DEADLOCK || (rollbackState && errorCode != MYSQL_LOCK_WAIT_TIMEOUT);
  }

  /** {@code true} if this statement's own error is a MySQL lock wait timeout. */
  public static boolean isLockWaitTimeout(SQLException statementError) {
    return statementError.getErrorCode() == MYSQL_LOCK_WAIT_TIMEOUT;
  }
}
