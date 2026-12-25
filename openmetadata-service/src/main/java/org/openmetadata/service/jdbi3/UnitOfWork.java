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
import java.sql.SQLTransactionRollbackException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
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
 *
 * <p>The unit alone decides what a failure means, whatever the code in between caught or renamed,
 * because the SQL logger reports the database's refusals to it:
 *
 * <ul>
 *   <li>The database undid the whole transaction (a deadlock, a lost connection): it replays.
 *   <li>A lock wait timed out, which undoes one statement: it replays if the step or the unit then
 *       fails with any error, and commits if the code recovered.
 *   <li>The connection was lost during the commit: it fails without a replay, since the commit may
 *       have applied.
 *   <li>Anything else, another system's failure included: inside a savepoint only that part is
 *       undone; otherwise the unit fails.
 * </ul>
 */
@Slf4j
public final class UnitOfWork {
  private static final ThreadLocal<UnitOfWork> CURRENT = new ThreadLocal<>();

  /** Calls to another system made by a unit that holds workflow locks; none are expected. */
  public static final String OUTSIDE_CALLS_UNDER_LOCK = "om.unit.outside.calls.under.lock";

  private static final Duration SLOW_UNIT = Duration.ofSeconds(5);
  private static final AtomicLong SAVEPOINT_IDS = new AtomicLong();

  private final DeadlockRetry.Budget budget = DeadlockRetry.forCurrentPool();
  private final AfterCommitEffects effects = new AfterCommitEffects();
  private final Set<String> heldRows = new HashSet<>();
  private Handle handle;
  private CollectionDAO dao;
  private final List<Runnable> undos = new ArrayList<>();
  private final List<String> changeEvents = new ArrayList<>();
  private Throwable rollbackCause;
  private Throwable lockWait;
  private boolean bodyFinished;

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

  /**
   * Called by the SQL logger when a statement gave up waiting for a row. Only that statement was
   * undone, so the unit replays only if what waited fails.
   */
  public static void recordLockWait(final SQLException failure) {
    current().ifPresent(unit -> unit.lockWait = failure);
  }

  /**
   * The attempt fails at commit with {@code cause}, even when the body returns normally. The first
   * refusal of the database stays: what fails after it is only its consequence.
   */
  public void markRollbackOnly(final Throwable cause) {
    if (!DeadlockRetry.isTransient(rollbackCause)) {
      rollbackCause = cause;
    }
  }

  /**
   * Runs {@code undo} if a savepoint open now is rolled back, for state a step keeps outside the
   * unit. It does not run when the whole unit fails.
   */
  public void onUndo(final Runnable undo) {
    undos.add(undo);
  }

  /**
   * Told of each call to another system just before it is made. While a unit holds a workflow lock,
   * every step, edit approval and delete on that entity waits for the call too, so it is counted and
   * logged with its caller; the call itself goes on.
   */
  public static void noteOutsideCall(final String call) {
    current()
        .filter(unit -> !unit.heldRows.isEmpty())
        .ifPresent(
            unit -> {
              Metrics.counter(OUTSIDE_CALLS_UNDER_LOCK, "call", call).increment();
              LOG.warn(
                  "'{}' calls another system while its unit of work holds the locks of {}",
                  call,
                  unit.heldRows,
                  new IllegalStateException("The caller"));
            });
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

  /**
   * Writes these change events, already masked, as this unit's last statements before it commits. A
   * change event takes a number the database does not give back, and every consumer waits {@code
   * AbstractEventConsumer.GAP_RESOLVE_TIMEOUT_MS} at a missing one, so an attempt that fails must
   * not have taken any.
   */
  void writeEventsLast(final List<String> maskedEvents) {
    changeEvents.addAll(maskedEvents);
  }

  /** Runs {@code effect} once this unit commits, never when it rolls back. */
  public void afterCommit(final Runnable effect) {
    PostCommitActionQueue.runOrDefer(effect);
  }

  /**
   * Runs {@code step} in a savepoint, for a caller that catches its failure and carries on. A
   * failure undoes the step's rows and the effects it queued, and the transaction stays usable
   * (Postgres aborts it otherwise). A failure that rolled back the whole transaction (a MySQL
   * deadlock) leaves no savepoint, and the unit still fails the attempt; so does a step that failed
   * after a lock wait timed out in it. The rows the step locked count as no longer held: Postgres
   * releases them with the savepoint.
   */
  public <T> T savepoint(final Supplier<T> step) {
    return inSavepoint(step, false);
  }

  /**
   * Runs {@code work} the caller can do without: it catches the failure this rethrows and carries
   * on. Like {@link #savepoint}, but a lock wait that timed out only loses this work, too. Outside
   * a unit it just runs.
   */
  public static <T> T contained(final Supplier<T> work) {
    final UnitOfWork open = CURRENT.get();
    return open == null ? work.get() : open.inSavepoint(work, true);
  }

  public static void contained(final Runnable work) {
    contained(
        () -> {
          work.run();
          return null;
        });
  }

  /**
   * Runs {@code work} that must not be lost, for a caller that reports its failure and carries on.
   * {@link #savepoint} for a caller that may have no unit open: a lock wait that timed out replays
   * the unit, where {@link #contained} would lose the work.
   */
  public static <T> T isolated(final Supplier<T> work) {
    final UnitOfWork open = CURRENT.get();
    return open == null ? work.get() : open.inSavepoint(work, false);
  }

  public static void isolated(final Runnable work) {
    isolated(
        () -> {
          work.run();
          return null;
        });
  }

  private <T> T inSavepoint(final Supplier<T> step, final boolean dispensable) {
    final String name = "om_step_" + SAVEPOINT_IDS.incrementAndGet();
    final AfterCommitEffects.Mark mark = effects.mark();
    final Set<String> heldBefore = Set.copyOf(heldRows);
    final int undosBefore = undos.size();
    final int eventsBefore = changeEvents.size();
    final Throwable causeBefore = rollbackCause;
    final Throwable lockWaitBefore = lockWait;
    lockWait = null;
    handle.savepoint(name);
    final T result;
    try {
      result = step.get();
    } catch (RuntimeException | Error failure) {
      final Throwable refusal = refusalBehind(failure, dispensable);
      rollbackCause = causeBefore;
      lockWait = lockWaitBefore;
      if (refusal != null) {
        markRollbackOnly(refusal);
      }
      try {
        rollBackRows(name, failure);
      } finally {
        effects.rollbackTo(mark);
        heldRows.retainAll(heldBefore);
        changeEvents.subList(eventsBefore, changeEvents.size()).clear();
        while (undos.size() > undosBefore) {
          undos.removeLast().run();
        }
      }
      throw failure;
    }
    handle.releaseSavepoint(name);
    if (lockWait == null) {
      lockWait = lockWaitBefore;
    }
    return result;
  }

  /** The database's refusal {@code failure} comes from that takes a replay of the unit, or null. */
  private Throwable refusalBehind(final Throwable failure, final boolean dispensable) {
    return Stream.of(
            Optional.ofNullable(rollbackCause), Optional.of(failure), Optional.ofNullable(lockWait))
        .flatMap(Optional::stream)
        .filter(dispensable ? DeadlockRetry::undidTransaction : DeadlockRetry::isTransient)
        .findFirst()
        .orElse(null);
  }

  private void rollBackRows(final String name, final Throwable failure) {
    try {
      handle.rollbackToSavepoint(name);
      // The database keeps a savepoint it rolled back to, but Jdbi forgets it: release it by name,
      // or each caught failure nests the next savepoint one level deeper.
      handle.execute("RELEASE SAVEPOINT " + name);
    } catch (RuntimeException gone) {
      failure.addSuppressed(gone);
      // No savepoint means no transaction: MySQL would commit the statements that follow alone.
      markRollbackOnly(
          new SQLTransactionRollbackException(
              "The transaction ended before its savepoint: " + gone.getMessage(),
              DeadlockRetry.SERIALIZATION_FAILURE,
              gone));
    }
  }

  private <R> R runOutermost(final Supplier<R> body) {
    CURRENT.set(this);
    final long started = System.nanoTime();
    boolean committed = false;
    try {
      final R result = budget.execute(() -> commitOnce(body));
      committed = true;
      return result;
    } finally {
      CURRENT.remove();
      recordDuration(System.nanoTime() - started);
      effects.finish(committed);
    }
  }

  // The lost connection is only suppressed: as the cause it would read as a failure to replay.
  private <R> R commitOnce(final Supplier<R> body) {
    bodyFinished = false;
    try {
      return Entity.getCollectionDAO().inTransaction(attemptDao -> attempt(attemptDao, body));
    } catch (RuntimeException failure) {
      if (bodyFinished && DeadlockRetry.isConnectionLoss(failure)) {
        final TransactionException unknown =
            new TransactionException(
                "The connection was lost during the commit, so this unit of work may be saved");
        unknown.addSuppressed(failure);
        throw unknown;
      }
      throw failure;
    }
  }

  private <R> R attempt(final CollectionDAO attemptDao, final Supplier<R> body) {
    dao = attemptDao;
    handle = attemptDao.getHandle();
    rollbackCause = null;
    lockWait = null;
    heldRows.clear();
    undos.clear();
    changeEvents.clear();
    effects.reopenForAttempt();
    if (DatasourceConfig.getConnectionType() == ConnectionType.POSTGRES) {
      handle.execute("SET LOCAL lock_timeout = '" + budget.lockWait().toMillis() + "ms'");
    }
    final R result = runBody(body);
    if (rollbackCause != null) {
      throw rolledBack(rollbackCause);
    }
    if (!changeEvents.isEmpty()) {
      dao.changeEventDAO().insertMaskedRows(changeEvents);
    }
    bodyFinished = true;
    return result;
  }

  private <R> R runBody(final Supplier<R> body) {
    try {
      return body.get();
    } catch (RuntimeException failure) {
      final Throwable refusal = refusalBehind(failure, false);
      if (refusal == null || DeadlockRetry.isTransient(failure)) {
        throw failure;
      }
      final TransactionException replayed = rolledBack(refusal);
      replayed.addSuppressed(failure);
      throw replayed;
    }
  }

  private static TransactionException rolledBack(final Throwable cause) {
    return new TransactionException(
        "The database rolled back this unit of work's transaction, so it was not committed: "
            + cause.getMessage(),
        cause);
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
