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

import java.sql.SQLException;
import java.util.Optional;
import java.util.function.Supplier;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.transaction.TransactionException;
import org.openmetadata.service.Entity;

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
 */
public final class UnitOfWork {
  private static final ThreadLocal<UnitOfWork> CURRENT = new ThreadLocal<>();

  private final AfterCommitEffects effects = new AfterCommitEffects();
  private Handle handle;
  private CollectionDAO dao;
  private SQLException rollback;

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
   * the attempt fails instead, with an error {@link DeadlockRetry} replays.
   */
  public static void recordRollback(final SQLException failure) {
    final UnitOfWork open = CURRENT.get();
    if (open != null) {
      open.rollback = failure;
    }
  }

  private <R> R runOutermost(final Supplier<R> body) {
    CURRENT.set(this);
    boolean committed = false;
    try {
      final R result =
          DeadlockRetry.execute(
              () ->
                  Entity.getCollectionDAO().inTransaction(attemptDao -> attempt(attemptDao, body)));
      committed = true;
      return result;
    } finally {
      CURRENT.remove();
      effects.finish(committed);
    }
  }

  private <R> R attempt(final CollectionDAO attemptDao, final Supplier<R> body) {
    dao = attemptDao;
    handle = attemptDao.getHandle();
    rollback = null;
    effects.reopenForAttempt();
    final R result = body.get();
    failIfRolledBack();
    return result;
  }

  private void failIfRolledBack() {
    if (rollback != null) {
      throw new TransactionException(
          "The database rolled back this unit of work's transaction, so it was not committed: "
              + rollback.getMessage(),
          rollback);
    }
  }
}
