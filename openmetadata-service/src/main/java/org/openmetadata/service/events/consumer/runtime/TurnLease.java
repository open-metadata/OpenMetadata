package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * A turn's hold, judged locally: true while the last good renewal is younger than the lease less a
 * margin, on this server's monotonic clock, and no renewal or commit has found the token gone.
 * Under a frozen process that clock may stand still; the commit's fence is the backstop.
 */
final class TurnLease implements Lease {
  private final TurnClaim claim;
  private final MonotonicClock clock;
  private final long trustNanos;
  private volatile long lastGoodNanos;

  TurnLease(TurnClaim claim, MonotonicClock clock, Duration lease, Duration margin) {
    this.claim = claim;
    this.clock = clock;
    this.trustNanos = lease.minus(margin).toNanos();
    this.lastGoodNanos = clock.nanos();
  }

  void renewed() {
    lastGoodNanos = clock.nanos();
  }

  TurnClaim claim() {
    return claim;
  }

  @Override
  public boolean held() {
    return !claim.lost() && clock.nanos() - lastGoodNanos < trustNanos;
  }
}
