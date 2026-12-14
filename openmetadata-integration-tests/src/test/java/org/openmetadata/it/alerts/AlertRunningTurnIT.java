package org.openmetadata.it.alerts;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.net.URLEncoder;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.alerts.AlertFixtures;
import org.openmetadata.it.tests.alerts.RecordingReceiver;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.events.EventSubscriptionService;

/**
 * What happens to an alert while a turn of it is in flight. The server's runtime runs the turn; the
 * receiver holds the turn's send while the test acts through the API, then lets it finish. The turn
 * keeps no state of its own, so nothing it writes at the end can undo what a user did meanwhile.
 * Each alert lets through only the tables of the test's own schema.
 */
@ExtendWith(TestNamespaceExtension.class)
class AlertRunningTurnIT {
  private static final String HELD = "/held";
  private static final String EDITED = "edited while running";
  private static final String DESCRIBE =
      "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"" + EDITED + "\"}]";
  private static final String SWITCH_OFF =
      "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":false}]";
  private static final String SWITCH_ON =
      "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":true}]";

  @Test
  void editDuringRunningTurnIsKept(TestNamespace ns) throws Exception {
    try (HeldTurn held = HeldTurn.of(ns, "edit_during_turn")) {
      alerts().patch(held.alertId(), JsonUtils.readTree(DESCRIBE));

      held.finish();

      assertEquals(
          EDITED, alerts().get(held.alertId()).getDescription(), "the edit made during the turn");
    }
  }

  // The alert is paused once the skip landed, so only the held turn can still move its position.
  @Test
  void skipBacklogDuringRunningTurnIsKept(TestNamespace ns) throws Exception {
    try (HeldTurn held = HeldTurn.of(ns, "skip_during_turn")) {
      EventSubscriptionOffset skipped = skipBacklog(held.alert);
      EventConsumers.pause(held.alertId().toString());

      held.finish();

      EventSubscriptionDiagnosticInfo after = AlertTrail.diagnostics(held.alertId(), 1);
      assertTrue(
          after.getCurrentOffset() >= skipped.getCurrentOffset(),
          "the turn's last commit did not move the position back before the skip: "
              + after.getCurrentOffset()
              + " against "
              + skipped.getCurrentOffset());
      assertEquals(
          skipped.getStartingOffset(),
          after.getStartingOffset(),
          "the skip's starting offset is kept");
    }
  }

  @Test
  void reenableDuringTurnIsKept(TestNamespace ns) throws Exception {
    try (HeldTurn held = HeldTurn.of(ns, "reenable_during_turn")) {
      alerts().patch(held.alertId(), JsonUtils.readTree(SWITCH_OFF));
      alerts().patch(held.alertId(), JsonUtils.readTree(SWITCH_ON));

      held.finish();

      assertTrue(alerts().get(held.alertId()).getEnabled(), "the alert is still enabled");
      EventConsumers.awaitListed(held.alertId());
    }
  }

  @Test
  void deletedAlertDuringTurnLeavesNoRows(TestNamespace ns) throws Exception {
    try (HeldTurn held = HeldTurn.of(ns, "delete_during_turn")) {
      UUID alertId = held.alertId();
      alerts().delete(alertId.toString(), Map.of("hardDelete", "true", "recursive", "true"));

      held.finish();

      Awaitility.await("the rows of the deleted alert to be gone")
          .atMost(Duration.ofSeconds(30))
          .until(() -> AlertTrail.rowsOf(alertId), rows -> rows == 0);
      assertEquals(0, AlertTrail.rowsOf(alertId), "no row of the deleted alert is left");
    }
  }

  private static EventSubscriptionOffset skipBacklog(EventSubscription alert) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/events/subscriptions/name/"
                + URLEncoder.encode(alert.getName(), UTF_8)
                + "/syncOffset",
            null,
            EventSubscriptionOffset.class);
  }

  private static EventSubscriptionService alerts() {
    return SdkClients.adminClient().eventSubscriptions();
  }

  /**
   * An alert whose turn the server runs, held at the receiver just as it sends the event of a
   * table the test created in the alert's scope.
   */
  private static final class HeldTurn implements AutoCloseable {
    private final RecordingReceiver receiver;
    private final RecordingReceiver.Gate gate;
    private final EventSubscription alert;

    private HeldTurn(
        RecordingReceiver receiver, RecordingReceiver.Gate gate, EventSubscription alert) {
      this.receiver = receiver;
      this.gate = gate;
      this.alert = alert;
    }

    static HeldTurn of(TestNamespace ns, String name) throws Exception {
      RecordingReceiver receiver = new RecordingReceiver();
      RecordingReceiver.Gate gate = receiver.hold(HELD);
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          AlertFixtures.tableAlertScopedTo(
              ns,
              name,
              null,
              List.of(AlertFixtures.external(WEBHOOK, receiver.url(HELD))),
              scope.fqn());
      scope.table(ns, name);
      boolean reached = gate.awaitReached();
      HeldTurn held = new HeldTurn(receiver, gate, alert);
      if (!reached) {
        held.close();
      }
      assertTrue(reached, "the server's turn of the alert never reached its send");
      return held;
    }

    UUID alertId() {
      return alert.getId();
    }

    void finish() {
      gate.open();
      EventConsumers.awaitNotRunning(alertId().toString());
    }

    @Override
    public void close() {
      gate.open();
      receiver.close();
    }
  }
}
