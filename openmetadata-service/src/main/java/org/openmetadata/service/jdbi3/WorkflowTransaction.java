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

import java.sql.Connection;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.extension.HandleSupplier;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.util.AsyncService;

/**
 * The OpenMetadata transaction a workflow engine command and every write it causes commit in
 * (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction).
 *
 * <p>A transaction this opens runs at READ COMMITTED: Flowable's inserts deadlock under MySQL's
 * REPEATABLE READ gap locks, and a node polling for another server's progress must see its commits.
 * Its row-lock waits are bounded by {@link #LOCK_WAIT}, and the whole unit is retried on a
 * deadlock or a lock wait timeout.
 */
public final class WorkflowTransaction {
  /** Well above a resolution's own work; below MySQL's 50 s default, and Postgres has none. */
  public static final Duration LOCK_WAIT = Duration.ofSeconds(10);

  private static final String MYSQL_SESSION_LOCK_WAIT_SQL =
      "SELECT @@SESSION.innodb_lock_wait_timeout";
  private static final String MYSQL_SET_LOCK_WAIT_SQL = "SET SESSION innodb_lock_wait_timeout = %d";
  private static final String POSTGRES_SET_LOCK_TIMEOUT_SQL = "SET LOCAL lock_timeout = '%dms'";

  private WorkflowTransaction() {}

  /**
   * Runs {@code work} in the transaction open on this thread, or in a new one that commits when
   * {@code work} returns. Post-commit actions queued inside run after that commit.
   */
  public static <R> R run(final Supplier<R> work) {
    final EntityRepository<?> boundary = Entity.getEntityRepository(Entity.TASK);
    return openHandle().isPresent()
        ? boundary.executeInTransaction(work)
        : boundary.executeInTransaction(
            TransactionIsolationLevel.READ_COMMITTED, () -> withBoundedLockWait(work));
  }

  /**
   * Runs {@code work} on another thread, outside the transaction open on this one, and waits for it
   * to commit: for a write another server must see while this transaction is still open, such as
   * the queued status of an ingestion run its worker reports on. It must not need a row this
   * transaction holds.
   */
  public static void commitApart(final Runnable work) {
    CompletableFuture.runAsync(work, AsyncService.getInstance().getExecutorService()).join();
  }

  /** The connection of the transaction open on this thread, if any. Never opens one. */
  public static Optional<Connection> currentConnection() {
    return openHandle().map(Handle::getConnection);
  }

  private static Optional<Handle> openHandle() {
    return Optional.ofNullable(Entity.getJdbi().getHandleScope().get())
        .map(HandleSupplier::getHandle)
        .filter(Handle::isInTransaction);
  }

  private static <R> R withBoundedLockWait(final Supplier<R> work) {
    final Handle handle = openHandle().orElseThrow();
    return switch (DatasourceConfig.getConnectionType()) {
      case MYSQL -> withMySqlLockWait(handle, work);
      case POSTGRES -> {
        handle.execute(POSTGRES_SET_LOCK_TIMEOUT_SQL.formatted(LOCK_WAIT.toMillis()));
        yield work.get();
      }
      case null -> work.get();
    };
  }

  /** MySQL has no transaction-scoped lock wait: set the session's, and put it back before release. */
  private static <R> R withMySqlLockWait(final Handle handle, final Supplier<R> work) {
    final long sessionSeconds =
        handle.createQuery(MYSQL_SESSION_LOCK_WAIT_SQL).mapTo(Long.class).one();
    handle.execute(MYSQL_SET_LOCK_WAIT_SQL.formatted(LOCK_WAIT.toSeconds()));
    final R result;
    try {
      result = work.get();
    } catch (RuntimeException failure) {
      restoreLockWait(handle, sessionSeconds, failure);
      throw failure;
    }
    handle.execute(MYSQL_SET_LOCK_WAIT_SQL.formatted(sessionSeconds));
    return result;
  }

  private static void restoreLockWait(
      final Handle handle, final long sessionSeconds, final RuntimeException failure) {
    try {
      handle.execute(MYSQL_SET_LOCK_WAIT_SQL.formatted(sessionSeconds));
    } catch (RuntimeException restoreFailure) {
      failure.addSuppressed(restoreFailure);
    }
  }
}
