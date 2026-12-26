package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Duration;
import java.util.List;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.entity.events.EventSubscription;

/** An alert of its own whose tick is running and held just before it sends. */
final class HeldTick implements AutoCloseable {
  final EventSubscription alert;
  // The stream position just before the first fixture event: events that land between the catch-up
  // and the insert, such as the alert's own late creation events, sit before it.
  final long openedAt;
  final boolean reachedTheNamedConsumer;
  private final LatchedConsumer.Gate gate;
  private final Thread tick;

  private HeldTick(EventSubscription alert) throws InterruptedException {
    this.alert = alert;
    QuietAlert.awaitScheduledTickIsOver(alert);
    // Past any gap other tests left, so the held tick reads an event and reaches the gate.
    DirectTick.catchUp(alert);
    this.gate = LatchedConsumer.arm(alert.getId());
    this.openedAt = AlertFixtures.latestOffset();
    FixtureEvents.insert(FixtureEvents.tableEvents());
    // One tick can stop short of the fixture events: at a gap another test left since the catch-up,
    // or after a batch of other tests' events.
    this.tick =
        new Thread(
            () -> DirectTick.runUntil(alert, "to reach the held event", gate::isReached),
            "held-tick");
    tick.start();
    this.reachedTheNamedConsumer = gate.awaitReached();
    assertTrue(reachedTheNamedConsumer, "the tick never reached the point where it sends");
  }

  static HeldTick of(TestNamespace ns, String name) throws InterruptedException {
    return new HeldTick(
        AlertFixtures.tableAlert(
            ns,
            name,
            LatchedConsumer.ID,
            List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused"))));
  }

  EventSubscription stored() {
    return AlertFixtures.stored(alert.getId());
  }

  void finish() throws InterruptedException {
    gate.open();
    tick.join(Duration.ofSeconds(60).toMillis());
    assertFalse(tick.isAlive(), "the held tick did not finish");
  }

  @Override
  public void close() {
    LatchedConsumer.disarm(alert.getId());
  }
}
