package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.SharedResourceLocks;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.EMAIL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.G_CHAT;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.MS_TEAMS;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.alerts.AlertScope;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.AlertHealth;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.DestinationHealth;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.fernet.Fernet;

/**
 * The events of a table go through the server's own turns to every channel, and what the turns sent
 * and recorded is checked: the test creates a table and describes it, the alert lets through only
 * the tables of the test's own schema, and each channel receives those two events. Every count is
 * of the test's own alert and receiver, so the class runs beside every other.
 */
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.WEBHOOK_SECRETS_MIGRATION, mode = ResourceAccessMode.READ)
class DispatchScenariosIT {
  private static final Duration ON_RECORD_WITHIN = Duration.ofSeconds(90);
  private static final int EVENTS_ABOUT_THE_TABLE = 2;
  private static final String MAIL_SERVER_OFF = "the mail server is not enabled";
  private static final String NOT_USABLE = "its stored configuration is not usable";

  @Test
  void everyChannelReceivesEachMatchingEventOnce(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          scopedAlert(ns, scope, "dispatch_all_channels", everyChannel(receiver));

      Table table = createdAndDescribed(ns, scope, "all_channels");
      awaitEventsOnRecord(alert, table.getId(), EVENTS_ABOUT_THE_TABLE);

      assertEveryChannelDelivered(receiver, alert, table);
    }
  }

  // The stored row holds ciphertext; what reaches the channel is the configuration as written.
  @Test
  void aDestinationIsSentToAsConfiguredWhileStoredEncrypted(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String headerValue = ns.prefix("header-token");
      SubscriptionDestination slack =
          AlertFixtures.external(SLACK, receiver.url("/slack-secret"))
              .withConfig(
                  new Webhook()
                      .withEndpoint(URI.create(receiver.url("/slack-secret")))
                      .withHeaders(Map.of("Authorization", headerValue)));
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert = scopedAlert(ns, scope, "dispatch_secret", List.of(slack));
      Map<String, Object> stored =
          JsonUtils.convertValue(alert.getDestinations().getFirst().getConfig(), Map.class);
      assertTrue(
          ((String) stored.get("endpoint")).startsWith(Fernet.FERNET_PREFIX),
          "the endpoint is stored encrypted: " + stored.get("endpoint"));
      assertFalse(
          JsonUtils.pojoToJson(stored).contains(headerValue), "the header is stored encrypted");

      Table table = createdAndDescribed(ns, scope, "secret");
      awaitEventsOnRecord(alert, table.getId(), EVENTS_ABOUT_THE_TABLE);

      List<RecordingReceiver.Received> sends = sendsTo(receiver, "/slack-secret");
      assertEquals(EVENTS_ABOUT_THE_TABLE, sends.size(), "each event of the table is sent once");
      assertTrue(
          sends.stream().allMatch(send -> headerValue.equals(authorizationOf(send))),
          "the header is sent as written");
    }
  }

  // Two webhooks are one channel, so an event that fails on one of them is a failed event, and
  // the other endpoint still receives it.
  @Test
  void oneDeadEndpointFailsItsOwnDestinationOnly(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/dead", 500);
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          scopedAlert(
              ns,
              scope,
              "dispatch_dead_endpoint",
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/dead")),
                  AlertFixtures.external(WEBHOOK, receiver.url("/live"))));

      Table table = createdAndDescribed(ns, scope, "dead_endpoint");
      awaitEventsOnRecord(alert, table.getId(), EVENTS_ABOUT_THE_TABLE);

      assertEquals(
          Map.of("/dead", 2L, "/live", 2L), sendsByPath(receiver), "both endpoints are tried");
      AlertMetrics counted = counters(alert);
      assertEquals(0, counted.getSuccessEvents(), "the channel failed for each event: " + counted);
      assertEquals(2, counted.getFailedEvents(), "each event failed: " + counted);
      List<FailedEventResponse> failures = AlertTrail.failures(alert.getId());
      assertEquals(2, failures.size(), "one failure row per event: " + failures);
      assertTrue(
          failures.getFirst().getReason().contains("1 of 2 recipients failed"),
          "the reason counts the failed recipient: " + failures.getFirst().getReason());

      List<SubscriptionStatus> status = statusOfEachDestination(alert);
      assertEquals(
          SubscriptionStatus.Status.AWAITING_RETRY,
          status.get(0).getStatus(),
          "the dead endpoint awaits a retry: " + status.get(0));
      assertEquals(500, status.get(0).getLastFailedStatusCode(), "its answer: " + status.get(0));
      assertTrue(
          status
              .get(0)
              .getLastFailedReason()
              .startsWith("1 of 1 recipients failed. configured endpoint: "),
          "its reason names only itself: " + status.get(0).getLastFailedReason());
      assertEquals(
          SubscriptionStatus.Status.ACTIVE,
          status.get(1).getStatus(),
          "the live endpoint is active: " + status.get(1));
    }
  }

  // A destination saved under older rules may hold an endpoint the outbound policy now refuses.
  // It is not attempted, with its own reason, and costs the other destinations of its channel
  // nothing, wherever it stands among them.
  @ParameterizedTest(name = "the refused endpoint at {0}")
  @ValueSource(ints = {0, 1})
  void aRefusedStoredEndpointDoesNotSilenceItsChannel(int refusedAt, TestNamespace ns)
      throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          scopedAlert(
              ns,
              scope,
              "dispatch_refused_endpoint_" + refusedAt,
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/0")),
                  AlertFixtures.external(WEBHOOK, receiver.url("/1"))));
      storedRefused(alert, refusedAt);

      Table table = createdAndDescribed(ns, scope, "refused_endpoint_" + refusedAt);
      awaitEventsOnRecord(alert, table.getId(), EVENTS_ABOUT_THE_TABLE);

      assertEquals(
          Map.of("/" + (1 - refusedAt), 2L),
          sendsByPath(receiver),
          "only the usable endpoint is sent to");
      List<SubscriptionStatus> status = statusOfEachDestination(alert);
      assertEquals(
          SubscriptionStatus.Status.ACTIVE,
          status.get(1 - refusedAt).getStatus(),
          "the usable endpoint is active: " + status);
      assertEquals(
          SubscriptionStatus.Status.FAILED,
          status.get(refusedAt).getStatus(),
          "the refused endpoint failed: " + status);
      assertTrue(
          status.get(refusedAt).getLastFailedReason().startsWith("Not attempted: " + NOT_USABLE),
          "the refused endpoint says why: " + status.get(refusedAt).getLastFailedReason());
    }
  }

  // Nothing can be sent through an endpoint the platform refuses: each event failed, with the
  // reason that it was never tried.
  @Test
  void anAlertWhoseOnlyEndpointIsRefusedCountsEachEventAsFailed(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          scopedAlert(
              ns,
              scope,
              "dispatch_only_refused_endpoint",
              List.of(AlertFixtures.external(WEBHOOK, receiver.url("/0"))));
      storedRefused(alert, 0);

      Table table = createdAndDescribed(ns, scope, "only_refused");
      awaitEventsOnRecord(alert, table.getId(), EVENTS_ABOUT_THE_TABLE);

      assertTrue(receiver.received().isEmpty(), "nothing was sent: " + receiver.received());
      AlertMetrics counted = counters(alert);
      assertEquals(0, counted.getSuccessEvents(), "not attempted is not sent: " + counted);
      assertEquals(2, counted.getFailedEvents(), "each event failed: " + counted);
      assertEquals(0L, deliveredEvents(alert), "no event is on record as delivered");
      assertEveryFailureUntried(alert, NOT_USABLE);
    }
  }

  // A mail server that is off is not the destination failing: turn after turn it reads the same
  // reason, and no failure streak builds up. Each event is on record before the next is made, so
  // each comes in a turn of its own. Each event it did not send failed, with that reason.
  @Test
  void mailServerOffIsNotAttemptedTurnAfterTurnWithoutAStreak(TestNamespace ns) {
    AlertScope scope = AlertScope.of(ns);
    EventSubscription alert =
        scopedAlert(ns, scope, "dispatch_mail_server_off", List.of(emailTo("oncall@example.com")));
    UUID destinationId = alert.getDestinations().getFirst().getId();

    Table table = scope.table(ns, "mail_server_off");
    awaitEventsOnRecord(alert, table.getId(), 1);
    Table described = AlertScope.describe(table, "described once");
    awaitEventsOnRecord(alert, table.getId(), 2);
    AlertScope.describe(described, "described twice");
    awaitEventsOnRecord(alert, table.getId(), 3);

    DestinationHealth health = healthOf(alert, destinationId);
    assertEquals(
        "Not attempted: " + MAIL_SERVER_OFF,
        health.getStatus().getLastFailedReason(),
        "the reason the mail was not sent");
    assertEquals(0, health.getConsecutiveFailedTicks(), "no failure streak: " + health);
    AlertMetrics counted = counters(alert);
    assertEquals(0, counted.getSuccessEvents(), "not attempted is not sent: " + counted);
    assertEquals(3, counted.getFailedEvents(), "each event failed: " + counted);
    assertEquals(0L, deliveredEvents(alert), "no event is on record as delivered");
    assertEveryFailureUntried(alert, MAIL_SERVER_OFF);
  }

  // An Email destination saved with fields of another shape is sent as configured: it reads what
  // every Email destination reads while the mail server is off, and the next one is not blocked.
  @Test
  void emailStoredWithFieldsItDoesNotDefineStillDelivers(TestNamespace ns) {
    AlertScope scope = AlertScope.of(ns);
    EventSubscription alert =
        scopedAlert(
            ns,
            scope,
            "dispatch_email_extra_fields",
            List.of(emailTo("first@example.com"), emailTo("second@example.com")));
    QuietAlert.pause(alert);
    alert
        .getDestinations()
        .getFirst()
        .withConfig(
            Map.of(
                "receivers",
                List.of("first@example.com"),
                "httpMethod",
                "POST",
                "endpoint",
                "https://hooks.example.com/unused",
                "headers",
                Map.of()));
    AlertFixtures.writeBehindTheServer(alert);
    EventConsumers.resume(alert.getId().toString());

    Table table = scope.table(ns, "email_extra_fields");
    awaitEventsOnRecord(alert, table.getId(), 1);

    assertEquals(
        List.of("Not attempted: " + MAIL_SERVER_OFF, "Not attempted: " + MAIL_SERVER_OFF),
        statusOfEachDestination(alert).stream()
            .map(SubscriptionStatus::getLastFailedReason)
            .toList(),
        "both Email destinations read the mail server's reason");
  }

  // The alert is paused while its stored row is rewritten, so no turn reads the row half way.
  private static void storedRefused(EventSubscription alert, int refusedAt) {
    QuietAlert.pause(alert);
    alert
        .getDestinations()
        .get(refusedAt)
        .withConfig(new Webhook().withEndpoint(URI.create("ftp://saved-long-ago.example.com")));
    AlertFixtures.writeBehindTheServer(alert);
    EventConsumers.resume(alert.getId().toString());
  }

  private static Table createdAndDescribed(TestNamespace ns, AlertScope scope, String name) {
    Table table = scope.table(ns, name);
    AlertScope.describe(table, "described");
    return table;
  }

  private static void assertEveryFailureUntried(EventSubscription alert, String why) {
    List<FailedEventResponse> failures = AlertTrail.failures(alert.getId());
    assertFalse(failures.isEmpty(), "what it did not send is on record as failed");
    assertTrue(
        failures.stream()
            .allMatch(failure -> failure.getReason().contains("Not attempted: " + why)),
        "every failure was not attempted because " + why + ": " + failures);
  }

  private static SubscriptionDestination emailTo(String receiver) {
    return new SubscriptionDestination()
        .withType(EMAIL)
        .withCategory(EXTERNAL)
        .withConfig(Map.of("receivers", Set.of(receiver)));
  }

  // Four channels delivered each event about the table. The mail server is off, so email could not
  // try: each event also failed there, with that reason.
  private static void assertEveryChannelDelivered(
      RecordingReceiver receiver, EventSubscription alert, Table table) {
    assertEquals(
        Map.of("/gchat", 2L, "/slack", 2L, "/teams", 2L, "/webhook", 2L),
        sendsByPath(receiver),
        "each channel receives each event once");
    assertTrue(
        receiver.received().stream().allMatch(send -> "POST".equals(send.method())),
        "every send is a POST");
    assertFalse(
        receiver.received().stream().anyMatch(RecordingReceiver.Received::signed),
        "no send is signed");
    assertTrue(bodiesOf(receiver, "/slack").allMatch(body -> body.has("blocks")), "Slack blocks");
    assertTrue(
        bodiesOf(receiver, "/teams").allMatch(body -> body.has("attachments")), "Teams cards");
    assertTrue(
        bodiesOf(receiver, "/gchat").allMatch(body -> body.has("cardsV2")), "Google Chat cards");
    assertTrue(
        bodiesOf(receiver, "/webhook")
            .allMatch(
                body ->
                    table
                        .getFullyQualifiedName()
                        .equals(body.get("entityFullyQualifiedName").asText())),
        "a webhook receives the event as it is");

    AlertMetrics counted = counters(alert);
    assertEquals(8, counted.getSuccessEvents(), "two events on four channels: " + counted);
    assertEquals(2, counted.getFailedEvents(), "each event failed on email: " + counted);
    assertEveryFailureUntried(alert, MAIL_SERVER_OFF);
    assertEquals(2L, deliveredEvents(alert), "both events are on record as delivered");

    List<SubscriptionStatus> status = statusOfEachDestination(alert);
    assertEquals(
        List.of(
            SubscriptionStatus.Status.ACTIVE,
            SubscriptionStatus.Status.ACTIVE,
            SubscriptionStatus.Status.ACTIVE,
            SubscriptionStatus.Status.ACTIVE,
            SubscriptionStatus.Status.FAILED),
        status.stream().map(SubscriptionStatus::getStatus).toList(),
        "the four HTTP channels are active and email failed");
    assertEquals(
        "Not attempted: " + MAIL_SERVER_OFF,
        status.getLast().getLastFailedReason(),
        "email says why");
  }

  private static String authorizationOf(RecordingReceiver.Received send) {
    return send.headers().entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase("Authorization"))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  private static List<RecordingReceiver.Received> sendsTo(RecordingReceiver receiver, String path) {
    return receiver.received().stream().filter(send -> path.equals(send.path())).toList();
  }

  private static Map<String, Long> sendsByPath(RecordingReceiver receiver) {
    return receiver.received().stream()
        .collect(Collectors.groupingBy(RecordingReceiver.Received::path, Collectors.counting()));
  }

  private static Stream<JsonNode> bodiesOf(RecordingReceiver receiver, String path) {
    return sendsTo(receiver, path).stream().map(send -> JsonUtils.readTree(send.body()));
  }

  private static List<SubscriptionDestination> everyChannel(RecordingReceiver receiver) {
    return List.of(
        AlertFixtures.external(WEBHOOK, receiver.url("/webhook")),
        AlertFixtures.external(SLACK, receiver.url("/slack")),
        AlertFixtures.external(MS_TEAMS, receiver.url("/teams")),
        AlertFixtures.external(G_CHAT, receiver.url("/gchat")),
        emailTo("oncall@example.com"));
  }

  private static EventSubscription scopedAlert(
      TestNamespace ns, AlertScope scope, String name, List<SubscriptionDestination> destinations) {
    return AlertFixtures.tableAlertScopedTo(ns, name, null, destinations, scope.fqn());
  }

  /**
   * Waits until {@code count} events about the entity are on record for the alert, as delivered
   * or as failed: the turn that recorded an event had sent everything it sent for it.
   */
  private static void awaitEventsOnRecord(EventSubscription alert, UUID entityId, int count) {
    Awaitility.await(count + " events about " + entityId + " on record for " + alert.getName())
        .atMost(ON_RECORD_WITHIN)
        .pollInterval(Duration.ofMillis(500))
        .until(() -> eventsOnRecord(alert.getId(), entityId), onRecord -> onRecord == count);
  }

  private static long eventsOnRecord(UUID alertId, UUID entityId) {
    Stream<ChangeEvent> delivered = AlertTrail.delivered(alertId).stream();
    Stream<ChangeEvent> failed =
        AlertTrail.failures(alertId).stream().map(FailedEventResponse::getChangeEvent);
    return Stream.concat(delivered, failed)
        .filter(event -> event != null && entityId.equals(event.getEntityId()))
        .map(ChangeEvent::getId)
        .distinct()
        .count();
  }

  private static long deliveredEvents(EventSubscription alert) {
    return AlertTrail.eventsRecord(alert.getId()).getSuccessfulEventsCount();
  }

  // The alert's counters count each channel's sends, which no endpoint shows: the row is read
  // through the suite's own handle, by the alert's id.
  private static AlertMetrics counters(EventSubscription alert) {
    String stored = ledgerRow(alert, LedgerKeys.COUNTERS);
    return stored == null
        ? new AlertMetrics().withTotalEvents(0).withSuccessEvents(0).withFailedEvents(0)
        : JsonUtils.readValue(stored, AlertMetrics.class);
  }

  // The failure streak is kept in the alert's health row, which no endpoint shows.
  private static DestinationHealth healthOf(EventSubscription alert, UUID destinationId) {
    return JsonUtils.readValue(ledgerRow(alert, LedgerKeys.HEALTH), AlertHealth.class)
        .getDestinations()
        .get(destinationId.toString());
  }

  private static String ledgerRow(EventSubscription alert, String extension) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT json FROM change_event_consumers"
                            + " WHERE id = :id AND extension = :extension")
                    .bind("id", alert.getId().toString())
                    .bind("extension", extension)
                    .mapTo(String.class)
                    .findOne()
                    .orElse(null));
  }

  // In the order the alert declares its destinations.
  private static List<SubscriptionStatus> statusOfEachDestination(EventSubscription alert) {
    Map<UUID, SubscriptionDestination> afterTurn =
        AlertTrail.destinations(alert.getId()).stream()
            .collect(Collectors.toMap(SubscriptionDestination::getId, destination -> destination));
    return alert.getDestinations().stream()
        .map(declared -> afterTurn.get(declared.getId()).getStatusDetails())
        .map(status -> JsonUtils.convertValue(status, SubscriptionStatus.class))
        .toList();
  }
}
