package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;

/**
 * The runtime's validated configuration. {@link #validated} refuses a setting the runtime cannot
 * honour, so a bad file fails at startup and not in a turn.
 */
public record RuntimeSettings(
    int workers,
    int reservedSystemWorkers,
    Duration turnLength,
    Duration scanInterval,
    Duration lease,
    Duration renewInterval,
    int backlogShare,
    int scanPage,
    int readRows,
    long readBytes,
    Duration gapWait,
    Duration retention,
    long idleFollowOffsets,
    String server) {

  public static final int MOST_ROWS_PER_READ = 1000;
  public static final long MOST_BYTES_PER_READ = 8L * 1024 * 1024;
  public static final Duration RETENTION_MARGIN = Duration.ofDays(1);

  public static RuntimeSettings validated(RuntimeSettings settings) {
    require(settings.workers() >= 1, "workers must be at least 1");
    require(
        settings.reservedSystemWorkers() >= 0
            && settings.reservedSystemWorkers() < settings.workers(),
        "reservedSystemWorkers must leave at least one general worker");
    require(
        settings.lease().compareTo(settings.renewInterval().multipliedBy(2)) > 0,
        "lease must be longer than two renewals");
    require(settings.turnLength().isPositive(), "turnLength must be positive");
    require(settings.scanInterval().isPositive(), "scanInterval must be positive");
    require(settings.backlogShare() >= 2, "backlogShare must be at least 2");
    require(
        settings.readRows() >= 1 && settings.readRows() <= MOST_ROWS_PER_READ,
        "readRows must be between 1 and " + MOST_ROWS_PER_READ);
    return settings;
  }

  private static void require(boolean holds, String message) {
    if (!holds) {
      throw new IllegalArgumentException("changeEventConsumers: " + message);
    }
  }

  /** How long before its lease expires a turn stops counting on it. */
  Duration leaseMargin() {
    return renewInterval;
  }
}
