package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.function.DoubleSupplier;

/** The wait after a failed turn: 1 second doubling to 5 minutes, spread by a fifth either way. */
final class Backoff {
  static final Duration FIRST = Duration.ofSeconds(1);
  static final Duration LONGEST = Duration.ofMinutes(5);
  private static final double SPREAD = 0.2;

  private final DoubleSupplier random;

  Backoff(DoubleSupplier random) {
    this.random = random;
  }

  /** After the {@code failures}-th failure in a row, counting from one. */
  Duration after(int failures) {
    long doubled = FIRST.toMillis() << Math.min(Math.max(failures - 1, 0), 20);
    long base = Math.min(doubled, LONGEST.toMillis());
    double spread = 1 + SPREAD * (2 * random.getAsDouble() - 1);
    return Duration.ofMillis(Math.round(base * spread));
  }
}
