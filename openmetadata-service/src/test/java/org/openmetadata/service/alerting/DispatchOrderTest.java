package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.alerting.channel.FakeDestination;

/** The order a turn works in, and where it may stop. The ledger of these tests stands at 7. */
class DispatchOrderTest {
  // Sorted by id these read third, second, first: the opposite of the order they happened in.
  private static final ChangeEvent FIRST = eventWithId("00000000-0000-0000-0000-000000000003");
  private static final ChangeEvent SECOND = eventWithId("00000000-0000-0000-0000-000000000002");
  private static final ChangeEvent THIRD = eventWithId("00000000-0000-0000-0000-000000000001");

  // Matched and sent in one dispatch, as a turn hands over a batch: nothing in between may reorder
  // them, by id or otherwise.
  @Test
  void eventsAreSentInTheOrderTheyWereRead() {
    FakeDestination webhook = FakeDestination.of(SubscriptionType.WEBHOOK);
    RecordingDispatch dispatch = openedOver(webhook);

    dispatch.handle(List.of(FIRST, SECOND, THIRD));

    assertEquals(
        List.of(FIRST, SECOND, THIRD), webhook.sent(), "the events in the order they were read");
  }

  @Test
  void anEventThatCannotBeProcessedDoesNotHoldTheOthersBack() {
    RecordingDispatch dispatch =
        openedOver(
            FakeDestination.of(SubscriptionType.WEBHOOK)
                .brokenOnce("broken before anything is sent"));

    dispatch.handleOneByOne(List.of(FIRST, SECOND, THIRD));

    assertEquals(
        2, dispatch.ledger().pending().successEvents(), "the two events after it went out");
  }

  @Test
  void anEventThatCannotBeProcessedIsRecordedAsAFailure() {
    RecordingDispatch dispatch =
        openedOver(
            FakeDestination.of(SubscriptionType.WEBHOOK)
                .brokenOnce("broken before anything is sent"));

    dispatch.handleOneByOne(List.of(FIRST, SECOND, THIRD));

    assertEquals(
        "Failed to process the event: broken before anything is sent",
        dispatch.failures.getFirst().getMessage(),
        "the failure recorded for the first event");
  }

  private static RecordingDispatch openedOver(FakeDestination destination) {
    EventSubscription alert =
        new EventSubscription()
            .withId(UUID.randomUUID())
            .withName("alert")
            .withBatchSize(10)
            .withAlertType(AlertType.NOTIFICATION)
            .withFilteringRules(new FilteringRules().withResources(List.of("table")))
            .withDestinations(List.of(destination.getSubscriptionDestination()));
    RecordingDispatch dispatch = new RecordingDispatch(alert);
    dispatch.openTurn(Map.of(destination.id(), destination));
    return dispatch;
  }

  // After the ledger's starting time, so the alert's rules let it through.
  private static ChangeEvent eventWithId(String id) {
    return new ChangeEvent()
        .withId(UUID.fromString(id))
        .withEntityType("table")
        .withEventType(EventType.ENTITY_CREATED)
        .withTimestamp(2L);
  }
}
