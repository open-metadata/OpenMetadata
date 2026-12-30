package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DatabaseTaskLocksTest {

  @Test
  void aWaitUnderAMillisecondStillBoundsThePostgresLockTimeout() {
    assertEquals(1, DatabaseTaskLocks.wholeMillisRoundedUp(Duration.ofNanos(400_000)));
    assertEquals(0, DatabaseTaskLocks.wholeMillisRoundedUp(Duration.ZERO));
    assertEquals(30_000, DatabaseTaskLocks.wholeMillisRoundedUp(Duration.ofSeconds(30)));
  }

  @Test
  void aWaitUnderASecondStillWaitsOnMySql() {
    assertEquals(1, DatabaseTaskLocks.wholeSecondsRoundedUp(Duration.ofMillis(900)));
    assertEquals(0, DatabaseTaskLocks.wholeSecondsRoundedUp(Duration.ZERO));
    assertEquals(30, DatabaseTaskLocks.wholeSecondsRoundedUp(Duration.ofMillis(29_001)));
    assertEquals(30, DatabaseTaskLocks.wholeSecondsRoundedUp(Duration.ofSeconds(30)));
  }
}
