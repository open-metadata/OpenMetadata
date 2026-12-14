package org.openmetadata.service.alerting.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.DispatchFixtures;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;
import org.openmetadata.service.events.consumer.ledger.AlertStore;
import org.openmetadata.service.events.consumer.ledger.InMemoryAlertStore;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.events.consumer.runtime.fake.FakeCommits;

/**
 * What a consumer that makes its own work reports through its turn: its deliveries count towards
 * the alert's counters, a failure with no change event behind it is still recorded, and a turn
 * that reported nothing writes nothing.
 */
class TurnOfAlertTest {
  private final UUID alertId = UUID.randomUUID();
  private final EventSubscription alert =
      new EventSubscription().withId(alertId).withName("makes its own work");
  private final InMemoryAlertStore store = new InMemoryAlertStore();
  private final AlertLedger ledger = LedgerFixtures.fresh(alertId, store);

  @Test
  void itsDeliveriesCountTowardsTheAlertsCounters() {
    turn().recordDelivery(2, 1);

    assertEquals(
        new AlertLedger.Pending(3, 2, 1, List.of()),
        ledger.pending(),
        "every attempt counts towards the total, and each towards its outcome");
  }

  // Written twice, as two commits of one turn write: the delivery is counted once.
  @Test
  void aDeliveryItReportedIsCountedOnceThoughItReadNothing() throws Exception {
    turn().recordDelivery(1, 0);

    commit();
    commit();

    AlertMetrics counters =
        JsonUtils.readValue(
            store.rowsOf(alertId.toString()).get(LedgerKeys.COUNTERS), AlertMetrics.class);
    assertEquals(
        List.of(1, 1, 0),
        List.of(counters.getTotalEvents(), counters.getSuccessEvents(), counters.getFailedEvents()),
        "total, successful and failed events counted");
  }

  @Test
  void aTurnThatReportedNothingWritesNothing() throws Exception {
    turn();

    commit();

    assertEquals(
        Map.of(), store.rowsOf(alertId.toString()), "rows of a turn that reported nothing");
  }

  @Test
  void aFailureWithNoChangeEventIsRecordedAgainstTheAlert() throws Exception {
    turn().recordFailure("smtp refused the message");

    commit();

    FailedEvent written = onlyFailure();
    assertNull(written.getChangeEvent(), "there is no change event behind this failure");
    assertEquals("smtp refused the message", written.getReason());
    assertEquals(alertId, written.getFailingSubscriptionId());
    assertNotNull(written.getTimestamp(), "the row has to date itself");
  }

  // A failure is keyed by its change event's id, and this one has none; it is keyed by the alert,
  // so a repeated failure replaces the one before rather than accumulating.
  @Test
  void aRepeatedFailureWithNoChangeEventReplacesTheOneBefore() throws Exception {
    AlertTurn turn = turn();
    turn.recordFailure("smtp refused the message");
    turn.recordFailure("smtp refused it again");

    commit();

    assertEquals("smtp refused it again", onlyFailure().getReason());
  }

  private FailedEvent onlyFailure() {
    Map<String, AlertStore.Failure> failures = store.failuresOf(alertId.toString());
    assertEquals(1, failures.size(), "one failure row per alert: " + failures);
    return JsonUtils.readValue(failures.values().iterator().next().json(), FailedEvent.class);
  }

  private void commit() throws Exception {
    FakeCommits.commit(
        tx -> {
          ledger.write(tx);
          return null;
        });
  }

  private AlertTurn turn() {
    AlertParts parts =
        new AlertParts(
            id -> alert,
            stored -> ledger,
            DispatchFixtures.over(DispatchFixtures.UNPACED, List.of()),
            Clock.systemUTC());
    return new TurnOfAlert(alert, ledger, parts, () -> true);
  }
}
