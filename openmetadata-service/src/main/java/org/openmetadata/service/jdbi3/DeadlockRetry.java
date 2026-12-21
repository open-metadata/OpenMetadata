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
import io.micrometer.core.instrument.Metrics;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.WebApplicationException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;

/**
 * Retry wrapper for a self-contained unit of work that can lose a deadlock race on hot rows.
 *
 * <p>The retry scope is the whole enclosing unit of work — a JDBI {@code @Transaction}-annotated
 * method, or a single self-contained Flowable command (e.g. {@code taskService.complete(...)},
 * {@code runtimeService.startProcessInstanceById(...)}). When the database rolls the transaction
 * back on a deadlock it has already released every lock it held, so re-invoking the enclosing
 * operation replays it atomically in a fresh transaction. Do not push this down into
 * {@code CollectionDAO} — retrying one DAO statement outside its original transaction context
 * would leave earlier writes in that txn lost.
 *
 * <p>Backoff: retries are synchronous when invoked via {@link Retry#executeSupplier(Supplier)} —
 * the calling thread waits between attempts according to the configured interval. This matches
 * the existing retry pattern in {@code SearchRetryUtil} so operators see consistent behaviour
 * across subsystems. Exponential base 50 ms × 2^(attempt-1) with 50% jitter — attempt 1 ≈ 25-75
 * ms, attempt 2 ≈ 50-150 ms, attempt 3 ≈ 100-300 ms. The wait is bounded and happens after the
 * transaction has been rolled back, so no database lock is held while the thread backs off.
 *
 * <p>A {@link UnitOfWork} replays within its pool's {@link Budget} instead, and asks {@link
 * #isTransient} what is worth replaying.
 */
@Slf4j
public final class DeadlockRetry {
  /** How long a statement on an API request thread waits for a row lock. */
  public static final int REQUEST_LOCK_WAIT_SECONDS = 5;

  /** API request threads: answer 503 rather than hold a request while the pool drains. */
  public static final Budget REQUEST =
      new Budget(
          "request",
          Duration.ofSeconds(REQUEST_LOCK_WAIT_SECONDS),
          3,
          Duration.ofSeconds(15),
          true);

  /**
   * Engine job, timer and batch helper threads: a failure that outlasts the budget goes back to
   * Flowable, which retries the job and then dead-letters it. The window never ends it first: four
   * attempts of a 10 s lock wait end within it.
   */
  public static final Budget ENGINE =
      new Budget("engine", Duration.ofSeconds(10), 4, Duration.ofMinutes(1), false);

  private static final IntervalFunction BACKOFF =
      IntervalFunction.ofExponentialRandomBackoff(50, 2.0, 0.5);
  private static final RetryConfig CONFIG =
      RetryConfig.custom()
          .maxAttempts(4)
          .intervalFunction(BACKOFF)
          .retryOnException(DeadlockRetry::isDeadlock)
          .build();

  private static final Retry RETRY = Retry.of("db-deadlock", CONFIG);
  private static final int MYSQL_LOCK_WAIT_TIMEOUT = 1205;
  private static final int MYSQL_DEADLOCK = 1213;
  private static final String SERIALIZATION_FAILURE = "40001";
  private static final String POSTGRES_DEADLOCK = "40P01";
  private static final String POSTGRES_LOCK_NOT_AVAILABLE = "55P03";
  private static final String CONNECTION_EXCEPTION_CLASS = "08";
  private static final String POOL_TAG = "pool";
  private static final List<Reason> REASONS =
      List.of(
          new Reason("lock_wait", DeadlockRetry::isLockWaitLink),
          new Reason("deadlock", DeadlockRetry::isDeadlockLink),
          new Reason("connection", DeadlockRetry::isConnectionLossLink),
          new Reason("remote", DeadlockRetry::isRemoteFailureLink));
  private static final String DEADLOCK_MESSAGE = "Deadlock found when trying to get lock";
  private static final int SERVICE_UNAVAILABLE = 503;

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

  /** Execute {@code operation} with deadlock retry. {@code operation} must open its own
   * transaction (a JDBI {@code @Transaction} method, or a self-contained Flowable command that
   * commits on its own) so each retry runs in a fresh, atomic unit of work. Inside an open {@link
   * UnitOfWork} it runs once: the unit's outermost call replays the whole unit instead. */
  public static <T> T execute(Supplier<T> operation) {
    return UnitOfWork.current().isPresent() ? operation.get() : RETRY.executeSupplier(operation);
  }

  /** Run a void {@code operation} with deadlock retry — the {@link Runnable} equivalent of
   * {@link #execute(Supplier)} for a self-contained command with no return value. */
  public static void run(Runnable operation) {
    execute(
        () -> {
          operation.run();
          return null;
        });
  }

  /** The budget of the pool this thread's connections come from. */
  static Budget forCurrentPool() {
    return WorkflowConnections.isOnEnginePool() ? ENGINE : REQUEST;
  }

  /**
   * {@code true} if replaying {@code failure} as a fresh transaction can succeed: a deadlock, a
   * lock wait timeout, a dropped connection, or another system answering 503 or timing out.
   */
  public static boolean isTransient(Throwable failure) {
    return transientReason(failure).isPresent();
  }

  private static Optional<String> transientReason(Throwable failure) {
    return ExceptionUtils.getThrowableList(failure).stream()
        .flatMap(link -> REASONS.stream().filter(reason -> reason.matches().test(link)).limit(1))
        .map(Reason::tag)
        .findFirst();
  }

  // A MySQL lock wait timeout shares SQLState 40001 with a deadlock, so it is matched first.
  private static boolean isLockWaitLink(Throwable link) {
    return link instanceof SQLException sqlException
        && (sqlException.getErrorCode() == MYSQL_LOCK_WAIT_TIMEOUT
            || POSTGRES_LOCK_NOT_AVAILABLE.equals(sqlException.getSQLState()));
  }

  private static boolean isDeadlockLink(Throwable link) {
    String message = link.getMessage();
    return link instanceof SQLException sqlException && isDeadlockSqlException(sqlException)
        || message != null && message.contains(DEADLOCK_MESSAGE);
  }

  private static boolean isConnectionLossLink(Throwable link) {
    return link instanceof SQLException sqlException
        && sqlException.getSQLState() != null
        && sqlException.getSQLState().startsWith(CONNECTION_EXCEPTION_CLASS);
  }

  private static boolean isRemoteFailureLink(Throwable link) {
    return link instanceof SocketTimeoutException
        || link instanceof HttpTimeoutException
        || link instanceof WebApplicationException web
            && web.getResponse() != null
            && web.getResponse().getStatus() == SERVICE_UNAVAILABLE;
  }

  private record Reason(String tag, Predicate<Throwable> matches) {}

  /** {@code true} if {@code throwable} (or any cause in its chain) is a MySQL/Postgres deadlock or
   * lock-wait timeout that is safe to retry as a fresh transaction. */
  public static boolean isDeadlock(Throwable throwable) {
    // Walk every link: JDBI wraps SQLException in UnableToExecuteStatementException, and some
    // drivers wrap the deadlock further with a connection-release or cleanup exception that ends up
    // as the terminal cause.
    return ExceptionUtils.getThrowableList(throwable).stream()
        .anyMatch(DeadlockRetry::isDeadlockLink);
  }

  private static boolean isDeadlockSqlException(SQLException sqlException) {
    String sqlState = sqlException.getSQLState();
    int errorCode = sqlException.getErrorCode();
    // MySQL: 1213 deadlock, 1205 lock-wait timeout. Postgres: 40P01 deadlock. Generic: 40001.
    return SERIALIZATION_FAILURE.equals(sqlState)
        || POSTGRES_DEADLOCK.equals(sqlState)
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

  /**
   * One pool's limits: how long a statement waits for a row lock, and how many attempts a unit on
   * the pool gets within how long a window. On a pool that {@code answersBusy}, a transient failure
   * that outlasts them answers 503 with Retry-After, so the client retries instead of a request
   * thread waiting on; elsewhere it is rethrown.
   */
  public record Budget(
      String pool, Duration lockWait, int attempts, Duration window, boolean answersBusy) {

    /** Runs {@code attempt}, and again after a transient failure while the budget lasts. */
    public <T> T execute(final Supplier<T> attempt) {
      final long deadline = System.nanoTime() + window.toNanos();
      int number = 0;
      while (true) {
        number++;
        try {
          return attempt.get();
        } catch (RuntimeException failure) {
          backOffOrThrow(failure, number, deadline);
        }
      }
    }

    private void backOffOrThrow(
        final RuntimeException failure, final int number, final long deadline) {
      final String reason = transientReason(failure).orElseThrow(() -> failure);
      if (number >= attempts || System.nanoTime() >= deadline) {
        Metrics.counter("om.unit.exhausted", POOL_TAG, pool).increment();
        throw answersBusy
            ? new ServiceUnavailableException(
                "The database is busy; retry the request", lockWait.toSeconds(), failure)
            : failure;
      }
      Metrics.counter("om.unit.retries", POOL_TAG, pool, "reason", reason).increment();
      final long waitMillis = BACKOFF.apply(number);
      LOG.warn(
          "Replaying a unit of work on the {} pool after a {} (attempt {}, waiting {} ms)",
          pool,
          reason,
          number,
          waitMillis);
      sleep(waitMillis, failure);
    }

    private static void sleep(final long millis, final RuntimeException failure) {
      try {
        Thread.sleep(millis);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        failure.addSuppressed(interrupted);
        throw failure;
      }
    }
  }
}
