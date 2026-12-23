package org.openmetadata.service.lineage.metrics;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** How many requests ran, failed and were slow in each of the last few minutes. */
final class RequestWindow {
  static final int MINUTES = 10;

  /** Requests of a span of minutes. */
  record Totals(long requests, long failed, long slow) {
    static final Totals NONE = new Totals(0, 0, 0);

    Totals plus(final Totals other) {
      return new Totals(requests + other.requests, failed + other.failed, slow + other.slow);
    }
  }

  private final LongSupplier clock;
  private final long[] minuteOf = new long[MINUTES];
  private final Totals[] totals = new Totals[MINUTES];

  RequestWindow(final LongSupplier clock) {
    this.clock = clock;
  }

  synchronized void record(final boolean failed, final boolean slow) {
    final long minute = currentMinute();
    final int slot = (int) (minute % MINUTES);
    final Totals before = minuteOf[slot] == minute ? totals[slot] : Totals.NONE;
    minuteOf[slot] = minute;
    totals[slot] = before.plus(new Totals(1, failed ? 1 : 0, slow ? 1 : 0));
  }

  /** The current minute and those before it, {@code minutes} in all. */
  synchronized Totals last(final int minutes) {
    final long oldest = currentMinute() - minutes + 1;
    Totals sum = Totals.NONE;
    for (int slot = 0; slot < MINUTES; slot++) {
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
