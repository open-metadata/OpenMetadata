package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.EMAIL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.DestinationHealth;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.AlertDiagnostics;
import org.openmetadata.service.events.consumer.AbstractEventConsumer;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;

/**
 * Change events of the test's own table go through a real tick to a channel, and what the tick
 * sent and recorded is checked: of the three events, two are about the alert's table, and each
 * destination receives those two. Each alert matches only that table, so another test's events
 * change nothing it sends or records. How many events a tick read in all, which counts every test's
 * events, lives in {@link DispatchTotalsIT}.
 *
 * <p>Some tests store alert rows behind the server, which the webhook secrets migration reads and
 * may rewrite, so the class holds {@link SharedResourceLocks#WEBHOOK_SECRETS_MIGRATION} for reading.
 */
@ResourceLock(value = SharedResourceLocks.WEBHOOK_SECRETS_MIGRATION, mode = ResourceAccessMode.READ)
@ExtendWith(TestNamespaceExtension.class)
class DispatchScenariosIT {
  static final int EVENTS_ABOUT_THE_TABLE = 2;
  private static final int ONE_DAY_SECONDS = 86400;
  private static final int EVERY_ROW = 1000;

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
      String table = ns.prefix("orders");
      EventSubscription alert = createAlert(ns, "dispatch_secret", List.of(slack), table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      Map<String, Object> stored =
          JsonUtils.convertValue(alert.getDestinations().getFirst().getConfig(), Map.class);
      assertTrue(((String) stored.get("endpoint")).startsWith(Fernet.FERNET_PREFIX));
      assertFalse(JsonUtils.pojoToJson(stored).contains(headerValue));

      DirectTick.runUntilPast(alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table)));

      List<RecordingReceiver.Received> sends =
          receiver.received().stream().filter(send -> "/slack-secret".equals(send.path())).toList();
      assertEquals(EVENTS_ABOUT_THE_TABLE, sends.size());
      assertTrue(
          sends.stream().allMatch(send -> headerValue.equals(authorizationOf(send))),
          "the header is sent as written");
    }
  }

  private static String authorizationOf(RecordingReceiver.Received send) {
    return send.headers().entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase("Authorization"))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  // A destination saved under older rules may hold an endpoint the outbound policy now refuses.
  // It is not attempted, with its own reason, and costs the other destinations of its channel
  // nothing, wherever it stands among them.
  @Test
  void aRefusedStoredEndpointDoesNotSilenceItsChannel(TestNamespace ns) throws Exception {
    for (boolean refusedFirst : List.of(true, false)) {
      try (RecordingReceiver receiver = new RecordingReceiver()) {
        SubscriptionDestination refused = AlertFixtures.external(WEBHOOK, receiver.url("/refused"));
        SubscriptionDestination live = AlertFixtures.external(WEBHOOK, receiver.url("/live"));
        String order = refusedFirst ? "first" : "second";
        String table = ns.prefix("orders_" + order);
        EventSubscription alert =
            createAlert(
                ns,
                "dispatch_refused_endpoint_" + order,
                refusedFirst ? List.of(refused, live) : List.of(live, refused),
                table);
        QuietAlert.awaitScheduledTickIsOver(alert);
        int refusedAt = refusedFirst ? 0 : 1;
        alert
            .getDestinations()
            .get(refusedAt)
            .withConfig(new Webhook().withEndpoint(URI.create("ftp://saved-long-ago.example.com")));
        AlertFixtures.writeBehindTheServer(alert);

        DirectTick.runUntilPast(alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table)));

        assertEquals(Map.of("/live", (long) EVENTS_ABOUT_THE_TABLE), sendsByPath(receiver));
        List<SubscriptionStatus> status = statusOfEachDestination(alert);
        assertEquals(SubscriptionStatus.Status.ACTIVE, status.get(1 - refusedAt).getStatus());
        assertEquals(SubscriptionStatus.Status.FAILED, status.get(refusedAt).getStatus());
        assertTrue(
            status
                .get(refusedAt)
                .getLastFailedReason()
                .startsWith("Not attempted: its stored configuration is not usable"),
            status.get(refusedAt).getLastFailedReason());
      }
    }
  }

  // Nothing can be sent through an endpoint the platform refuses: each event failed, with the
  // reason that it was never tried.
  @Test
  void anAlertWhoseOnlyEndpointIsRefusedCountsEachEventAsFailed(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert =
          createAlert(
              ns,
              "dispatch_only_refused_endpoint",
              List.of(AlertFixtures.external(WEBHOOK, receiver.url("/refused"))),
              table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      alert
          .getDestinations()
          .getFirst()
          .withConfig(new Webhook().withEndpoint(URI.create("ftp://saved-long-ago.example.com")));
      AlertFixtures.writeBehindTheServer(alert);

      DirectTick.runUntilPast(alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table)));

      assertTrue(receiver.received().isEmpty());
      AlertMetrics counted = counters(alert);
      assertEquals(0, counted.getSuccessEvents(), "nothing was sent");
      assertEquals(0, deliveredEvents(alert));
      assertEquals(EVENTS_ABOUT_THE_TABLE, counted.getFailedEvents(), "each event failed");
      assertEveryFailureUntried(alert, "its stored configuration is not usable");
    }
  }

  // A mail server that is off is not the destination failing: tick after tick it reads the same
  // reason, and no failure streak builds up. Each event it did not send failed, with that reason.
  @Test
  void mailServerOffIsNotAttemptedTickAfterTickWithoutAStreak(TestNamespace ns) {
    SubscriptionDestination email =
        new SubscriptionDestination()
            .withType(EMAIL)
            .withCategory(EXTERNAL)
            .withConfig(Map.of("receivers", Set.of("oncall@example.com")));
    String table = ns.prefix("orders");
    EventSubscription alert = createAlert(ns, "dispatch_mail_server_off", List.of(email), table);
    QuietAlert.awaitScheduledTickIsOver(alert);
    UUID destinationId = alert.getDestinations().getFirst().getId();

    for (int tick = 0; tick < 3; tick++) {
      DirectTick.runUntilPast(alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table)));
    }

    DestinationHealth health =
        AlertRecord.open(alert).orElseThrow().health().get(destinationId.toString());
    assertEquals(
        "Not attempted: the mail server is not enabled", health.getStatus().getLastFailedReason());
    assertEquals(0, health.getConsecutiveFailedTicks());
    AlertMetrics counted = counters(alert);
    assertEquals(0, counted.getSuccessEvents(), "not attempted is not sent");
    assertEquals(0, deliveredEvents(alert));
    assertEquals(3 * EVENTS_ABOUT_THE_TABLE, counted.getFailedEvents(), "each event failed");
    assertEveryFailureUntried(alert, "the mail server is not enabled");
  }

  // The literal fixture reuses its events' ids, so rows are compared by reason, never counted.
  static void assertEveryFailureUntried(EventSubscription alert, String why) {
    List<JsonNode> failures = failures(alert);
    assertFalse(failures.isEmpty(), "what it did not send is on record as failed");
    failures.forEach(
        failure ->
            assertTrue(
                failure.get("reason").asText().contains("Not attempted: " + why),
                failure.toString()));
  }

  // An Email destination saved with fields of another shape is sent as configured: it reads what
  // every Email destination reads while the mail server is off, and the next one is not blocked.
  @Test
  void emailStoredWithFieldsItDoesNotDefineStillDelivers(TestNamespace ns) {
    String table = ns.prefix("orders");
    EventSubscription alert =
        createAlert(
            ns,
            "dispatch_email_extra_fields",
            List.of(emailTo("first@example.com"), emailTo("second@example.com")),
            table);
    QuietAlert.awaitScheduledTickIsOver(alert);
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

    DirectTick.runUntilPast(alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table)));

    statusOfEachDestination(alert)
        .forEach(
            email ->
                assertEquals(
                    "Not attempted: the mail server is not enabled", email.getLastFailedReason()));
  }

  private static SubscriptionDestination emailTo(String receiver) {
    return new SubscriptionDestination()
        .withType(EMAIL)
        .withCategory(EXTERNAL)
        .withConfig(Map.of("receivers", Set.of(receiver)));
  }

  static Map<String, Long> sendsByPath(RecordingReceiver receiver) {
    return receiver.received().stream()
        .collect(Collectors.groupingBy(RecordingReceiver.Received::path, Collectors.counting()));
  }

  static EventSubscription createAlert(
      TestNamespace ns, String name, List<SubscriptionDestination> destinations, String tableFqn) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(AlertFixtures.onlyTables(List.of(tableFqn)))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(destinations);
    UUID id = SdkClients.adminClient().eventSubscriptions().create(request).getId();
    return AlertFixtures.stored(id);
  }

  static AlertMetrics counters(EventSubscription alert) {
    String stored =
        Entity.getCollectionDAO()
            .eventSubscriptionDAO()
            .getSubscriberExtension(
                alert.getId().toString(), AbstractEventConsumer.METRICS_EXTENSION);
    return stored == null
        ? new AlertMetrics().withTotalEvents(0).withSuccessEvents(0).withFailedEvents(0)
        : JsonUtils.readValue(stored, AlertMetrics.class);
  }

  static int deliveredEvents(EventSubscription alert) {
    return Entity.getCollectionDAO()
        .eventSubscriptionDAO()
        .getSuccessfulChangeEventBySubscriptionId(alert.getId().toString(), EVERY_ROW, 0)
        .size();
  }

  static List<JsonNode> failures(EventSubscription alert) {
    CollectionDAO dao = Entity.getCollectionDAO();
    return dao
        .changeEventDAO()
        .listFailedEventsById(alert.getId().toString(), EVERY_ROW, 0)
        .stream()
        .map(JsonUtils::valueToTree)
        .toList();
  }

  // In the order the alert declares its destinations.
  static List<SubscriptionStatus> statusOfEachDestination(EventSubscription alert) {
    Map<UUID, SubscriptionDestination> afterTick =
        AlertDiagnostics.listDestinations(alert.getId()).stream()
            .collect(Collectors.toMap(SubscriptionDestination::getId, destination -> destination));
    return alert.getDestinations().stream()
        .map(declared -> afterTick.get(declared.getId()).getStatusDetails())
        .map(status -> JsonUtils.convertValue(status, SubscriptionStatus.class))
        .toList();
  }
}
