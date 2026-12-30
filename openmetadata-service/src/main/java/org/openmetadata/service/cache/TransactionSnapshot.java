package org.openmetadata.service.cache;

import java.util.concurrent.atomic.AtomicLong;

/** Orders cache invalidations against the earliest snapshot a Jdbi transaction can read. */
public final class TransactionSnapshot implements AutoCloseable {
  private static final AtomicLong CLOCK = new AtomicLong();
  private static final ThreadLocal<Long> START = new ThreadLocal<>();
  private final boolean outermost;

  private TransactionSnapshot() {
    outermost = START.get() == null;
    if (outermost) {
      START.set(CLOCK.get());
    }
  }

  public static TransactionSnapshot open() {
    return new TransactionSnapshot();
  }

  public static long nextGeneration() {
    return CLOCK.incrementAndGet();
  }

  public static boolean predates(long generation) {
    Long start = START.get();
    return start != null && start < generation;
  }

  @Override
  public void close() {
    if (outermost) {
      START.remove();
    }
  }
}
