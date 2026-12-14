package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler;

/**
 * Removes the rows the previous release's alert scheduler writes back after the upgrade deleted
 * them: a server of that release still running during the update keeps writing them. It runs at
 * startup and every 10 minutes, and only once no such server has checked in for a minute.
 */
@Slf4j
final class QuartzLeftoverJanitor {
  static final Duration EVERY = Duration.ofMinutes(10);
  static final Duration GONE_AFTER = Duration.ofSeconds(60);

  private final OldScheduler old;

  QuartzLeftoverJanitor(OldScheduler old) {
    this.old = old;
  }

  /** One sweep; a failure is logged and the next sweep tries again. */
  void sweep() {
    try {
      if (old.checkInsWithin(GONE_AFTER).isEmpty()) {
        int deleted = old.deleteLeftovers();
        if (deleted > 0) {
          LOG.info("Deleted {} rows the previous release's alert scheduler left", deleted);
        }
      }
    } catch (RuntimeException failed) {
      LOG.warn("Could not delete the rows of the previous release's alert scheduler", failed);
    }
  }
}
