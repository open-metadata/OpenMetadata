package org.openmetadata.service.events.consumer.runtime;

import java.time.Instant;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.TimedTurn;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/** One turn of a timed consumer: its lease, its time and when its previous run ended. */
final class RuntimeTimedTurn implements TimedTurn {
  private final TurnClaim claim;
  private final Lease lease;
  private final Optional<Instant> previousRun;
  private final BooleanSupplier timeIsUp;

  RuntimeTimedTurn(
      TurnClaim claim, Lease lease, Optional<Instant> previousRun, BooleanSupplier timeIsUp) {
    this.claim = claim;
    this.lease = lease;
    this.previousRun = previousRun;
    this.timeIsUp = timeIsUp;
  }

  @Override
  public Lease lease() {
    return lease;
  }

  @Override
  public boolean shouldStop() {
    return timeIsUp.getAsBoolean() || !lease.held();
  }

  @Override
  public <T> T fenced(FencedWork<T> work) throws LeaseLost {
    return claim.commit(work);
  }

  @Override
  public Optional<Instant> previousRun() {
    return previousRun;
  }
}
