package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.EVENTS_ABOUT_THE_TABLE;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.assertEveryFailureUntried;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.counters;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.createAlert;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.deliveredEvents;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.failures;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.sendsByPath;
import static org.openmetadata.it.tests.alerts.DispatchScenariosIT.statusOfEachDestination;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.EMAIL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.G_CHAT;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.MS_TEAMS;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.AlertingSettings;

/**
 * What a tick sends and records adds up to what it read: three events are read, two of them are
 * about the alert's table, and each channel receives those two. An alert counts every change event
 * it reads, whoever wrote it, and its position moves over every test's events, so these totals are
 * exact only while nothing else writes to the stream. One test also shortens the tick budget, which
 * every alert on the server reads.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class DispatchTotalsIT {
  private static final String TABLE_FQN = "golden_service.golden_db.golden_schema.orders";
  private static final int EVENTS_READ = 3;
  private static final List<String> HTTP_CHANNELS =
      List.of("/gchat", "/slack", "/teams", "/webhook");

  @Test
  void everyChannelReceivesEachMatchingEventOnce(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          createAlert(ns, "dispatch_all_channels", everyChannel(receiver), TABLE_FQN);
      QuietAlert.settle(alert);
      AlertMetrics before = counters(alert);

      FixtureEvents.insert(FixtureEvents.tableEvents());
      DirectTick.run(alert);

      assertEveryChannelDelivered(receiver, alert, before);
    }
  }

  // Every tick of this test stops after one event and runs again at once. What the ticks send
  // and record together must be what one tick sends and records.
  @Test
  void ticksStoppedByTheBudgetAddUpToTheSame(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          createAlert(ns, "dispatch_small_budget", everyChannel(receiver), TABLE_FQN);
      QuietAlert.settle(alert);
      AlertMetrics before = counters(alert);
      long openedAt = AlertFixtures.offsetOf(alert.getId());
      AlertingSettings.use(new AlertingSettings(Duration.ofNanos(1), false));

      FixtureEvents.insert(FixtureEvents.tableEvents());
      DirectTick.run(alert);
      Awaitility.await("the ticks that run at once")
          .atMost(Duration.ofSeconds(60))
          .until(() -> AlertFixtures.offsetOf(alert.getId()) == openedAt + EVENTS_READ);
      QuietAlert.awaitScheduledTickIsOver(alert);

      assertEveryChannelDelivered(receiver, alert, before);
    } finally {
      AlertingSettings.use(new AlertingSettings(Duration.ofSeconds(60), false));
    }
  }

  // Two webhooks are one channel, so an event that fails on one of them is a failed event, and
  // the other endpoint still receives it.
  @Test
  void oneDeadEndpointFailsItsOwnDestinationOnly(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/dead", 500);
      EventSubscription alert =
          createAlert(
              ns,
              "dispatch_dead_endpoint",
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/dead")),
                  AlertFixtures.external(WEBHOOK, receiver.url("/live"))),
              TABLE_FQN);
      QuietAlert.settle(alert);
      AlertMetrics before = counters(alert);

      FixtureEvents.insert(FixtureEvents.tableEvents());
      DirectTick.run(alert);

      assertEquals(
          Map.of("/dead", (long) EVENTS_ABOUT_THE_TABLE, "/live", (long) EVENTS_ABOUT_THE_TABLE),
          sendsByPath(receiver));
      AlertMetrics after = counters(alert);
      assertEquals(EVENTS_READ, after.getTotalEvents() - before.getTotalEvents());
      assertEquals(0, after.getSuccessEvents() - before.getSuccessEvents());
      assertEquals(EVENTS_ABOUT_THE_TABLE, after.getFailedEvents() - before.getFailedEvents());
      List<JsonNode> failures = failures(alert);
      assertEquals(EVENTS_ABOUT_THE_TABLE, failures.size());
      assertTrue(
          failures.getFirst().get("reason").asText().contains("1 of 2 recipients failed"),
          failures.getFirst().toString());

      List<SubscriptionStatus> status = statusOfEachDestination(alert);
      assertEquals(SubscriptionStatus.Status.AWAITING_RETRY, status.get(0).getStatus());
      assertEquals(500, status.get(0).getLastFailedStatusCode());
      assertTrue(
          status
              .get(0)
              .getLastFailedReason()
              .startsWith("1 of 1 recipients failed. configured endpoint: "),
          status.get(0).getLastFailedReason());
      assertEquals(SubscriptionStatus.Status.ACTIVE, status.get(1).getStatus());
    }
  }

  private static void assertEveryChannelDelivered(
      RecordingReceiver receiver, EventSubscription alert, AlertMetrics before) {
    Map<String, Long> expected =
        HTTP_CHANNELS.stream()
            .collect(Collectors.toMap(path -> path, path -> (long) EVENTS_ABOUT_THE_TABLE));
    assertEquals(expected, sendsByPath(receiver));
    assertTrue(receiver.received().stream().allMatch(send -> "POST".equals(send.method())));
    assertFalse(receiver.received().stream().anyMatch(RecordingReceiver.Received::signed));
    assertTrue(bodiesOf(receiver, "/slack").allMatch(body -> body.has("blocks")));
    assertTrue(bodiesOf(receiver, "/teams").allMatch(body -> body.has("attachments")));
    assertTrue(bodiesOf(receiver, "/gchat").allMatch(body -> body.has("cardsV2")));
    assertTrue(
        bodiesOf(receiver, "/webhook")
            .allMatch(body -> TABLE_FQN.equals(body.get("entityFullyQualifiedName").asText())),
        "a webhook receives the event as it is");

    // Four channels delivered each matching event. The mail server is off, so email could not
    // try: each event also failed there, with that reason.
    AlertMetrics after = counters(alert);
    assertEquals(EVENTS_READ, after.getTotalEvents() - before.getTotalEvents());
    assertEquals(
        EVENTS_ABOUT_THE_TABLE * HTTP_CHANNELS.size(),
        after.getSuccessEvents() - before.getSuccessEvents());
    assertEquals(EVENTS_ABOUT_THE_TABLE, after.getFailedEvents() - before.getFailedEvents());
    assertEveryFailureUntried(alert, "the mail server is not enabled");
    assertEquals(EVENTS_ABOUT_THE_TABLE, deliveredEvents(alert));

    List<SubscriptionStatus> status = statusOfEachDestination(alert);
    status
        .subList(0, HTTP_CHANNELS.size())
        .forEach(http -> assertEquals(SubscriptionStatus.Status.ACTIVE, http.getStatus()));
    SubscriptionStatus email = status.getLast();
    assertEquals(SubscriptionStatus.Status.FAILED, email.getStatus());
    assertEquals("Not attempted: the mail server is not enabled", email.getLastFailedReason());
  }

  private static Stream<JsonNode> bodiesOf(RecordingReceiver receiver, String path) {
    return receiver.received().stream()
        .filter(send -> path.equals(send.path()))
        .map(send -> JsonUtils.readTree(send.body()));
  }

  private static List<SubscriptionDestination> everyChannel(RecordingReceiver receiver) {
    return List.of(
        AlertFixtures.external(WEBHOOK, receiver.url("/webhook")),
        AlertFixtures.external(SLACK, receiver.url("/slack")),
        AlertFixtures.external(MS_TEAMS, receiver.url("/teams")),
        AlertFixtures.external(G_CHAT, receiver.url("/gchat")),
        new SubscriptionDestination()
            .withType(EMAIL)
            .withCategory(EXTERNAL)
            .withConfig(Map.of("receivers", Set.of("oncall@example.com"))));
  }
}
