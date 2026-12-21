package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.AlertSchedulingInfo;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.api.events.EventsRecord;
import org.openmetadata.schema.entity.events.AlertEventInProgress;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.AlertDiagnostics;
import org.openmetadata.service.events.consumer.ConsumerJob;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.events.consumer.schedule.EventSubscriptionScheduler;

/**
 * What one tick records, for the cases today's code could not reach. Each alert matches only the
 * test's own table, so what it records is about the test's own events. The cases that depend on
 * the very next events after an alert's position live in {@link InterruptedTickIT}, and the count
 * of every unread event in {@link DiagnosticBacklogIT}.
 *
 * <p>Its alerts send while it runs, and the webhook secrets migration encrypts their endpoints
 * again, so the class holds {@link SharedResourceLocks#WEBHOOK_SECRETS_MIGRATION} for reading.
 */
@ResourceLock(value = SharedResourceLocks.WEBHOOK_SECRETS_MIGRATION, mode = ResourceAccessMode.READ)
@ExtendWith(TestNamespaceExtension.class)
class AlertTickOutcomesIT {

  private static final int EVERY_ROW = 100;

  @Test
  void twoFailingDestinationsAreBothNamed(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/webhook", 500);
      receiver.answer("/slack", 503);
      String table = ns.prefix("orders");
      EventSubscription alert =
          AlertFixtures.tableAlert(
              ns,
              "two_failing",
              null,
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/webhook")),
                  AlertFixtures.external(SLACK, receiver.url("/slack"))),
              table);
      QuietAlert.awaitScheduledTickIsOver(alert);

      DirectTick.runUntilPast(
          alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table).subList(0, 1)));

      List<FailedEventResponse> failures = failuresOf(alert);
      assertEquals(1, failures.size(), "one failure row per event and alert");
      String reason = failures.getFirst().getReason();
      assertTrue(reason.contains("Webhook") && reason.contains("Slack"), reason);
    }
  }

  @Test
  void eventWithDeliveredAndFailureRowsCountsOnce(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/slack", 500);
      String table = ns.prefix("orders");
      EventSubscription alert =
          AlertFixtures.tableAlert(
              ns,
              "partly_failed",
              null,
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/webhook")),
                  AlertFixtures.external(SLACK, receiver.url("/slack"))),
              table);
      QuietAlert.awaitScheduledTickIsOver(alert);

      DirectTick.runUntilPast(
          alert, FixtureEvents.insert(FixtureEvents.ownTableEvents(table).subList(0, 1)));

      EventsRecord record = AlertDiagnostics.eventsRecord(alert.getId());
      assertEquals(1, record.getSuccessfulEventsCount());
      assertEquals(1, record.getFailedEventsCount());
      assertEquals(1, record.getTotalEventsCount() - record.getPendingEventsCount());
    }
  }

  // The reader points the alert past the batch before parsing it; an Error while it is read must
  // not leave the position there, or every event in the batch would be skipped unsent.
  @Test
  void aTickThatDiesOfAnErrorWhileReadingSkipsNoEvent(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert =
          webhookAlert(ns, "dies_while_reading", ErrorThrowingConsumer.ID, receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      // Caught up first, so the read that dies holds the test's events rather than older ones.
      DirectTick.catchUp(alert);
      List<String> events = FixtureEvents.ownTableEvents(table).subList(0, 2);
      ErrorThrowingConsumer.failReads(alert.getId(), 1);
      try {
        long inserted = FixtureEvents.insert(events);

        assertEquals(1, tickCountingErrors(alert), "the first read dies of an Error");
        DirectTick.runUntilPast(alert, inserted);

        assertEquals(events.size(), receiver.received().size(), "no event was skipped");
        assertTrue(failuresOf(alert).isEmpty());
      } finally {
        ErrorThrowingConsumer.cure(alert.getId());
      }
    }
  }

  static int tickCountingErrors(EventSubscription alert) {
    int errors = 0;
    try {
      DirectTick.run(alert);
    } catch (OutOfMemoryError simulated) {
      errors = 1;
    }
    return errors;
  }

  // A tick whose commit fails came back all the same: only one that never does was interrupted.
  @Test
  void aTickWhoseCommitFailsIsNotInterrupted(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert =
          webhookAlert(ns, "commit_fails", FailingCommitConsumer.ID, receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      FixtureEvents.insert(FixtureEvents.ownTableEvents(table).subList(0, 1));

      tickWhoseCommitFails(alert);

      assertNull(
          AlertFixtures.dao()
              .getSubscriberExtension(alert.getId().toString(), LedgerKeys.IN_PROGRESS));
    }
  }

  @Test
  void failedCommitsNeverSetAnEventAside(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert =
          webhookAlert(ns, "commit_recovers", FailingCommitConsumer.ID, receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      noteInterruptedTicks(alert, 5);
      long inserted = FixtureEvents.insert(FixtureEvents.ownTableEvents(table).subList(0, 1));

      tickWhoseCommitFails(alert);
      DirectTick.runUntilPast(alert, inserted);

      assertTrue(failuresOf(alert).isEmpty(), "nothing is set aside as interrupted");
    }
  }

  @Test
  void schedulingEndpointAnswersWithTriggerStateAndLag(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert = webhookAlert(ns, "scheduling", null, receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      FixtureEvents.insert(FixtureEvents.ownTableEvents(table));

      String body =
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  "/v1/events/subscriptions/id/" + alert.getId() + "/scheduling",
                  null,
                  RequestOptions.builder().build());

      JsonNode answer = JsonUtils.readTree(body);
      assertEquals("NORMAL", answer.get("triggerState").asText());
      assertEquals(ConsumerJob.class.getName(), answer.get("jobClass").asText());
      assertTrue(answer.get("lag").asLong() >= 3);
    }
  }

  // A consumer that makes its own work reads no change events: its counters say what it handled,
  // and the change events after its position are none of its backlog.
  @Test
  void selfDrivenAlertReportsWhatItDeliveredAndNoBacklog(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert =
          webhookAlert(ns, "self_driven", ReportingConsumer.ID, receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      FixtureEvents.insert(FixtureEvents.ownTableEvents(table));
      ReportingConsumer.reportOnNextTick(alert.getId(), 2, 1);
      DirectTick.run(alert);

      EventsRecord record = AlertDiagnostics.eventsRecord(alert.getId());
      assertEquals(List.of(3L, 2L, 1L, 0L), countsOf(record));
      EventSubscriptionDiagnosticInfo diagnostics =
          AlertDiagnostics.diagnosticInfo(alert.getId(), EVERY_ROW, 0, false);
      assertEquals(2L, diagnostics.getSuccessfulEventsCount());
      assertEquals(1L, diagnostics.getFailedEventsCount());
      assertEquals(0L, diagnostics.getTotalUnprocessedEventsCount());
      assertEquals(0L, diagnostics.getRelevantUnprocessedEventsCount());
      assertTrue(diagnostics.getHasProcessedAllEvents());
      assertTrue(diagnostics.getTotalUnprocessedEventsList().isEmpty());
      assertTrue(
          EventSubscriptionScheduler.getInstance()
              .checkIfPublisherPublishedAllEvents(alert.getId()));
    }
  }

  @Test
  void schedulingOfASelfDrivenAlertShowsNoLag(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert =
          webhookAlert(ns, "self_driven_scheduling", ReportingConsumer.ID, receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      FixtureEvents.insert(FixtureEvents.ownTableEvents(table));

      AlertSchedulingInfo answer =
          EventSubscriptionScheduler.getInstance().getSchedulingInfo(alert.getId());

      assertEquals(0L, answer.getLag());
      assertEquals(answer.getLatestOffset(), answer.getCurrentOffset());
    }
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
      String name,
      String className,
      RecordingReceiver receiver,
      String tableFqn) {
    return AlertFixtures.tableAlert(
        ns,
        name,
        className,
        List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))),
        tableFqn);
  }

  // The failure is the commit's, and it still reaches the caller.
  private static void tickWhoseCommitFails(EventSubscription alert) {
    FailingCommitConsumer.fail(alert.getId());
    try {
      assertThrows(IllegalStateException.class, () -> DirectTick.run(alert));
    } finally {
      FailingCommitConsumer.recover(alert.getId());
    }
  }

  static void noteInterruptedTicks(EventSubscription alert, int attempts) {
    AlertEventInProgress note =
        new AlertEventInProgress()
            .withOffset(positionOf(alert))
            .withAttempts(attempts)
            .withTimestamp(System.currentTimeMillis());
    AlertFixtures.dao()
        .upsertSubscriberExtension(
            alert.getId().toString(),
            LedgerKeys.IN_PROGRESS,
            "alertEventInProgress",
            JsonUtils.pojoToJson(note));
  }

  static long positionOf(EventSubscription alert) {
    return AlertFixtures.offsetOf(alert.getId());
  }

  static List<FailedEventResponse> failuresOf(EventSubscription alert) {
    return Entity.getCollectionDAO()
        .changeEventDAO()
        .listFailedEventsById(alert.getId().toString(), EVERY_ROW, 0);
  }
}
