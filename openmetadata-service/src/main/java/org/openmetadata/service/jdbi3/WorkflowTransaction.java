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
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.flowable.common.engine.impl.context.Context;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.extension.HandleSupplier;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.databases.DatasourceConfig;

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

  private static final AtomicLong SAVEPOINT_IDS = new AtomicLong();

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

  /** The connection of the transaction open on this thread, if any. Never opens one. */
  public static Optional<Connection> currentConnection() {
    return openHandle().map(Handle::getConnection);
  }

  /**
   * Joins the open transaction for a repository write nested in it: in a savepoint while a workflow
   * engine command runs on this thread, as Spring's NESTED does, because a step there catches its
   * own failure to take its failure path. Other nested writes join plainly: their failure fails the
   * whole unit, and a savepoint each would cost a bulk operation one Postgres subtransaction per
   * write.
   */
  static <R> R joinNested(final Supplier<R> work) {
    return Context.getCommandContext() != null ? inSavepoint(work) : work.get();
  }

  /**
   * Runs {@code work} in a savepoint of the open transaction. When it fails, its writes are undone
   * and the transaction stays usable (Postgres aborts it otherwise), so a caller that handles the
   * failure commits none of them. A failure that rolled back the whole transaction (a MySQL
   * deadlock) leaves no savepoint, and the outermost boundary still fails the attempt.
   */
  private static <R> R inSavepoint(final Supplier<R> work) {
    return Entity.getJdbi()
        .inTransaction(
            handle -> {
              final String savepoint = "om_nested_" + SAVEPOINT_IDS.incrementAndGet();
              handle.savepoint(savepoint);
              final R result;
              try {
                result = work.get();
              } catch (RuntimeException failure) {
                rollBackToSavepoint(handle, savepoint, failure);
                throw failure;
              }
              handle.releaseSavepoint(savepoint);
              return result;
            });
  }

  private static void rollBackToSavepoint(
      final Handle handle, final String savepoint, final RuntimeException failure) {
    try {
      handle.rollbackToSavepoint(savepoint);
      // The database keeps a savepoint it rolled back to, but Jdbi forgets it: release it by name,
      // or each caught failure nests the next savepoint one level deeper.
      handle.execute("RELEASE SAVEPOINT " + savepoint);
    } catch (RuntimeException gone) {
      failure.addSuppressed(gone);
    }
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
