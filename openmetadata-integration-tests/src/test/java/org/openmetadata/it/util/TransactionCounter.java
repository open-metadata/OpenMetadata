package org.openmetadata.it.util;

import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Jdbi;

/**
 * Counts the commits and rollbacks issued on the calling thread, so a test can assert that a write
 * is one transaction rather than several.
 *
 * <p>Counting commits is the only way to catch a write path that produces the right rows through
 * two autocommits: the final state is identical, but a failure between them leaves it torn.
 *
 * <p>It joins {@link JdbiDecoratorStack}, so counters of concurrent tests never drop one another,
 * and the calling-thread scope keeps their transactions out of the count.
 */
public final class TransactionCounter
    implements JdbiDecoratorStack.TransactionListener, AutoCloseable {
  private final Thread owner = Thread.currentThread();
  private final AtomicInteger commits = new AtomicInteger();
  private final AtomicInteger rollbacks = new AtomicInteger();
  private final JdbiDecoratorStack.Registration registration;

  public TransactionCounter(final Jdbi jdbi) {
    this.registration = JdbiDecoratorStack.addTransactionListener(jdbi, this);
  }

  @Override
  public void committed() {
    recordCommit();
  }

  @Override
  public void rolledBack() {
    recordRollback();
  }

  /**
   * Counts a commit if it happened on the installing thread. Separated from {@link #committed} so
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
