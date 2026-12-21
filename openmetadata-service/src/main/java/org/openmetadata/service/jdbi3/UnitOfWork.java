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

import io.micrometer.core.instrument.Metrics;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.transaction.TransactionException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * One unit of work: one database transaction, its deadlock retry, and the effects that run once it
 * commits.
 *
 * <p>{@link #run} opens a unit, or joins the one already open on this thread. It opens the
 * transaction through the on-demand {@link CollectionDAO} root, and Jdbi binds that transaction's
 * handle to the thread, so every DAO call inside the body writes in it. Only the
 * outermost call retries: a deadlock rolls the whole transaction back, so a nested retry would
 * replay a fragment against a transaction the database already discarded. Nesting is reachable: a
 * hard delete cascades into full entity deletes of its own.
 *
 * <p>Search, lineage, cache and other post-commit effects queue on the unit while it is open and run
 * once, on this thread, after it commits ({@link AfterCommitEffects}). They run after the unit has
 * closed, so an effect that writes opens a unit of its own instead of joining a committed one.
 *
 * <p>The unit's connection comes from the pool its thread belongs to ({@link
 * WorkflowConnections}), and that pool's {@link DeadlockRetry.Budget} bounds the unit: its
 * statements wait at most the
 * pool's lock wait for a row (MySQL sets it on each connection the pool opens, Postgres with {@code
 * SET LOCAL} when the unit begins), and its replays stop at the budget's attempts and window.
 */
@Slf4j
public final class UnitOfWork {
  private static final ThreadLocal<UnitOfWork> CURRENT = new ThreadLocal<>();
  private static final Duration SLOW_UNIT = Duration.ofSeconds(5);
  private static final AtomicLong SAVEPOINT_IDS = new AtomicLong();

  private final DeadlockRetry.Budget budget = DeadlockRetry.forCurrentPool();
  private final AfterCommitEffects effects = new AfterCommitEffects();
  private final Set<String> heldRows = new HashSet<>();
  private Handle handle;
  private CollectionDAO dao;
  private Throwable rollbackCause;

  private UnitOfWork() {}

  public static <R> R run(final Supplier<R> body) {
    final UnitOfWork open = CURRENT.get();
    return open == null ? new UnitOfWork().runOutermost(body) : body.get();
  }

  public static void run(final Runnable body) {
    run(
        () -> {
          body.run();
          return null;
        });
  }

  /** The unit open on this thread, if any. Never opens one. */
  public static Optional<UnitOfWork> current() {
    return Optional.ofNullable(CURRENT.get());
  }

  public Handle handle() {
    return handle;
  }

  /** The DAO graph bound to this unit's transaction. */
  public CollectionDAO dao() {
    return dao;
  }

  /**
   * Called by the SQL logger when a statement's error rolled back the whole transaction. A caller
   * that catches that error and carries on would otherwise commit the statements after it alone;
   * the attempt fails instead, with an error the unit replays.
   */
  public static void recordRollback(final SQLException failure) {
    current().ifPresent(unit -> unit.markRollbackOnly(failure));
  }

  /** The attempt fails at commit with {@code cause}, even when the body returns normally. */
  public void markRollbackOnly(final Throwable cause) {
    rollbackCause = cause;
  }

  /** Records {@code row} as locked by this unit's transaction; false when it already was. */
  public boolean hold(final String row) {
    return heldRows.add(row);
  }

  public boolean holds(final String row) {
    return heldRows.contains(row);
  }

  public boolean holdsAny(final Predicate<String> rows) {
    return heldRows.stream().anyMatch(rows);
  }

  /** Runs {@code effect} once this unit commits, never when it rolls back. */
  public void afterCommit(final Runnable effect) {
    PostCommitActionQueue.runOrDefer(effect);
  }

  /**
   * Runs {@code step} in a savepoint, for a caller that catches its failure and carries on. A
   * failure undoes the step's rows and the effects it queued, and the transaction stays usable
   * (Postgres aborts it otherwise). A failure that rolled back the whole transaction (a MySQL
   * deadlock) leaves no savepoint, and the unit still fails the attempt. The rows the step locked
   * count as no longer held: Postgres releases them with the savepoint.
   */
  public <T> T savepoint(final Supplier<T> step) {
    final String name = "om_step_" + SAVEPOINT_IDS.incrementAndGet();
    final AfterCommitEffects.Mark mark = effects.mark();
    final Set<String> heldBefore = Set.copyOf(heldRows);
    handle.savepoint(name);
    final T result;
    try {
      result = step.get();
    } catch (RuntimeException | Error failure) {
      try {
        rollBackRows(name, failure);
      } finally {
        effects.rollbackTo(mark);
        heldRows.retainAll(heldBefore);
      }
      throw failure;
    }
    handle.releaseSavepoint(name);
    return result;
  }

  private void rollBackRows(final String name, final Throwable failure) {
    try {
      handle.rollbackToSavepoint(name);
      // The database keeps a savepoint it rolled back to, but Jdbi forgets it: release it by name,
      // or each caught failure nests the next savepoint one level deeper.
      handle.execute("RELEASE SAVEPOINT " + name);
    } catch (RuntimeException gone) {
      failure.addSuppressed(gone);
    }
  }

  private <R> R runOutermost(final Supplier<R> body) {
    CURRENT.set(this);
    final long started = System.nanoTime();
    boolean committed = false;
    try {
      final R result =
          budget.execute(
              () ->
                  Entity.getCollectionDAO().inTransaction(attemptDao -> attempt(attemptDao, body)));
      committed = true;
      return result;
    } finally {
      CURRENT.remove();
      recordDuration(System.nanoTime() - started);
      effects.finish(committed);
    }
  }

  private <R> R attempt(final CollectionDAO attemptDao, final Supplier<R> body) {
    dao = attemptDao;
    handle = attemptDao.getHandle();
    rollbackCause = null;
    heldRows.clear();
    effects.reopenForAttempt();
    if (DatasourceConfig.getConnectionType() == ConnectionType.POSTGRES) {
      handle.execute("SET LOCAL lock_timeout = '" + budget.lockWait().toMillis() + "ms'");
    }
    final R result = body.get();
    failIfRolledBack();
    return result;
  }

  private void failIfRolledBack() {
    if (rollbackCause != null) {
      throw new TransactionException(
          "The database rolled back this unit of work's transaction, so it was not committed: "
              + rollbackCause.getMessage(),
          rollbackCause);
    }
  }

  private void recordDuration(final long nanos) {
    Metrics.timer("om.unit.duration", "pool", budget.pool()).record(nanos, TimeUnit.NANOSECONDS);
    if (nanos > SLOW_UNIT.toNanos()) {
      LOG.warn(
          "A unit of work on the {} pool stayed open {} ms",
          budget.pool(),
          TimeUnit.NANOSECONDS.toMillis(nanos));
    }
  }
}
