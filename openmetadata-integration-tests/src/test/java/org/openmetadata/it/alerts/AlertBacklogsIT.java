package org.openmetadata.it.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.tests.alerts.AlertFixtures;
import org.openmetadata.it.tests.alerts.RecordingReceiver;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.AlertBacklogs;
import org.openmetadata.service.alerting.AlertBacklogs.Backlog;

/**
 * The upgrade preflight's list of alerts behind: an enabled alert with more unread change events
 * than the threshold is listed with its count, a disabled one never is, and skipping moves a listed
 * alert to the newest change, so once it runs again it sends what comes after and nothing from
 * before. An alert's backlog counts every event in the shared change event log after its position,
 * so its counts are lower bounds and the skip is judged by the alert's own tables.
 */
@ExtendWith(TestNamespaceExtension.class)
class AlertBacklogsIT {
  private static final int TABLES = 3;
  // A threshold no number of other tests' events written meanwhile can reach.
  private static final long FAR_ABOVE = 1_000_000;
  private static final String SWITCH_OFF =
      "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":false}]";

  private RecordingReceiver receiver;

  @BeforeEach
  void start() throws Exception {
    receiver = new RecordingReceiver();
  }

  @AfterEach
  void stop() {
    receiver.close();
  }

  // Other work on the server keeps writing change events, so every count here is a lower bound and
  // the skip is judged by what the alert does with its own tables.
  @Test
  void anAlertBehindIsListedWithItsBacklogAndSkippingLeavesItNothingToSend(TestNamespace ns) {
    EventSubscription alert = pausedAlert(ns, "behind");
    DatabaseSchema schema = schemaOf(ns);
    List<Table> skipped = writeTables(ns, alert, schema, "t", TABLES);

    Backlog listed = backlogOf(alert.getId(), TABLES - 1).orElseThrow();
    assertTrue(listed.unread() >= TABLES, "every table written is unread: " + listed.unread());
    assertTrue(
        backlogOf(alert.getId(), listed.unread() + FAR_ABOVE).isEmpty(),
        "listed only above the threshold");

    long headBefore = newest(alert);
    AlertBacklogs.skip(List.of(listed));
    long headAfter = newest(alert);

    long position = AlertFixtures.offsetOf(alert.getId());
    assertTrue(
        headBefore <= position && position <= headAfter,
        "moved to the newest change, between "
            + headBefore
            + " and "
            + headAfter
            + ": "
            + position);

    EventConsumers.resume(alert.getId().toString());
    Table sentAfter = writeTables(ns, alert, schema, "after", 1).getFirst();
    AlertTrail.awaitOnRecord(alert.getId(), sentAfter.getId());
    // The alert reads in offset order, so once the later table is on record nothing older is left.
    assertEquals(1, sendsAbout(sentAfter), "the table written after the skip is sent");
    assertEquals(
        List.of(),
        skipped.stream().filter(table -> sendsAbout(table) > 0).map(Table::getName).toList(),
        "nothing written before the skip is sent");
  }

  @Test
  void aDisabledAlertIsNeverListed(TestNamespace ns) {
    EventSubscription alert = pausedAlert(ns, "disabled");
    writeTables(ns, alert, schemaOf(ns), "t", TABLES);
    SdkClients.adminClient()
        .eventSubscriptions()
        .patch(alert.getId(), JsonUtils.readTree(SWITCH_OFF));

    assertTrue(backlogOf(alert.getId(), 0).isEmpty(), "a disabled alert is not listed");
  }

  // Paused through the operator endpoint, with no turn of it running, so the server's runtime
  // leaves the test's events unread.
  private EventSubscription pausedAlert(TestNamespace ns, String name) {
    EventSubscription alert =
        AlertFixtures.tableAlert(
            ns, name, "alert", List.of(AlertFixtures.external(WEBHOOK, receiver.url("/" + name))));
    EventConsumers.pause(alert.getId().toString());
    EventConsumers.awaitNotRunning(alert.getId().toString());
    return AlertFixtures.stored(alert.getId());
  }

  private static Optional<Backlog> backlogOf(UUID alertId, long threshold) {
    return AlertBacklogs.above(threshold).stream()
        .filter(backlog -> backlog.alertId().equals(alertId))
        .findFirst();
  }

  private static DatabaseSchema schemaOf(TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(
        ns, DatabaseServiceTestFactory.createPostgres(ns));
  }

  private static List<Table> writeTables(
      TestNamespace ns, EventSubscription alert, DatabaseSchema schema, String prefix, int count) {
    long before = newest(alert);
    List<Table> tables =
        IntStream.range(0, count)
            .mapToObj(
                i ->
                    TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), prefix + i))
            .toList();
    Awaitility.await("the change events to be stored")
        .atMost(Duration.ofMinutes(1))
        .until(() -> newest(alert) - before >= count);
    return tables;
  }

  private long sendsAbout(Table table) {
    return receiver.received().stream()
        .filter(send -> send.body().contains(table.getId().toString()))
        .count();
  }

  // The newest change event, as the alert's scheduling view reads it.
  private static long newest(EventSubscription alert) {
    return AlertTrail.scheduling(alert.getId()).getLatestOffset();
  }
}
