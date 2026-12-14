package org.openmetadata.it.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.alerts.AlertFixtures;
import org.openmetadata.it.tests.alerts.RecordingReceiver;
import org.openmetadata.it.tests.alerts.ReportingConsumer;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.AlertSchedulingInfo;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.api.events.EventsRecord;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * What the server's turns of an alert leave on record, read through the alert's endpoints. Each
 * alert lets through only the tables of the test's own schema. How a turn ends, sets an event
 * aside or survives an Error is proven by the runtime's and the alert consumer's unit tests.
 */
@ExtendWith(TestNamespaceExtension.class)
class AlertTurnOutcomesIT {

  private static final Duration RECORDED_WITHIN = Duration.ofSeconds(90);
  private static final int ONE_ROW_PAGE = 1;

  @Test
  void twoFailingDestinationsAreBothNamed(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/webhook", 500);
      receiver.answer("/slack", 503);
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          scopedAlert(
              ns,
              scope,
              "two_failing",
              null,
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/webhook")),
                  AlertFixtures.external(SLACK, receiver.url("/slack"))));

      Table table = scope.table(ns, "two_failing");
      AlertTrail.awaitOnRecord(alert.getId(), table.getId());

      List<FailedEventResponse> failures = AlertTrail.failures(alert.getId());
      assertEquals(1, failures.size(), "one failure row per event and alert: " + failures);
      String reason = failures.getFirst().getReason();
      assertTrue(reason.contains("Webhook"), "the reason names the webhook: " + reason);
      assertTrue(reason.contains("Slack"), "the reason names Slack: " + reason);
    }
  }

  @Test
  void eventWithDeliveredAndFailureRowsCountsOnce(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/slack", 500);
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          scopedAlert(
              ns,
              scope,
              "partly_failed",
              null,
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/webhook")),
                  AlertFixtures.external(SLACK, receiver.url("/slack"))));

      Table table = scope.table(ns, "partly_failed");
      AlertTrail.awaitOnRecord(alert.getId(), table.getId());

      EventsRecord record = AlertTrail.eventsRecord(alert.getId());
      assertEquals(1L, record.getSuccessfulEventsCount(), "delivered to the webhook: " + record);
      assertEquals(1L, record.getFailedEventsCount(), "failed on Slack: " + record);
      assertEquals(
          1L,
          record.getTotalEventsCount() - record.getPendingEventsCount(),
          "the event is counted once among those handled: " + record);
    }
  }

  // The alert is paused, so its position stays while its own schema gets a table.
  @Test
  void schedulingEndpointAnswersWithThePositionAndTheLagPastIt(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert = webhookAlert(ns, scope, "scheduling", null, receiver);
      long position = pausedAt(alert);

      scope.table(ns, "scheduling");
      awaitRelevantUnprocessed(alert, 1);

      AlertSchedulingInfo answer = AlertTrail.scheduling(alert.getId());
      assertTrue(answer.getEnabled(), "the alert is enabled: " + answer);
      assertEquals(position, answer.getCurrentOffset(), "the alert's position: " + answer);
      assertTrue(answer.getLag() >= 1, "the table event is past the position: " + answer);
    }
  }

  // A consumer that makes its own work reads no change events: its counters say what it handled,
  // and the change events after its position are none of its backlog.
  @Test
  void selfDrivenAlertReportsWhatItDeliveredAndNoBacklog(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          webhookAlert(ns, scope, "self_driven", ReportingConsumer.ID, receiver);
      scope.table(ns, "self_driven");

      EventsRecord record = awaitFirstReport(alert);

      assertEquals(
          List.of(3L, 2L, 1L, 0L), countsOf(record), "total, delivered, failed and pending");
      EventSubscriptionDiagnosticInfo diagnostics = AlertTrail.diagnostics(alert.getId(), 100);
      assertEquals(2L, diagnostics.getSuccessfulEventsCount(), "delivered: " + diagnostics);
      assertEquals(1L, diagnostics.getFailedEventsCount(), "failed: " + diagnostics);
      assertEquals(0L, diagnostics.getTotalUnprocessedEventsCount(), "unread: " + diagnostics);
      assertEquals(0L, diagnostics.getRelevantUnprocessedEventsCount(), "backlog: " + diagnostics);
      assertTrue(diagnostics.getHasProcessedAllEvents(), "caught up: " + diagnostics);
      assertTrue(
          diagnostics.getTotalUnprocessedEventsList().isEmpty(), "nothing listed: " + diagnostics);
      assertTrue(processedEverything(alert), "the alert's page shows everything processed");
    }
  }

  // The count of relevant unprocessed events is the exact backlog, not the size of one
  // limit-bounded page. The page is one row of the shared log after the alert's position, and
  // other tests' events may fill it, so the test states how many rows it holds, not which.
  @Test
  void diagnosticInfoCountsAllRelevantUnprocessedBeyondThePage(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = pausedWithTwoTablesWaiting(ns, "diagnostic_count", receiver);

      JsonNode answer = diagnosticInfo(alert, "");

      assertEquals(
          2L,
          answer.get("relevantUnprocessedEventsCount").asLong(),
          "the exact backlog, not the page limit: " + answer);
      assertEquals(
          ONE_ROW_PAGE,
          answer.path("totalUnprocessedEventsList").size(),
          "the page holds one row of the unread log: " + answer);
      assertFalse(answer.get("hasProcessedAllEvents").asBoolean(), "not caught up: " + answer);
    }
  }

  @Test
  void diagnosticInfoAskedForTheCountOnlyListsNoEvent(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = pausedWithTwoTablesWaiting(ns, "diagnostic_count_only", receiver);

      JsonNode answer = diagnosticInfo(alert, "&listCountOnly=true");

      assertEquals(
          2L, answer.get("relevantUnprocessedEventsCount").asLong(), "the exact count: " + answer);
      assertEquals(
          0,
          answer.path("relevantUnprocessedEventsList").size(),
          "no list content, just the count: " + answer);
    }
  }

  @Test
  void schedulingOfASelfDrivenAlertShowsNoLag(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          webhookAlert(ns, scope, "self_driven_scheduling", ReportingConsumer.ID, receiver);
      scope.table(ns, "self_driven_scheduling");

      AlertSchedulingInfo answer = AlertTrail.scheduling(alert.getId());

      assertEquals(0L, answer.getLag(), "a self-driven alert has no lag: " + answer);
      assertEquals(
          answer.getLatestOffset(), answer.getCurrentOffset(), "it stands at the head: " + answer);
    }
  }

  private static EventSubscription pausedWithTwoTablesWaiting(
      TestNamespace ns, String name, RecordingReceiver receiver) {
    AlertScope scope = AlertScope.of(ns);
    EventSubscription alert = webhookAlert(ns, scope, name, null, receiver);
    pausedAt(alert);
    scope.table(ns, name + "_first");
    scope.table(ns, name + "_second");
    awaitRelevantUnprocessed(alert, 2);
    return alert;
  }

  // Pauses the alert through the operator endpoint, once a turn the server may be running ended,
  // and returns where it stands.
  private static long pausedAt(EventSubscription alert) {
    String key = alert.getId().toString();
    EventConsumers.pause(key);
    EventConsumers.awaitNotRunning(key);
    return EventConsumers.position(alert.getId());
  }

  private static void awaitRelevantUnprocessed(EventSubscription alert, long count) {
    Awaitility.await(count + " events of the test's tables waiting for " + alert.getName())
        .atMost(RECORDED_WITHIN)
        .pollInterval(Duration.ofMillis(500))
        .until(
            () ->
                AlertTrail.diagnostics(alert.getId(), ONE_ROW_PAGE)
                    .getRelevantUnprocessedEventsCount(),
            waiting -> waiting == count);
  }

  private static EventsRecord awaitFirstReport(EventSubscription alert) {
    return Awaitility.await("the first run of " + alert.getName() + " to report")
        .atMost(RECORDED_WITHIN)
        .pollInterval(Duration.ofMillis(500))
        .until(
            () -> AlertTrail.eventsRecord(alert.getId()),
            record -> record.getSuccessfulEventsCount() > 0);
  }

  private static JsonNode diagnosticInfo(EventSubscription alert, String moreParameters) {
    return JsonUtils.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/events/subscriptions/id/"
                    + alert.getId()
                    + "/diagnosticInfo?limit="
                    + ONE_ROW_PAGE
                    + moreParameters,
                null,
                RequestOptions.builder().build()));
  }

  private static boolean processedEverything(EventSubscription alert) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/events/subscriptions/" + alert.getId() + "/processedEvents",
            null,
            Boolean.class);
  }

  private static List<Long> countsOf(EventsRecord record) {
    return List.of(
        record.getTotalEventsCount(),
        record.getSuccessfulEventsCount(),
        record.getFailedEventsCount(),
        record.getPendingEventsCount());
  }

  private static EventSubscription webhookAlert(
      TestNamespace ns,
      AlertScope scope,
      String name,
      String className,
      RecordingReceiver receiver) {
    return scopedAlert(
        ns,
        scope,
        name,
        className,
        List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))));
  }

  private static EventSubscription scopedAlert(
      TestNamespace ns,
      AlertScope scope,
      String name,
      String className,
      List<SubscriptionDestination> destinations) {
    return AlertFixtures.tableAlertScopedTo(ns, name, className, destinations, scope.fqn());
  }
}
