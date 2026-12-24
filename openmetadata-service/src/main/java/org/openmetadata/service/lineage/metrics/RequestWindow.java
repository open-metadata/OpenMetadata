package org.openmetadata.service.lineage.metrics;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/** How many requests ran, failed and were slow in each of the last few minutes. */
final class RequestWindow {
  /** Requests of a span of minutes. */
  record Totals(long requests, long failed, long slow) {
    static final Totals NONE = new Totals(0, 0, 0);

    Totals plus(final Totals other) {
      return new Totals(requests + other.requests, failed + other.failed, slow + other.slow);
    }
  }

  private final LongSupplier clock;
  private final ReentrantLock lock = new ReentrantLock();
  private final long[] minuteOf;
  private final Totals[] totals;

  RequestWindow(final LongSupplier clock, final int minutes) {
    this.clock = clock;
    this.minuteOf = new long[minutes];
    this.totals = new Totals[minutes];
  }

  void record(final boolean failed, final boolean slow) {
    record(new Totals(1, failed ? 1 : 0, slow ? 1 : 0));
  }

  void record(final Totals requests) {
    lock.lock();
    try {
      add(requests);
    } finally {
      lock.unlock();
    }
  }

  /** Every minute this window keeps. */
  Totals all() {
    return last(totals.length);
  }

  /** The current minute and those before it, {@code minutes} in all. */
  Totals last(final int minutes) {
    lock.lock();
    try {
      return sumSince(currentMinute() - minutes + 1);
    } finally {
      lock.unlock();
    }
  }

  private void add(final Totals requests) {
    final long minute = currentMinute();
    final int slot = (int) (minute % totals.length);
    final Totals before = minuteOf[slot] == minute ? totals[slot] : Totals.NONE;
    minuteOf[slot] = minute;
    totals[slot] = before.plus(requests);
  }

  private Totals sumSince(final long oldest) {
    Totals sum = Totals.NONE;
    for (int slot = 0; slot < totals.length; slot++) {
      if (totals[slot] != null && minuteOf[slot] >= oldest) {
        sum = sum.plus(totals[slot]);
      }
    }
    return sum;
  }

  private long currentMinute() {
    return TimeUnit.MILLISECONDS.toMinutes(clock.getAsLong());
  }
}
