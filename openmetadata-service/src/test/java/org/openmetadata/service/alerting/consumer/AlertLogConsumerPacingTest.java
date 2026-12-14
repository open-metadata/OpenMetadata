package org.openmetadata.service.alerting.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.AlertDispatch;
import org.openmetadata.service.alerting.DispatchFixtures;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.delivery.TargetRates;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.api.TurnResult;

/**
 * No worker waits on a rate: an event whose target is not due parks the alert until it is, after
 * committing what went out. A turn that should stop ends between two events. The rates and the
 * consumer run on clocks that stand still, so a target is due again only when the test says so.
 */
class AlertLogConsumerPacingTest {
  private static final long STANDING_STILL = 0L;
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);
  private static final AlertDispatch.Pacing ONE_A_SECOND =
      new AlertDispatch.Pacing(
          new TargetRates(type -> Optional.of(1.0), () -> STANDING_STILL), true, wait -> {});

  private final UUID alertId = UUID.randomUUID();
  private final FakeDestination webhook = FakeDestination.of(SubscriptionType.WEBHOOK);

  @Test
  void anEventWhoseTargetIsNotDueParksTheAlertUntilItIs() throws Exception {
    TurnResult result = consumer(ONE_A_SECOND).drain(turn());

    assertEquals(
        new TurnResult.ParkedUntil(Instant.parse("2026-12-10T10:00:01Z")),
        result,
        "parked until its target's next send, one second on");
  }

  @Test
  void anAlertThatParksCommitsWhatWentBefore() throws Exception {
    ListedTurn turn = turn();

    consumer(ONE_A_SECOND).drain(turn);

    assertEquals(List.of(1L), turn.commits, "the first event went and was committed");
  }

  // A turn that should stop ends between two events of a batch, committing what it sent, so a slow
  // target cannot keep a worker for a whole batch past the turn's time.
  @Test
  void aTurnThatShouldStopEndsBetweenTwoEventsOfABatch() throws Exception {
    ListedTurn turn = turn().stoppingWhen(() -> !webhook.sent().isEmpty());

    consumer(DispatchFixtures.UNPACED).drain(turn);

    assertEquals(
        List.of(1L), turn.commits, "the turn stopped after the first event and committed it");
  }

  private ListedTurn turn() {
    return new ListedTurn(ListedTurn.created(Entity.TABLE, 3), consumer(ONE_A_SECOND).interest());
  }

  private AlertLogConsumer consumer(AlertDispatch.Pacing pacing) {
    AlertParts parts =
        new AlertParts(
            id -> alert(),
            alert -> LedgerFixtures.fresh(alertId),
            DispatchFixtures.over(pacing, List.of(webhook)),
            CLOCK);
    return new AlertLogConsumer(alert(), new NotificationConsumers(), parts);
  }

  private EventSubscription alert() {
    return new EventSubscription()
        .withId(alertId)
        .withName("paced")
        .withAlertType(AlertType.NOTIFICATION)
        .withBatchSize(10)
        .withRetries(0)
        .withFilteringRules(new FilteringRules().withResources(List.of(Entity.TABLE)))
        .withDestinations(List.of(webhook.getSubscriptionDestination()));
  }
}
