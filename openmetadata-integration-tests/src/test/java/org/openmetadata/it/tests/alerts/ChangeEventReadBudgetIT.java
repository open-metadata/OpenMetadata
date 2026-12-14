package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.TestTags;
import org.junit.jupiter.api.Tag;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.alerts.AlertScope;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.sdk.fluent.Tables;

/**
 * A page of an alert's unread events holds what one read may load, so large events cannot fill the
 * heap, and the count of them says when it stopped short. The alert lets through only the tables
 * of the test's own schema and is paused, so their events stay unread. That a read itself stops at
 * its byte budget is proven by the log reader's contract, on the in-memory reader and on the
 * database.
 *
 * <p>It runs in the global-state lane: its 15 MB of events sit in the log every alert's diagnostics
 * read, so another test's unread count read beside them would stop at the same budget.
 */
@ExtendWith(TestNamespaceExtension.class)
@Tag(TestTags.SERIAL)
class ChangeEventReadBudgetIT {

  private static final int FIVE_MEGABYTES = 5 * 1024 * 1024;
  private static final int EVERY_ROW = 1000;
  private static final List<Column> COLUMNS =
      List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT));

  // The page is newest first, so it holds the third table's event and leaves out the other two.
  // The count reads from the alert's position in one read of the same budget, so it cannot reach
  // the three and says it is a lower bound.
  @Test
  void diagnosticsListsLargeUnreadEventsOnlyUpToTheReadBudget(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          AlertFixtures.tableAlertScopedTo(
              ns,
              "read_budget_diagnostics",
              null,
              List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))),
              scope.fqn());
      QuietAlert.pause(alert);
      unreadLargeTable(ns, scope, alert, "large_first");
      unreadLargeTable(ns, scope, alert, "large_second");
      Table third = unreadLargeTable(ns, scope, alert, "large_third");

      EventSubscriptionDiagnosticInfo answer = AlertTrail.diagnostics(alert.getId(), EVERY_ROW);

      assertEquals(
          List.of(third.getId()),
          entitiesOf(answer.getRelevantUnprocessedEventsList()),
          "one 5 MB event per 8 MB read: " + answer.getRelevantUnprocessedEventsList());
      assertTrue(
          answer.getRelevantUnprocessedEventsCountIsLowerBound(),
          "the count says it stopped short: " + answer.getRelevantUnprocessedEventsCount());
    }
  }

  // A table whose created event carries a five megabyte description, once the event is written:
  // change events are written after the response, and the next large event must follow this one.
  private static Table unreadLargeTable(
      TestNamespace ns, AlertScope scope, EventSubscription alert, String name) {
    Table table =
        Tables.create()
            .name(ns.prefix(name))
            .inSchema(scope.fqn())
            .withDescription("x".repeat(FIVE_MEGABYTES))
            .withColumns(COLUMNS)
            .execute();
    Awaitility.await("the event of " + name + " unread by " + alert.getName())
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofMillis(500))
        .until(
            () ->
                entitiesOf(
                    AlertTrail.diagnostics(alert.getId(), EVERY_ROW)
                        .getRelevantUnprocessedEventsList()),
            listed -> listed.contains(table.getId()));
    return table;
  }

  private static List<UUID> entitiesOf(List<ChangeEvent> events) {
    return events.stream().map(ChangeEvent::getEntityId).toList();
  }
}
