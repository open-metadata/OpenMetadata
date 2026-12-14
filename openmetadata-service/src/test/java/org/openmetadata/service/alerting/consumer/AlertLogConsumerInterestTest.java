package org.openmetadata.service.alerting.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.DispatchFixtures;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.TurnResult;

/**
 * A turn reads, matches and commits with the interest of the definition it read, never with an
 * older one the catalog still holds: an edit that widens an alert's sources while events of the new
 * type wait delivers every one of them, and no position moves past them first.
 */
class AlertLogConsumerInterestTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);

  private final UUID alertId = UUID.randomUUID();
  private final AtomicReference<EventSubscription> stored = new AtomicReference<>();
  private final FakeDestination webhook = FakeDestination.of(SubscriptionType.WEBHOOK);
  private final List<LogEvent> waiting = ListedTurn.created(Entity.TOPIC, 3);

  @Test
  void aTurnOfAConsumerBuiltBeforeAnEditParksUntilItIsRebuilt() throws Exception {
    stored.set(alert(2L, Entity.TABLE, Entity.TOPIC));
    AlertLogConsumer builtBeforeTheEdit = consumer(alert(1L, Entity.TABLE));

    TurnResult stale = builtBeforeTheEdit.drain(turnOf(builtBeforeTheEdit));

    assertEquals(
        new TurnResult.ParkedUntil(Instant.parse("2026-12-10T10:00:01Z")),
        stale,
        "parked for a second, until the edited alert is built");
  }

  @Test
  void aTurnOfAConsumerBuiltBeforeAnEditMovesNoPosition() throws Exception {
    stored.set(alert(2L, Entity.TABLE, Entity.TOPIC));
    AlertLogConsumer builtBeforeTheEdit = consumer(alert(1L, Entity.TABLE));
    ListedTurn staleTurn = turnOf(builtBeforeTheEdit);

    builtBeforeTheEdit.drain(staleTurn);

    assertEquals(List.of(), staleTurn.commits, "positions moved past the topic events");
  }

  @Test
  void theConsumerBuiltFromTheEditDeliversTheWaitingEventsOfTheNewType() throws Exception {
    EventSubscription tablesAndTopics = alert(2L, Entity.TABLE, Entity.TOPIC);
    stored.set(tablesAndTopics);
    AlertLogConsumer rebuilt = consumer(tablesAndTopics);

    rebuilt.drain(turnOf(rebuilt));

    assertEquals(3, webhook.sent().size(), "topic events delivered after the edit");
  }

  // The catalog and the turn ask the same consumer, so they read with the same interest.
  @Test
  void aConsumersInterestIsThatOfTheAlertItWasBuiltFrom() {
    assertEquals(
        new Interest.Types(
            Set.of(Entity.TABLE, Entity.TOPIC, Entity.CONVERSATION, Entity.THREAD),
            Interest.Authors.ANYONE),
        consumer(alert(2L, Entity.TABLE, Entity.TOPIC)).interest(),
        "the interest of the alert as built");
  }

  // A disable that reaches the row before the runtime drops the consumer still stops its sends.
  @Test
  void aTurnOfAnAlertDisabledSinceItWasBuiltReadsNothing() throws Exception {
    stored.set(alert(1L, Entity.TABLE, Entity.TOPIC).withEnabled(false));
    AlertLogConsumer builtWhileEnabled = consumer(alert(1L, Entity.TABLE, Entity.TOPIC));
    ListedTurn turn = turnOf(builtWhileEnabled);

    builtWhileEnabled.drain(turn);

    assertEquals(List.of(), turn.reads, "reads of a disabled alert");
  }

  private ListedTurn turnOf(AlertLogConsumer consumer) {
    return new ListedTurn(waiting, consumer.interest());
  }

  private AlertLogConsumer consumer(EventSubscription built) {
    AlertParts parts =
        new AlertParts(
            id -> stored.get(),
            alert -> LedgerFixtures.fresh(alertId),
            DispatchFixtures.over(DispatchFixtures.UNPACED, List.of(webhook)),
            CLOCK);
    return new AlertLogConsumer(built, new NotificationConsumers(), parts);
  }

  private EventSubscription alert(long updatedAt, String... sources) {
    return new EventSubscription()
        .withId(alertId)
        .withName("edited")
        .withVersion(0.1 * updatedAt)
        .withUpdatedAt(updatedAt)
        .withAlertType(AlertType.NOTIFICATION)
        .withBatchSize(10)
        .withRetries(0)
        .withFilteringRules(new FilteringRules().withResources(List.of(sources)))
        .withDestinations(List.of(webhook.getSubscriptionDestination()));
  }
}
