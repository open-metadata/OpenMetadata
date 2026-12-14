package org.openmetadata.service.alerting.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEvent;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.DispatchFixtures;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.api.ConsumerFailure;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.kit.LogConsumerContract;
import org.openmetadata.service.events.consumer.ledger.InMemoryAlertStore;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * An alert on the runtime keeps the log consumer contract: its sends are its effects outside the
 * database, and its delivered rows are written with its position.
 */
class AlertLogConsumerContractTest extends LogConsumerContract {
  private final UUID alertId = UUID.randomUUID();
  private final InMemoryAlertStore store = new InMemoryAlertStore();
  private final FakeDestination destination = FakeDestination.of(SubscriptionType.WEBHOOK);

  @Override
  protected LogConsumer newConsumer() {
    return consumerOf(new NotificationConsumers());
  }

  // Ten table events, at offsets 1 to 10, in batches of four.
  @Test
  void oneTurnSendsBatchAfterBatchUpToTheHead() throws Exception {
    List<Long> commits = drainOnce(newConsumer());

    assertEquals(List.of(4L, 8L, 10L), commits, "a commit after each batch, to the last event");
    assertEquals(10, destination.sent().size(), "every event sent in the one turn");
  }

  // Asked to stop after its first batch of four, with six events left to read.
  @Test
  void aTurnStoppedAfterAReadThatHandedItEventsAsksForMoreWork() throws Exception {
    assertEquals(
        new TurnResult.MoreWork(Duration.ZERO),
        resultOfATurnStoppedAfterOneRead(newConsumer()),
        "a busy alert waits in the backlog queue");
  }

  @Test
  void aTurnThatReadsToTheHeadIsCaughtUp() throws Exception {
    assertEquals(
        new TurnResult.CaughtUp(Duration.ZERO),
        resultOfATurnToTheHead(newConsumer()),
        "nothing left to read");
  }

  // The runtime counts a turn that failed as interrupted: its opening note stays.
  @Test
  void aBatchThatThrowsFailsTheTurnAndDeliversNothing() {
    LogConsumer failing = consumerOf(new FailingBatches());

    assertThrows(ConsumerFailure.class, () -> drainOnce(failing), "the turn fails");
    assertEquals(Set.of(), rows(), "no delivered row");
  }

  @Test
  void anEventSetAsideIsRecordedAsAFailureInterruptedRepeatedly() throws Exception {
    LogConsumer consumer = newConsumer();
    LogEvent first =
        reader.read(consumer.interest(), 0, Long.MAX_VALUE, 1, Long.MAX_VALUE).getFirst();
    claims.ensure(List.of(consumer.key()));

    try (TurnClaim claim = claims.take(consumer.key()).orElseThrow()) {
      claim.commit(
          tx -> {
            consumer.setAside(first, tx);
            return null;
          });
    }

    assertEquals(
        List.of("Interrupted repeatedly while processing this event"),
        failureReasons(),
        "one failure row, with why the event was set aside");
  }

  private LogConsumer consumerOf(AlertConsumerFactory factory) {
    EventSubscription alert =
        new EventSubscription()
            .withId(alertId)
            .withName("tables")
            .withAlertType(AlertType.NOTIFICATION)
            .withBatchSize(4)
            .withRetries(0)
            .withEnabled(true)
            .withFilteringRules(new FilteringRules().withResources(List.of("table")))
            .withDestinations(List.of(destination.getSubscriptionDestination()));
    AlertParts parts =
        new AlertParts(
            id -> alert,
            stored -> LedgerFixtures.fresh(alertId, store),
            DispatchFixtures.over(DispatchFixtures.UNPACED, List.of(destination)),
            Clock.systemUTC());
    return new AlertLogConsumer(alert, factory, parts);
  }

  @Override
  protected void writeEvents(FakeDatabase database) {
    for (int i = 0; i < 10; i++) {
      ChangeEvent event =
          new ChangeEvent()
              .withId(UUID.randomUUID())
              .withEventType(EventType.ENTITY_CREATED)
              .withEntityType("table")
              .withEntityId(UUID.randomUUID())
              .withUserName("alice")
              .withTimestamp(System.currentTimeMillis());
      database.append("table", "entityCreated", "alice", JsonUtils.pojoToJson(event));
    }
  }

  @Override
  protected int outsideEffects() {
    return destination.sent().size();
  }

  @Override
  protected Object rows() {
    return Set.copyOf(store.deliveredBy(alertId.toString()));
  }

  private List<String> failureReasons() {
    return store.failuresOf(alertId.toString()).values().stream()
        .map(failure -> JsonUtils.readValue(failure.json(), FailedEvent.class).getReason())
        .toList();
  }

  /** Handles batches itself, and every batch it is handed fails before anything is sent. */
  private static final class FailingBatches implements AlertConsumerFactory {
    @Override
    public String id() {
      return "failingBatches";
    }

    @Override
    public AlertConsumerKind kind() {
      return AlertConsumerKind.BATCHES;
    }

    @Override
    public void handle(AlertTurn turn, List<ChangeEvent> events) {
      throw new IllegalStateException("the batch failed");
    }
  }
}
