package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;

/** A monotonic clock the test moves. */
final class FakeClock implements MonotonicClock {
  private long nanos = 1_000_000_000L;

  @Override
  public synchronized long nanos() {
    return nanos;
  }

  synchronized void advance(Duration duration) {
    nanos += duration.toNanos();
  }
}
