package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.SLACK;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.alerts.AlertScope;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.service.Entity;

/**
 * A chat notification that would render past its budget fails alone; the next one is sent. The
 * server's runtime runs the alert, which lets through only the description changes of the tables
 * in the test's own schema: a changed description is what the notification renders.
 */
@ExtendWith(TestNamespaceExtension.class)
class ChatRenderBudgetIT {

  private static final int COLUMNS = 300;
  private static final int ROWS = 300;
  private static final int ONE_DAY_SECONDS = 86400;
  private static final String SLACK_PATH = "/slack";

  @Test
  void aDescriptionThatWouldRenderPastTheBudgetFailsAndTheNextEventIsSent(TestNamespace ns)
      throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert = updatesAlert(ns, scope, receiver.url(SLACK_PATH));
      Table lopsided = scope.table(ns, "lopsided");
      Table ordinary = scope.table(ns, "ordinary");

      AlertScope.describe(lopsided, lopsidedTable());
      AlertScope.describe(ordinary, "Customer orders, one row per order");
      AlertTrail.awaitOnRecord(alert.getId(), lopsided.getId());
      AlertTrail.awaitOnRecord(alert.getId(), ordinary.getId());

      List<FailedEventResponse> failures = AlertTrail.failures(alert.getId());
      assertEquals(1, failures.size(), "only the oversized notification fails: " + failures);
      FailedEventResponse failure = failures.getFirst();
      assertEquals(
          lopsided.getId(),
          failure.getChangeEvent().getEntityId(),
          "the failure is the lopsided table's");
      assertTrue(
          failure.getReason().contains("render budget"),
          "the reason names the render budget: " + failure.getReason());
      assertEquals(
          1L,
          receiver.received().stream().filter(send -> SLACK_PATH.equals(send.path())).count(),
          "the ordinary table's notification is still sent");
    }
  }

  // One wide row over many one-cell rows: every row is padded to the widest one.
  private static String lopsidedTable() {
    return "<table><tr>"
        + "<td>x</td>".repeat(COLUMNS)
        + "</tr>"
        + "<tr><td>y</td></tr>".repeat(ROWS)
        + "</table>";
  }

  private static EventSubscription updatesAlert(
      TestNamespace ns, AlertScope scope, String endpoint) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("render_budget"))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(
                new AlertFilteringInput()
                    .withFilters(
                        List.of(
                            filter("filterByFqn", "fqnList", scope.fqn()),
                            filter("filterByEventType", "eventTypeList", "entityUpdated"))))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(List.of(AlertFixtures.external(SLACK, endpoint)));
    return SdkClients.adminClient().eventSubscriptions().create(request);
  }

  private static ArgumentsInput filter(String name, String argument, String value) {
    return new ArgumentsInput()
        .withName(name)
        .withEffect(Effect.INCLUDE)
        .withArguments(List.of(new Argument().withName(argument).withInput(List.of(value))));
  }
}
