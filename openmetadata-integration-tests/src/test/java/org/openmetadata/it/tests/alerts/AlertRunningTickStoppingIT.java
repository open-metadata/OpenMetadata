package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.service.events.consumer.ServerStopping;
import org.quartz.Trigger;

/**
 * A tick that is running when the server is asked to stop. The stopping flag is one per JVM: every
 * alert tick and every other job's interruption check reads it, so raising it cannot be scoped to
 * one test.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class AlertRunningTickStoppingIT {

  // A server that is asked to stop lets the event in progress finish, commits, and starts nothing.
  @Test
  void stoppingFlagEndsTickAfterCurrentEvent(TestNamespace ns) throws Exception {
    try (HeldTick held = HeldTick.of(ns, "stopping_during_tick")) {
      ServerStopping.set(true);

      held.finish();

      assertEquals(held.openedAt + 1, AlertFixtures.offsetOf(held.alert.getId()));
      assertEquals(
          Trigger.TriggerState.NORMAL,
          AlertFixtures.scheduler().getTriggerState(AlertFixtures.triggerKey(held.alert.getId())),
          "no run at once was asked for: the next server start carries on from the position");
    } finally {
      ServerStopping.set(false);
    }
  }
}
