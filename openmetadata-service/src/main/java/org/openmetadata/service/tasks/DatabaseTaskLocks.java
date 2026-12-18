package org.openmetadata.service.tasks;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;

/**
 * Task locks held as database advisory locks: MySQL named locks or PostgreSQL session advisory
 * locks. A lock belongs to the database session that took it, so each held lock keeps its own
 * connection until it is released, and the database frees it if that connection or its server
 * dies.
 */
@Slf4j
public final class DatabaseTaskLocks implements TaskLocks {
  // MySQL lock names are capped at 64 characters; this prefix and a UUID take 55.
  private static final String MYSQL_LOCK_PREFIX = "om_task_resolution_";
  private static final String POSTGRES_LOCK_NOT_AVAILABLE = "55P03";
  private static final long NANOS_PER_SECOND = 1_000_000_000L;
  private static final long NANOS_PER_MILLI = 1_000_000L;

  private final Jdbi jdbi;
  private final boolean mysql;

  public DatabaseTaskLocks(final Jdbi jdbi, final boolean mysql) {
    this.jdbi = jdbi;
    this.mysql = mysql;
  }

  @Override
  public Optional<Held> acquire(final UUID taskId, final Duration wait) {
    return acquireAll(List.of(taskId), wait);
  }

  /** Takes every lock on one database session, so holding many tasks costs one connection. */
  @Override
  public Optional<Held> acquireAll(final List<UUID> taskIds, final Duration wait) {
    final Handle handle = jdbi.open();
    final List<UUID> taken = new ArrayList<>();
    boolean acquired = false;
    try {
      acquired = acquireEach(handle, taskIds, System.nanoTime() + wait.toNanos(), taken);
    } finally {
      if (!acquired) {
        release(handle, taken);
      }
    }
    return acquired ? Optional.of(() -> release(handle, taken)) : Optional.empty();
  }

  private boolean acquireEach(
      final Handle handle, final List<UUID> taskIds, final long deadline, final List<UUID> taken) {
    boolean acquired = true;
    for (final UUID taskId : taskIds) {
      if (acquired) {
        final Duration wait = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
        acquired =
            mysql ? acquireOnMySql(handle, taskId, wait) : acquireOnPostgres(handle, taskId, wait);
      }
      if (acquired) {
        taken.add(taskId);
      }
    }
    return acquired;
  }

  private static boolean acquireOnMySql(
      final Handle handle, final UUID taskId, final Duration wait) {
    return handle
            .createQuery("SELECT COALESCE(GET_LOCK(:name, :seconds), 0)")
            .bind("name", mySqlLockName(taskId))
            .bind("seconds", wholeSecondsRoundedUp(wait))
            .mapTo(Integer.class)
            .one()
        == 1;
  }

  private static boolean acquireOnPostgres(
      final Handle handle, final UUID taskId, final Duration wait) {
    return wait.isZero()
        ? tryOnPostgres(handle, postgresLockKey(taskId))
        : waitOnPostgres(handle, postgresLockKey(taskId), wait);
  }

  private static boolean tryOnPostgres(final Handle handle, final long key) {
    return handle
        .createQuery("SELECT pg_try_advisory_lock(:key)")
        .bind("key", key)
        .mapTo(Boolean.class)
        .one();
  }

  // A session advisory lock outlives the transaction it was taken in; the transaction only scopes
  // the lock_timeout that bounds the wait.
  private static boolean waitOnPostgres(final Handle handle, final long key, final Duration wait) {
    boolean acquired;
    try {
      handle.useTransaction(
          transaction -> {
            transaction
                .createQuery("SELECT set_config('lock_timeout', :timeout, true)")
                .bind("timeout", "%dms".formatted(wholeMillisRoundedUp(wait)))
                .mapTo(String.class)
                .one();
            transaction
                .createQuery("SELECT 1 FROM (SELECT pg_advisory_lock(:key)) AS taken")
                .bind("key", key)
                .mapTo(Integer.class)
                .one();
          });
      acquired = true;
    } catch (UnableToExecuteStatementException e) {
      if (!isLockTimeout(e)) {
        throw e;
      }
      acquired = false;
    }
    return acquired;
  }

  private static boolean isLockTimeout(final UnableToExecuteStatementException e) {
    // Jdbi wraps the driver's failure; PostgreSQL reports an expired lock_timeout as 55P03.
    return e.getCause() instanceof SQLException sqlException
        && POSTGRES_LOCK_NOT_AVAILABLE.equals(sqlException.getSQLState());
  }

  private void release(final Handle handle, final List<UUID> taskIds) {
    try {
      taskIds.forEach(taskId -> unlock(handle, taskId));
    } catch (RuntimeException e) {
      LOG.error(
          "[DatabaseTaskLocks] Could not release the locks of tasks {}; ending their session",
          taskIds,
          e);
      endSession(handle);
    } finally {
      closeQuietly(handle);
    }
  }

  private void unlock(final Handle handle, final UUID taskId) {
    final boolean released =
        mysql
            ? handle
                    .createQuery("SELECT COALESCE(RELEASE_LOCK(:name), 0)")
                    .bind("name", mySqlLockName(taskId))
                    .mapTo(Integer.class)
                    .one()
                == 1
            : handle
                .createQuery("SELECT pg_advisory_unlock(:key)")
                .bind("key", postgresLockKey(taskId))
                .mapTo(Boolean.class)
                .one();
    if (!released) {
      LOG.warn("[DatabaseTaskLocks] The lock of task {} was no longer held to release", taskId);
    }
  }

  // Back in the pool, a session whose unlock failed would keep its locks until the pool retired it.
  // Closing the physical connection ends the session, which frees them, and the pool then evicts
  // it.
  private static void endSession(final Handle handle) {
    try {
      handle.getConnection().unwrap(Connection.class).close();
    } catch (SQLException e) {
      LOG.error("[DatabaseTaskLocks] Could not end the session holding task locks", e);
    }
  }

  private static void closeQuietly(final Handle handle) {
    try {
      handle.close();
    } catch (RuntimeException e) {
      LOG.warn("[DatabaseTaskLocks] Could not return the task lock session to the pool", e);
    }
  }

  private static String mySqlLockName(final UUID taskId) {
    return "%s%s".formatted(MYSQL_LOCK_PREFIX, taskId);
  }

  // GET_LOCK takes whole seconds; rounding down would turn a wait under one second into none.
  static long wholeSecondsRoundedUp(final Duration wait) {
    return (wait.toNanos() + NANOS_PER_SECOND - 1) / NANOS_PER_SECOND;
  }

  // A lock_timeout of 0 disables the timeout, so a wait under one millisecond must not round to it.
  static long wholeMillisRoundedUp(final Duration wait) {
    return (wait.toNanos() + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI;
  }

  private static long postgresLockKey(final UUID taskId) {
    return taskId.getMostSignificantBits() ^ taskId.getLeastSignificantBits();
  }
}
