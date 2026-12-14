package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.api.LeaseLost;

/**
 * Keeps the leases of this server's running turns alive, one short statement each, every renew
 * interval, on a thread of its own, so no worker can block it. A renewal that finds the token gone
 * marks the turn lost. A frozen server's renewer is frozen too, so its leases still expire.
 */
@Slf4j
final class LeaseRenewer {
  private final Set<TurnLease> watched = ConcurrentHashMap.newKeySet();
  private final MonotonicClock clock;
  private final RuntimeEvents events;

  LeaseRenewer(MonotonicClock clock, RuntimeEvents events) {
    this.clock = clock;
    this.events = events;
  }

  void watch(TurnLease lease) {
    watched.add(lease);
  }

  void forget(TurnLease lease) {
    watched.remove(lease);
  }

  /** One renewal round. */
  void renewAll() {
    for (TurnLease lease : watched) {
      long started = clock.nanos();
      try {
        lease.claim().renew();
        lease.renewed();
      } catch (LeaseLost lost) {
        events.lost(lease.claim().key(), "renewal");
        watched.remove(lease);
      } catch (RuntimeException failed) {
        LOG.warn(
            "Renewing the lease of {} failed; it ages until a renewal succeeds",
            lease.claim().key().value(),
            failed);
      }
      events.renewed(Duration.ofNanos(clock.nanos() - started));
    }
  }
}
