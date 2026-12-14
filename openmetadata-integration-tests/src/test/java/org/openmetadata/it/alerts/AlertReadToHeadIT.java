package org.openmetadata.it.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.alerts.AlertFixtures;
import org.openmetadata.it.tests.alerts.RecordingReceiver;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * An alert whose backlog is longer than its batch sends every event of it, each once. The server's
 * runtime runs the alert, which lets through only the tables of the test's own schema. That one
 * turn reads batch after batch to the head is proven by the alert consumer's unit tests.
 */
@ExtendWith(TestNamespaceExtension.class)
class AlertReadToHeadIT {
  private static final int TABLES = 25;
  private static final String BATCH_OF_TEN =
      "[{\"op\":\"replace\",\"path\":\"/batchSize\",\"value\":10}]";
  private static final String PATH = "/to_head";

  @Test
  void everyEventOfABacklogLongerThanABatchIsSentOnce(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          AlertFixtures.tableAlertScopedTo(
              ns,
              "to_head",
              "alert",
              List.of(AlertFixtures.external(WEBHOOK, receiver.url(PATH))),
              scope.fqn());
      SdkClients.adminClient()
          .eventSubscriptions()
          .patch(alert.getId(), JsonUtils.readTree(BATCH_OF_TEN));

      IntStream.range(0, TABLES).forEach(index -> scope.table(ns, "t" + index));
      Awaitility.await("every table event on record as delivered")
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(1))
          .until(
              () -> AlertTrail.delivered(alert.getId()).size(), delivered -> delivered == TABLES);

      assertEquals(
          TABLES,
          receiver.received().stream().filter(send -> PATH.equals(send.path())).count(),
          "each table event sent once");
    }
  }
}
