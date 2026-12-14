package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.service.alerting.AlertingLifecycle;

/** What the reconciler must leave alone when it sweeps the rows of deleted alerts. */
@Isolated
class AlertReconcilerIT {

  @Test
  void reconcilerLeavesOtherConsumersRowsAlone() {
    String someConsumer = UUID.randomUUID().toString();
    String ownKey = "creditAlert.lastEvaluatedTick";
    AlertFixtures.dao()
        .upsertSubscriberExtension(someConsumer, ownKey, "creditAlertTick", "{\"timestamp\":1}");

    AlertingLifecycle.getInstance().reconcileNow();

    assertNotNull(AlertFixtures.dao().getSubscriberExtension(someConsumer, ownKey));
    AlertFixtures.dao().deleteSubscriberExtension(someConsumer, ownKey);
  }
}
