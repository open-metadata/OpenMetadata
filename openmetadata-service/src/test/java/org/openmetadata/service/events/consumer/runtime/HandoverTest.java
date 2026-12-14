package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler.CheckIn;

/**
 * The rolling update rule: no turn starts while a server of the previous release has checked in
 * within 15 seconds, each check-in is counted once, and leftovers go only once those servers are
 * gone for a minute.
 */
class HandoverTest {
  private final FakeOldScheduler old = new FakeOldScheduler();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final Handover handover = new Handover(old, new MicrometerRuntimeEvents(registry));

  @ParameterizedTest(name = "an old server that checked in {0} s ago holds turns back: {1}")
  @CsvSource({"14, true", "16, false"})
  void noTurnStartsWhileAnOldServerHasCheckedInWithinFifteenSeconds(
      int secondsAgo, boolean waiting) {
    old.checkedIn("old-1", Duration.ofSeconds(secondsAgo));

    handover.refresh();

    assertEquals(waiting, handover.waiting(), "turns held back");
  }

  @Test
  void turnsResumeOnceNoOldServerChecksIn() {
    old.checkedIn("old-1", Duration.ofSeconds(1));
    handover.refresh();
    old.checkIns.clear();

    handover.refresh();

    assertFalse(handover.waiting(), "turns still held back with no old server checking in");
  }

  @Test
  void eachCheckInIsCountedOnceHoweverOftenItIsSeen() {
    old.checkedIn("old-1", Duration.ofSeconds(9));
    handover.refresh();
    handover.refresh();
    old.checkedIn("old-1", Duration.ofSeconds(2));
    old.checkedIn("old-2", Duration.ofSeconds(1));
    handover.refresh();

    assertEquals(
        3.0,
        registry.counter("consumer.old.scheduler.checkins").count(),
        "old-1 at two times and old-2 once");
  }

  @ParameterizedTest(name = "an old server that checked in {0} s ago leaves {1} sweeps done")
  @CsvSource({"59, 0", "61, 1"})
  void theJanitorWaitsUntilNoOldServerCheckedInForAMinute(int secondsAgo, int sweeps) {
    old.checkedIn("old-1", Duration.ofSeconds(secondsAgo));

    new QuartzLeftoverJanitor(old).sweep();

    assertEquals(sweeps, old.deletes, "sweeps that deleted the leftovers");
  }

  @Test
  void aSweepThatFailsIsTriedAgainNextTime() {
    QuartzLeftoverJanitor janitor = new QuartzLeftoverJanitor(old);
    old.failDeletes = true;
    janitor.sweep();
    old.failDeletes = false;
    janitor.sweep();

    assertEquals(1, old.deletes, "sweeps that deleted the leftovers");
  }

  /** The old scheduler's check-ins, each written some time before the database's now. */
  private static final class FakeOldScheduler implements OldScheduler {
    private static final long NOW_MILLIS = 1_000_000;
    private final List<CheckIn> checkIns = new ArrayList<>();
    private int deletes;
    private boolean failDeletes;

    void checkedIn(String server, Duration ago) {
      checkIns.removeIf(checkIn -> checkIn.server().equals(server));
      checkIns.add(new CheckIn(server, NOW_MILLIS - ago.toMillis()));
    }

    @Override
    public List<CheckIn> checkInsWithin(Duration age) {
      return checkIns.stream()
          .filter(checkIn -> NOW_MILLIS - checkIn.checkedInAt() <= age.toMillis())
          .toList();
    }

    @Override
    public int deleteLeftovers() {
      if (failDeletes) {
        throw new IllegalStateException("the database refused");
      }
      deletes++;
      return 3;
    }
  }
}
