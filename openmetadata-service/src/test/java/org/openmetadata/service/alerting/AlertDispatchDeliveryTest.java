/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.delivery.AlertFactory;

/** How an alert's consumer delivers the events its rules let through, and what its turn records. */
class AlertDispatchDeliveryTest {
  private final EventSubscription alert =
      new EventSubscription()
          .withId(UUID.randomUUID())
          .withName("tables")
          .withAlertType(AlertType.NOTIFICATION)
          .withRetries(3)
          .withEnabled(true)
          .withFilteringRules(new FilteringRules().withResources(List.of("table")));
  private final ChangeEvent event =
      new ChangeEvent()
          .withId(UUID.randomUUID())
          .withEventType(EventType.ENTITY_CREATED)
          .withEntityType("table")
          .withEntityId(UUID.randomUUID())
          .withUserName("alice")
          .withTimestamp(System.currentTimeMillis());
  private final RecordingDispatch dispatch = new RecordingDispatch(alert);

  // successful_sent_change_events is keyed by (change_event_id, event_subscription_id).
  @Test
  void anEventDeliveredThroughTwoChannelsIsRecordedAsDeliveredOnce() {
    sendThrough(
        FakeDestination.of(SubscriptionType.WEBHOOK), FakeDestination.of(SubscriptionType.SLACK));

    assertEquals(List.of(event), dispatch.ledger().pending().delivered(), "delivered rows");
  }

  @Test
  void eachChannelThatDeliveredCountsAsASuccess() {
    sendThrough(
        FakeDestination.of(SubscriptionType.WEBHOOK), FakeDestination.of(SubscriptionType.SLACK));

    assertEquals(2, dispatch.ledger().pending().successEvents(), "successes, one per channel");
  }

  // #25312: a destination that needs no recipients is its own target, and nobody is looked up.
  @Test
  void aDestinationThatNeedsNoRecipientsIsSentToItself() {
    FakeDestination webhook = FakeDestination.of(SubscriptionType.WEBHOOK);

    sendThrough(webhook);

    assertEquals(List.of(event), webhook.sent(), "what went through the webhook");
  }

  // #28827: delivered through one channel and failed through another is recorded once.
  @Test
  void anEventThatFailedThroughOneChannelIsStillRecordedAsDeliveredOnce() {
    sendThrough(FakeDestination.of(SubscriptionType.WEBHOOK), failing(SubscriptionType.SLACK));

    assertEquals(List.of(event), dispatch.ledger().pending().delivered(), "delivered rows");
  }

  @Test
  void aChannelThatFailedCountsAsAFailureAndRecordsOne() {
    sendThrough(FakeDestination.of(SubscriptionType.WEBHOOK), failing(SubscriptionType.SLACK));

    assertEquals(
        List.of(1, 1),
        List.of(dispatch.ledger().pending().failedEvents(), dispatch.failures.size()),
        "failed events counted, and failures recorded");
  }

  // A channel none of whose destinations can be used sent nothing: the event failed, and the
  // reason says it was never tried.
  @Test
  void aChannelOfOnlyUnusableDestinationsFailsSayingItWasNotAttempted() {
    Destination<ChangeEvent> unusable =
        AlertFactory.getAlert(
            alert,
            new SubscriptionDestination()
                .withId(UUID.randomUUID())
                .withType(SubscriptionType.WEBHOOK)
                .withEnabled(true)
                .withConfig(
                    new Webhook().withEndpoint(URI.create("ftp://saved-long-ago.example.com"))));

    sendThrough(unusable);

    String reason = dispatch.failures.getFirst().getMessage();
    assertTrue(
        reason.contains("Not attempted: "), "the reason says it was not attempted: " + reason);
  }

  private static FakeDestination failing(SubscriptionType type) {
    return FakeDestination.of(type).answering(FakeDestination.Answer.fails("channel archived"));
  }

  @SafeVarargs
  private void sendThrough(Destination<ChangeEvent>... destinations) {
    Map<UUID, Destination<ChangeEvent>> byId = new LinkedHashMap<>();
    List.of(destinations)
        .forEach(
            destination -> byId.put(destination.getSubscriptionDestination().getId(), destination));
    alert.withDestinations(
        List.of(destinations).stream().map(Destination::getSubscriptionDestination).toList());
    dispatch.openTurn(byId);
    dispatch.handle(List.of(event));
  }
}
