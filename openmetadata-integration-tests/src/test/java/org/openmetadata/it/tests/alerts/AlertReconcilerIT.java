package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.SharedResourceLocks;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.alerting.AlertingLifecycle;

/** What the reconciler must leave alone when it sweeps the rows of deleted alerts. */
@ResourceLock(value = SharedResourceLocks.ALERT_RECONCILER, mode = ResourceAccessMode.READ_WRITE)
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
