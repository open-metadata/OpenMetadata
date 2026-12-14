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

package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertHealth;
import org.openmetadata.schema.entity.events.DestinationHealth;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.consumer.AlertConsumerFactory;
import org.openmetadata.service.alerting.consumer.AlertConsumerKind;
import org.openmetadata.service.alerting.consumer.AlertParts;
import org.openmetadata.service.alerting.consumer.AlertTimedConsumer;
import org.openmetadata.service.alerting.consumer.AlertTurn;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.TimedTurn;
import org.openmetadata.service.events.consumer.ledger.InMemoryAlertStore;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.events.consumer.runtime.fake.FakeCommits;

/**
 * A consumer that makes its own work sends it through the alert's channels, as an event alert's
 * changes are sent: the same isolation, and the same health, written when its turn commits.
 */
class SelfDrivenDeliveryTest {
  private static final ChangeEvent WORK = new ChangeEvent().withId(UUID.randomUUID());

  private final FakeDestination webhook = FakeDestination.of(WEBHOOK);
  private final FakeDestination slack =
      FakeDestination.of(SLACK).answering(FakeDestination.Answer.fails("channel archived"));
  private final EventSubscription alert =
      new EventSubscription()
          .withId(UUID.randomUUID())
          .withName("credits")
          .withDestinations(
              List.of(webhook.getSubscriptionDestination(), slack.getSubscriptionDestination()));
  private final InMemoryAlertStore store = new InMemoryAlertStore();

  @Test
  void itsWorkGoesThroughEveryChannelOfTheAlert() throws Exception {
    run();

    assertEquals(
        List.of(1, 1),
        List.of(webhook.attempts(), slack.attempts()),
        "sends through the webhook and through slack");
  }

  @Test
  void itsTurnWritesTheHealthOfEveryChannelItSentThrough() throws Exception {
    run();

    Map<String, DestinationHealth> destinations = storedHealth().getDestinations();
    assertEquals(
        List.of(SubscriptionStatus.Status.ACTIVE, SubscriptionStatus.Status.FAILED),
        List.of(statusOf(destinations, webhook), statusOf(destinations, slack)),
        "the webhook delivered and slack failed");
  }

  @Test
  void aTurnOfAnAlertDisabledSinceItWasBuiltMakesNoWork() throws Exception {
    EventSubscription disabled = JsonUtils.deepCopy(alert, EventSubscription.class);
    disabled.setEnabled(false);

    new AlertTimedConsumer(alert, new MakesItsOwnWork(), parts(disabled)).run(new OneTurn());

    assertEquals(
        List.of(0, 0),
        List.of(webhook.attempts(), slack.attempts()),
        "no send through the webhook or slack");
  }

  private void run() throws Exception {
    new AlertTimedConsumer(alert, new MakesItsOwnWork(), parts(alert)).run(new OneTurn());
  }

  private AlertHealth storedHealth() {
    return JsonUtils.readValue(
        store.rowsOf(alert.getId().toString()).get(LedgerKeys.HEALTH), AlertHealth.class);
  }

  private static SubscriptionStatus.Status statusOf(
      Map<String, DestinationHealth> destinations, FakeDestination destination) {
    return destinations.get(destination.id().toString()).getStatus().getStatus();
  }

  /** Sends one piece of work through the alert's channels and records what they did with it. */
  static final class MakesItsOwnWork implements AlertConsumerFactory {
    @Override
    public String id() {
      return "makes-its-own-work";
    }

    @Override
    public AlertConsumerKind kind() {
      return AlertConsumerKind.TIMED;
    }

    @Override
    public Duration interval(EventSubscription alert) {
      return Duration.ofMinutes(5);
    }

    @Override
    public void run(AlertTurn turn, Instant from, Instant to) {
      turn.channels().deliver(WORK);
    }
  }

  /** A turn that holds its lease; its fenced work commits through the fake database. */
  private static final class OneTurn implements TimedTurn {
    @Override
    public Optional<Instant> previousRun() {
      return Optional.empty();
    }

    @Override
    public Lease lease() {
      return () -> true;
    }

    @Override
    public boolean shouldStop() {
      return false;
    }

    @Override
    public <T> T fenced(FencedWork<T> work) {
      try {
        return FakeCommits.commit(work);
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }
  }

  private AlertParts parts(EventSubscription read) {
    return new AlertParts(
        id -> read,
        stored -> LedgerFixtures.fresh(alert.getId(), store),
        DispatchFixtures.over(DispatchFixtures.UNPACED, List.of(webhook, slack)),
        Clock.systemUTC());
  }
}
