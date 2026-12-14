package org.openmetadata.service.alerting.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertHealth;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.AlertDispatch;
import org.openmetadata.service.alerting.DispatchFixtures;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.channel.FakeDestination.Answer;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.ledger.InMemoryAlertStore;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;

/**
 * What an alert's turn leaves in its records: a destination's failure streak counts turns, however
 * many batches a turn commits, and a turn that loses its lease to another server still records the
 * sends it made.
 */
class AlertLogConsumerRecordsTest {
  private final UUID alertId = UUID.randomUUID();
  private final InMemoryAlertStore store = new InMemoryAlertStore();
  private final List<LogEvent> events = ListedTurn.created(Entity.TABLE, 2);

  // Batches of one event: the turn commits twice.
  @Test
  void aDestinationThatFailsInATurnOfTwoBatchesHasFailedOneTurnInARow() throws Exception {
    FakeDestination failing =
        FakeDestination.of(SubscriptionType.WEBHOOK)
            .answering(Answer.fails("the endpoint answered 500"));
    AlertLogConsumer consumer = consumerOver(failing, 1);

    consumer.drain(new ListedTurn(events, consumer.interest()));

    assertEquals(
        1,
        storedHealth().getDestinations().get(failing.id().toString()).getConsecutiveFailedTicks(),
        "one turn failed, though it committed two batches");
  }

  // One batch of both events: the first goes through, the second fails, and the commit finds the
  // lease gone.
  @Test
  void aTurnThatLosesItsLeaseToAnotherServerRecordsWhatItSent() {
    FakeDestination destination =
        FakeDestination.of(SubscriptionType.WEBHOOK)
            .answering(Answer.ok(), Answer.fails("the endpoint answered 500"));
    AlertLogConsumer consumer = consumerOver(destination, 2);
    ListedTurn turn = new ListedTurn(events, consumer.interest()).losingTheLeaseAtCommit();

    assertThrows(LeaseLost.class, () -> consumer.drain(turn), "the commit lost the lease");

    assertEquals(
        List.of(List.of(idOf(0)), Set.of(AlertDispatch.FAILED_EVENT_EXTENSION + "-" + idOf(1))),
        List.of(
            store.deliveredBy(alertId.toString()), store.failuresOf(alertId.toString()).keySet()),
        "the first event's delivered row and the second event's failure row");
  }

  private AlertLogConsumer consumerOver(FakeDestination destination, int batchSize) {
    EventSubscription alert =
        new EventSubscription()
            .withId(alertId)
            .withName("tables")
            .withAlertType(AlertType.NOTIFICATION)
            .withBatchSize(batchSize)
            .withRetries(0)
            .withFilteringRules(new FilteringRules().withResources(List.of(Entity.TABLE)))
            .withDestinations(List.of(destination.getSubscriptionDestination()));
    AlertParts parts =
        new AlertParts(
            id -> alert,
            stored -> LedgerFixtures.fresh(alertId, store),
            DispatchFixtures.over(DispatchFixtures.UNPACED, List.of(destination)),
            Clock.systemUTC());
    return new AlertLogConsumer(alert, new NotificationConsumers(), parts);
  }

  private AlertHealth storedHealth() {
    return JsonUtils.readValue(
        store.rowsOf(alertId.toString()).get(LedgerKeys.HEALTH), AlertHealth.class);
  }

  private String idOf(int index) {
    return JsonUtils.readValue(events.get(index).json(), ChangeEvent.class).getId().toString();
  }
}
