package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.ServerStopping;
import org.quartz.JobExecutionContext;
import org.quartz.SchedulerException;
import org.quartz.Trigger;

/**
 * What happens to an alert while one of its ticks is running. The tick keeps no state of its own
 * in the job, so nothing it writes at the end can undo what a user did in the meantime.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class AlertRunningTickIT {

  @Test
  void editDuringRunningTickIsKept(TestNamespace ns) throws Exception {
    try (HeldTick held = HeldTick.of(ns, "edit_during_tick")) {
      AlertFixtures.repository()
          .createOrUpdate(null, held.stored().withDescription("edited while running"), "admin");

      held.finish();

      assertEquals("edited while running", held.stored().getDescription());
    }
  }

  // An edit schedules the alert to run at once. When a scheduled tick is running, that run waits
  // for it, and the end of the tick must leave it due rather than push it a poll interval away.
  @Test
  void editDuringScheduledTickStillRunsAtOnce(TestNamespace ns) throws Exception {
    EventSubscription alert =
        AlertFixtures.tableAlert(
            ns,
            "edit_during_scheduled_tick",
            LatchedConsumer.ID,
            List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused")));
    QuietAlert.awaitScheduledTickIsOver(alert);
    LatchedConsumer.Gate gate = LatchedConsumer.arm(alert.getId());
    try {
      FixtureEvents.insert(FixtureEvents.tableEvents());
      describe(alert, "the edit that runs the alert at once");
      assertTrue(gate.awaitReached(), "the scheduled tick never reached the point where it sends");
      describe(alert, "the edit made while that tick is held");

      gate.open();
      awaitNoTickRunning(alert);

      Trigger trigger =
          AlertFixtures.scheduler().getTrigger(AlertFixtures.triggerKey(alert.getId()));
      assertTrue(
          trigger.getPreviousFireTime() != null
              || trigger.getNextFireTime().getTime() <= System.currentTimeMillis(),
          "the edit's run was pushed to " + trigger.getNextFireTime());
    } finally {
      LatchedConsumer.disarm(alert.getId());
    }
  }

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

  @Test
  void skipBacklogDuringRunningTickIsKept(TestNamespace ns) throws Exception {
    try (HeldTick held = HeldTick.of(ns, "skip_during_tick")) {
      EventSubscriptionOffset skipped =
          AlertFixtures.repository().syncEventSubscriptionOffset(held.alert.getName());

      held.finish();

      EventSubscriptionOffset afterwards =
          JsonUtils.readValue(
              AlertFixtures.position(held.alert.getId()), EventSubscriptionOffset.class);
      assertEquals(skipped.getCurrentOffset(), afterwards.getCurrentOffset());
      assertEquals(skipped.getStartingTimestamp(), afterwards.getStartingTimestamp());
    }
  }

  @Test
  void reenableDuringTickIsKept(TestNamespace ns) throws Exception {
    try (HeldTick held = HeldTick.of(ns, "reenable_during_tick")) {
      AlertFixtures.repository().createOrUpdate(null, held.stored().withEnabled(false), "admin");
      AlertFixtures.repository().createOrUpdate(null, held.stored().withEnabled(true), "admin");

      held.finish();

      assertTrue(held.stored().getEnabled());
      assertTrue(AlertFixtures.jobExists(held.alert.getId()));
    }
  }

  @Test
  void deletedAlertDuringTickLeavesNoRows(TestNamespace ns) throws Exception {
    try (HeldTick held = HeldTick.of(ns, "delete_during_tick")) {
      UUID alertId = held.alert.getId();
      AlertFixtures.repository().delete("admin", alertId, true, true);

      held.finish();

      Awaitility.await("the job of the deleted alert to be gone")
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(() -> assertFalse(AlertFixtures.jobExists(alertId)));
      assertNull(AlertFixtures.position(alertId));
      assertEquals(0, AlertFixtures.dao().getSuccessfulRecordCount(alertId.toString()));
      assertEquals(
          0, Entity.getCollectionDAO().changeEventDAO().countFailedEvents(alertId.toString()));
    }
  }

  // Every job is stored with the consumer job. The consumer that runs is the one the alert's row
  // names, by its registered id.
  @Test
  void theConsumerJobRunsTheNamedConsumer(TestNamespace ns) throws Exception {
    try (HeldTick held = HeldTick.of(ns, "named_consumer")) {
      assertTrue(held.reachedTheNamedConsumer, "DirectTick always runs the consumer job");
      held.finish();
    }
  }

  private static void describe(EventSubscription alert, String description) {
    String patch =
        JsonUtils.pojoToJson(
            List.of(Map.of("op", "add", "path", "/description", "value", description)));
    SdkClients.adminClient().eventSubscriptions().patch(alert.getId(), JsonUtils.readTree(patch));
  }

  private static void awaitNoTickRunning(EventSubscription alert) {
    String jobName = alert.getId().toString();
    Awaitility.await("the held tick of " + alert.getName() + " to end")
        .atMost(Duration.ofSeconds(60))
        .until(() -> !isRunning(jobName));
  }

  private static boolean isRunning(String jobName) throws SchedulerException {
    boolean running = false;
    for (JobExecutionContext context : AlertFixtures.scheduler().getCurrentlyExecutingJobs()) {
      running = running || jobName.equals(context.getJobDetail().getKey().getName());
    }
    return running;
  }

  /** An alert whose tick is running and held just before it sends. */
  private static final class HeldTick implements AutoCloseable {
    private final EventSubscription alert;
    private final LatchedConsumer.Gate gate;
    private final long openedAt;
    private final Thread tick;
    private final boolean reachedTheNamedConsumer;

    private HeldTick(EventSubscription alert) throws InterruptedException {
      this.alert = alert;
      QuietAlert.settle(alert);
      this.openedAt = AlertFixtures.offsetOf(alert.getId());
      this.gate = LatchedConsumer.arm(alert.getId());
      FixtureEvents.insert(FixtureEvents.tableEvents());
      this.tick = new Thread(() -> DirectTick.run(alert), "held-tick");
      tick.start();
      this.reachedTheNamedConsumer = gate.awaitReached();
      assertTrue(reachedTheNamedConsumer, "the tick never reached the point where it sends");
    }

    static HeldTick of(TestNamespace ns, String name) throws InterruptedException {
      return new HeldTick(
          AlertFixtures.tableAlert(
              ns,
              name,
              LatchedConsumer.ID,
              List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused"))));
    }

    EventSubscription stored() {
      return AlertFixtures.stored(alert.getId());
    }

    void finish() throws InterruptedException {
      gate.open();
      tick.join(Duration.ofSeconds(60).toMillis());
      assertFalse(tick.isAlive(), "the held tick did not finish");
    }

    @Override
    public void close() {
      LatchedConsumer.disarm(alert.getId());
    }
  }
}
