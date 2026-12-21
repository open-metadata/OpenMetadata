package org.openmetadata.it.util;

import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Jdbi;

/**
 * Counts the commits and rollbacks issued on the calling thread via a thread-safe multiplexed
 * transaction handler, so a test can assert that a write is one transaction rather than several.
 *
 * <p>Counting commits is the only way to catch a write path that produces the right rows through
 * two autocommits: the final state is identical, but a failure between them leaves it torn.
 */
public final class TransactionCounter implements AutoCloseable {
  private final JdbiTransactionHandlerRegistry.Registration registration;
  private final Thread owner = Thread.currentThread();
  private final AtomicInteger commits = new AtomicInteger();
  private final AtomicInteger rollbacks = new AtomicInteger();

  public TransactionCounter(final Jdbi jdbi) {
    this.registration =
        JdbiTransactionHandlerRegistry.register(
            jdbi,
            new JdbiTransactionHandlerRegistry.TransactionListener() {
              @Override
              public void onCommit() {
                recordCommit();
              }

              @Override
              public void onRollback() {
                recordRollback();
              }
            });
  }

  /**
   * Counts a commit if it happened on the installing thread. Separated from the handler callback so
   * the thread scoping can be exercised without a database connection.
   */
  void recordCommit() {
    if (Thread.currentThread() == owner) {
      commits.incrementAndGet();
    }
  }

  /** @see #recordCommit() */
  void recordRollback() {
    if (Thread.currentThread() == owner) {
      rollbacks.incrementAndGet();
    }
  }

  public int commits() {
    return commits.get();
  }

  public int rollbacks() {
    return rollbacks.get();
  }

  @Override
  public void close() {
    registration.close();
  }
}
