package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler.CheckIn;

/**
 * The rolling update from the release that ran alerts on Quartz. While a server of that release
 * has checked in within the last 15 seconds on the database's clock, this server starts no turn:
 * that server may still be sending the same events. Each check-in seen is counted once.
 */
@Slf4j
final class Handover {
  static final Duration YOUNG = Duration.ofSeconds(15);

  private final OldScheduler old;
  private final RuntimeEvents events;
  private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();
  private volatile boolean waiting;

  Handover(OldScheduler old, RuntimeEvents events) {
    this.old = old;
    this.events = events;
  }

  /** Reads the check-ins once per scan round; true while an old server may still run alerts. */
  boolean refresh() {
    List<CheckIn> young = old.checkInsWithin(YOUNG);
    young.stream().filter(this::isNew).forEach(checkIn -> events.oldSchedulerCheckedIn());
    boolean now = !young.isEmpty();
    if (now != waiting) {
      LOG.info(
          now
              ? "A server of the previous release runs alerts; no consumer turn starts until it stops"
              : "No server of the previous release runs alerts any more; consumer turns resume");
    }
    waiting = now;
    return now;
  }

  /** What the last round found, for a worker about to start a turn. */
  boolean waiting() {
    return waiting;
  }

  // A server's check-in moves forward every few seconds; each new time is one check-in seen.
  private boolean isNew(CheckIn checkIn) {
    Long before = lastSeen.put(checkIn.server(), checkIn.checkedInAt());
    return before == null || before != checkIn.checkedInAt();
  }
}
