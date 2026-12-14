package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

class LeaseRenewerTest {
  private static final Duration LEASE = Duration.ofSeconds(30);
  private static final Duration MARGIN = Duration.ofSeconds(5);
  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryClaimStore claims = new InMemoryClaimStore(database, LEASE);
  private final FakeClock clock = new FakeClock();
  private final LeaseRenewer renewer = new LeaseRenewer(clock, RuntimeEvents.NONE);
  private final ConsumerKey key = new ConsumerKey("renewed");

  @Test
  void aRenewedTurnKeepsItsLeasePastTheOriginalExpiry() {
    TurnLease lease = taken();

    renewEveryFiveSecondsFor(Duration.ofSeconds(50));

    assertTrue(lease.held(), "the turn still holds its lease after 50 s of renewals");
    assertTrue(claims.take(key).isEmpty(), "no other turn takes it");
  }

  @Test
  void aRenewalThatFindsTheTokenGoneLosesTheTurn() {
    TurnLease lease = taken();
    database.advance(LEASE.plusSeconds(1));
    claims.take(key).orElseThrow();
    renewer.renewAll();
    assertFalse(lease.held(), "the turn still holds a lease another turn took");
  }

  @Test
  void aLeaseNotRenewedForTheLeaseLessItsMarginIsNoLongerTrusted() {
    TurnLease lease = taken();
    clock.advance(LEASE.minus(MARGIN));
    assertFalse(lease.held(), "the local clock stops trusting it before the database lets it go");
  }

  private TurnLease taken() {
    claims.ensure(List.of(key));
    TurnClaim claim = claims.take(key).orElseThrow();
    TurnLease lease = new TurnLease(claim, clock, LEASE, MARGIN);
    renewer.watch(lease);
    return lease;
  }

  // The renewer runs every five seconds while the clocks move on.
  private void renewEveryFiveSecondsFor(Duration total) {
    for (Duration passed = Duration.ZERO;
        passed.compareTo(total) < 0;
        passed = passed.plusSeconds(5)) {
      clock.advance(Duration.ofSeconds(5));
      database.advance(Duration.ofSeconds(5));
      renewer.renewAll();
    }
  }
}
