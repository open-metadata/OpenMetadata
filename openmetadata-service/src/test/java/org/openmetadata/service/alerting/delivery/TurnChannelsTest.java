/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.service.alerting.channel.Delivery;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.FakeDestination;

class TurnChannelsTest {
  private static final ChangeEvent EVENT = new ChangeEvent().withId(UUID.randomUUID());
  private static final EventSubscription ALERT = new EventSubscription().withName("alert");
  private static final String FTP_ENDPOINT =
      "Not attempted: its stored configuration is not usable: URL scheme not allowed: ftp";
  private static final String PREPARATION_THREW =
      "Could not send: Unexpected error while sending: template helper blew up";
  private final TurnHealth health = new TurnHealth();

  @Test
  void unregisteredNamedChannelIsNotAttempted() {
    Destination<ChangeEvent> unserved =
        AlertFactory.getAlert(ALERT, emailDestination().withChannel("not.registered.here"));

    Delivery delivery = deliverThrough(List.of(unserved));

    assertEquals(0, delivery.delivered(), "not attempted is not delivered");
    assertFailedUntried(
        delivery, unserved, "The channel not.registered.here is not registered on this server");
    SubscriptionStatus status = statusOf(unserved);
    assertEquals(SubscriptionStatus.Status.FAILED, status.getStatus());
    assertEquals(
        "Not attempted: The channel not.registered.here is not registered on this server",
        status.getLastFailedReason());
  }

  // A configuration saved under older rules must cost this destination only, never the turn.
  @Test
  void destinationWhoseStoredConfigurationIsUnusableIsNotAttempted() {
    SubscriptionDestination savedLongAgo =
        new SubscriptionDestination()
            .withId(UUID.randomUUID())
            .withType(SubscriptionDestination.SubscriptionType.WEBHOOK)
            .withEnabled(true)
            .withConfig(new Webhook().withEndpoint(URI.create("ftp://saved-long-ago.example.com")));
    Destination<ChangeEvent> unusable = AlertFactory.getAlert(ALERT, savedLongAgo);

    Delivery delivery = deliverThrough(List.of(unusable));

    assertEquals(0, delivery.delivered());
    assertFailedUntried(delivery, unusable, "its stored configuration is not usable");
    assertEquals(FTP_ENDPOINT, statusOf(unusable).getLastFailedReason());
  }

  // Before, the first destination of a channel answered for all of them: an unusable one first
  // silenced the rest, and one further down was sent through as if it were usable. Now the usable
  // one is sent, and the unusable one fails the event for itself, wherever it stands.
  @ParameterizedTest(name = "unusable destination at position {0}")
  @ValueSource(ints = {0, 1})
  void anUnusableDestinationCostsOnlyItself(int unusableAt) throws Exception {
    Destination<ChangeEvent> unusable =
        AlertFactory.getAlert(
            ALERT,
            webhookDestination()
                .withConfig(
                    new Webhook().withEndpoint(URI.create("ftp://saved-long-ago.example.com"))));
    FakeDestination usable = new FakeDestination(webhookDestination());
    List<Destination<ChangeEvent>> declared = new ArrayList<>(List.of(usable));
    declared.add(unusableAt, unusable);

    Delivery delivery = deliverThrough(declared);

    assertEquals(1, delivery.delivered(), "the usable one delivered");
    assertFailedUntried(delivery, unusable, "its stored configuration is not usable");
    assertEquals(SubscriptionStatus.Status.ACTIVE, statusOf(usable).getStatus());
    assertEquals(FTP_ENDPOINT, statusOf(unusable).getLastFailedReason());
  }

  // A channel that throws before its sends are done fails each of its destinations.
  @Test
  void aChannelWhosePreparationThrowsFailsEachOfItsDestinations() throws Exception {
    FakeDestination first =
        new FakeDestination(webhookDestination()).failingToPrepare("template helper blew up");
    FakeDestination second = new FakeDestination(webhookDestination());

    Delivery delivery = deliverThrough(List.of(first, second));

    assertEquals(0, delivery.delivered());
    assertEquals(1, delivery.failures().size(), "one channel, one failure");
    assertEquals(SubscriptionStatus.Status.FAILED, statusOf(first).getStatus());
    assertEquals(SubscriptionStatus.Status.FAILED, statusOf(second).getStatus());
    assertEquals(PREPARATION_THREW, statusOf(first).getLastFailedReason());
    assertEquals(PREPARATION_THREW, statusOf(second).getLastFailedReason());
  }

  private static void assertFailedUntried(
      Delivery delivery, Destination<ChangeEvent> untried, String why) {
    assertEquals(1, delivery.failures().size(), "nothing went out through it, so it failed");
    Delivery.Failure failure = delivery.failures().getFirst();
    assertEquals(untried.getSubscriptionDestination().getId(), failure.destinationId());
    assertTrue(failure.reason().contains("Not attempted: " + why), failure.reason());
  }

  private Delivery deliverThrough(List<Destination<ChangeEvent>> destinations) {
    Map<UUID, Destination<ChangeEvent>> byId = new LinkedHashMap<>();
    destinations.forEach(
        destination -> byId.put(destination.getSubscriptionDestination().getId(), destination));
    return new TurnChannels(
            ALERT, byId, health, new TargetRates(type -> Optional.empty(), () -> 0L), wait -> {})
        .deliver(EVENT);
  }

  private SubscriptionStatus statusOf(Destination<ChangeEvent> destination) {
    Map<UUID, SubscriptionStatus> reported = new HashMap<>();
    health.reportTo((destinationId, outcome) -> reported.put(destinationId, outcome.status()));
    return reported.get(destination.getSubscriptionDestination().getId());
  }

  private static SubscriptionDestination emailDestination() {
    return new SubscriptionDestination()
        .withType(SubscriptionDestination.SubscriptionType.EMAIL)
        .withId(UUID.randomUUID())
        .withEnabled(true);
  }

  private static SubscriptionDestination webhookDestination() {
    return new SubscriptionDestination()
        .withId(UUID.randomUUID())
        .withType(SubscriptionDestination.SubscriptionType.WEBHOOK)
        .withEnabled(true);
  }
}
