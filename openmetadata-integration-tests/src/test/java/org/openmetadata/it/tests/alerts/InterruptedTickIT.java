package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.alerts.AlertTickOutcomesIT.failuresOf;
import static org.openmetadata.it.tests.alerts.AlertTickOutcomesIT.noteInterruptedTicks;
import static org.openmetadata.it.tests.alerts.AlertTickOutcomesIT.positionOf;
import static org.openmetadata.it.tests.alerts.AlertTickOutcomesIT.tickCountingErrors;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * A tick that never came back makes the next ones careful: they commit after every event, and the
 * event the interrupted ticks were on is set aside. Which event that is, and how far the position
 * moves after each one, are decided by the next rows of the change event stream every test on the
 * server writes to; they are the test's own only while nothing else writes to it.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class InterruptedTickIT {

  private static final int SET_ASIDE_AFTER_TICKS = 7;

  @Test
  void eventThatInterruptsSixTicksIsSetAside(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = webhookAlert(ns, "set_aside", null, receiver);
      QuietAlert.settle(alert);
      noteInterruptedTicks(alert, 6);

      FixtureEvents.insert(FixtureEvents.tableEvents().subList(0, 2));
      DirectTick.run(alert);

      assertEquals(1, receiver.received().size(), "the event after the one set aside is sent");
      List<FailedEventResponse> failures = failuresOf(alert);
      assertEquals(1, failures.size());
      assertTrue(failures.getFirst().getReason().contains("Interrupted repeatedly"));
    }
  }

  // A tick that dies of an Error, as an out-of-memory would, is an interrupted tick: the event it
  // was on is set aside after the same number of attempts as one whose tick never came back.
  @Test
  void anEventWhoseTickDiesOfAnErrorIsSetAsideAndTheNextIsSent(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          webhookAlert(ns, "dies_of_error", ErrorThrowingConsumer.ID, receiver);
      QuietAlert.settle(alert);
      List<String> events = FixtureEvents.tableEvents().subList(0, 2);
      ErrorThrowingConsumer.poison(alert.getId(), idOf(events.getFirst()));
      try {
        FixtureEvents.insert(events);

        int errors = 0;
        for (int tick = 0; tick < SET_ASIDE_AFTER_TICKS; tick++) {
          errors += tickCountingErrors(alert);
        }

        assertEquals(SET_ASIDE_AFTER_TICKS - 1, errors, "the last tick sets the event aside");
        assertEquals(1, receiver.received().size(), "the event after it is sent");
        List<FailedEventResponse> failures = failuresOf(alert);
        assertEquals(1, failures.size());
        assertTrue(failures.getFirst().getReason().contains("Interrupted repeatedly"));
      } finally {
        ErrorThrowingConsumer.cure(alert.getId());
      }
    }
  }

  @Test
  void interruptedTicksCommitAfterEveryEvent(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = webhookAlert(ns, "commit_each", LatchedConsumer.ID, receiver);
      QuietAlert.settle(alert);
      long openedAt = positionOf(alert);
      noteInterruptedTicks(alert, 3);
      LatchedConsumer.Gate beforeTheSecondEvent = LatchedConsumer.arm(alert.getId(), 2);
      try {
        FixtureEvents.insert(FixtureEvents.tableEvents().subList(0, 2));
        Thread tick = new Thread(() -> DirectTick.run(alert), "careful-tick");
        tick.start();
        assertTrue(beforeTheSecondEvent.awaitReached());

        assertEquals(openedAt + 1, positionOf(alert), "the first event is already committed");

        beforeTheSecondEvent.open();
        tick.join(60_000L);
      } finally {
        LatchedConsumer.disarm(alert.getId());
      }
      assertEquals(openedAt + 2, positionOf(alert));
    }
  }

  private static UUID idOf(String event) {
    return UUID.fromString(JsonUtils.readTree(event).get("id").asText());
  }

  private static EventSubscription webhookAlert(
      TestNamespace ns, String name, String className, RecordingReceiver receiver) {
    return AlertFixtures.tableAlert(
        ns, name, className, List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))));
  }
}
