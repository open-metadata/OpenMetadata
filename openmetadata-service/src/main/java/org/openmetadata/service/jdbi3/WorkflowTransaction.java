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
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.openmetadata.service.rdf.RdfTagUpdater;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.LineageUtil;
import org.openmetadata.service.util.PostCommitActionQueue;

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

  private static final String MYSQL_SET_LOCK_WAIT_SQL = "SET SESSION innodb_lock_wait_timeout = %d";
  private static final String MYSQL_RESET_LOCK_WAIT_SQL =
      "SET SESSION innodb_lock_wait_timeout = DEFAULT";
  private static final String POSTGRES_SET_LOCK_TIMEOUT_SQL = "SET LOCAL lock_timeout = '%dms'";

  private static final AtomicLong SAVEPOINT_IDS = new AtomicLong();

  private WorkflowTransaction() {}

  /**
   * Runs {@code work} in the transaction open on this thread, or in a new one that commits when
   * {@code work} returns. Post-commit actions queued inside run after that commit.
   */
  public static <R> R run(final Supplier<R> work) {
    return DeadlockRetry.inOpenTransaction()
        ? EntityRepository.inTransaction(TransactionIsolationLevel.UNKNOWN, work)
        : EntityRepository.inTransaction(
            TransactionIsolationLevel.READ_COMMITTED, () -> withBoundedLockWait(work));
  }

  /** The connection of the transaction open on this thread, if any. Never opens one. */
  public static Optional<Connection> currentConnection() {
    return DeadlockRetry.openTransaction().map(Handle::getConnection);
  }

  /**
   * Runs {@code work} in a savepoint of the open transaction, for a caller that catches its failure
   * and carries on: a workflow step that takes its failure path, or one entity of a batch. When it
   * fails, its writes are undone and the transaction stays usable (Postgres aborts it otherwise),
   * so the caller commits none of them. A failure that rolled back the whole transaction (a MySQL
   * deadlock) leaves no savepoint, and the outermost boundary still fails the attempt. Outside a
   * transaction {@code work} runs as it is.
   */
  public static <R> R inSavepoint(final Supplier<R> work) {
    // Not map().orElseGet(): a step returns null, which would run it a second time.
    final Optional<Handle> handle = DeadlockRetry.openTransaction();
    return handle.isPresent() ? inSavepoint(handle.get(), work) : work.get();
  }

  private static <R> R inSavepoint(final Handle handle, final Supplier<R> work) {
    final String savepoint = "om_step_" + SAVEPOINT_IDS.incrementAndGet();
    final DeferredWork deferred = DeferredWork.mark();
    handle.savepoint(savepoint);
    final R result;
    try {
      result = work.get();
    } catch (RuntimeException failure) {
      rollBackToSavepoint(handle, savepoint, failure);
      deferred.discardSinceMark();
      throw failure;
    }
    handle.releaseSavepoint(savepoint);
    return result;
  }

  // What a step queued to run at commit goes with its rolled back writes: a failed step's approval
  // close or search write must not run when the transaction around it commits.
  private record DeferredWork(int actions, int searchWrites, int lineageWrites, int rdfWrites) {
    static DeferredWork mark() {
      return new DeferredWork(
          PostCommitActionQueue.checkpoint(),
          SearchRepository.searchWriteCheckpoint(),
          LineageUtil.checkpoint(),
          RdfTagUpdater.checkpoint());
    }

    void discardSinceMark() {
      PostCommitActionQueue.rollbackToCheckpoint(actions);
      SearchRepository.rollbackSearchWriteToCheckpoint(searchWrites);
      LineageUtil.rollbackToCheckpoint(lineageWrites);
      RdfTagUpdater.rollbackToCheckpoint(rdfWrites);
    }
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

  private static <R> R withBoundedLockWait(final Supplier<R> work) {
    final Handle handle = DeadlockRetry.openTransaction().orElseThrow();
    return switch (DatasourceConfig.getConnectionType()) {
      case MYSQL -> withMySqlLockWait(handle, work);
      case POSTGRES -> {
        handle.execute(POSTGRES_SET_LOCK_TIMEOUT_SQL.formatted(LOCK_WAIT.toMillis()));
        yield work.get();
      }
      case null -> work.get();
    };
  }

  /** MySQL has no transaction-scoped lock wait: set the session's, and reset it before release. */
  private static <R> R withMySqlLockWait(final Handle handle, final Supplier<R> work) {
    handle.execute(MYSQL_SET_LOCK_WAIT_SQL.formatted(LOCK_WAIT.toSeconds()));
    final R result;
    try {
      result = work.get();
    } catch (RuntimeException failure) {
      resetLockWait(handle, failure);
      throw failure;
    }
    handle.execute(MYSQL_RESET_LOCK_WAIT_SQL);
    return result;
  }

  private static void resetLockWait(final Handle handle, final RuntimeException failure) {
    try {
      handle.execute(MYSQL_RESET_LOCK_WAIT_SQL);
    } catch (RuntimeException resetFailure) {
      failure.addSuppressed(resetFailure);
    }
  }
}
