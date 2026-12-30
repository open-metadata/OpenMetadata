package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class LocalReindexRegistryTest {

  @Test
  void aJobIsRunningHereOnlyWhileItsRegistrationIsOpen() {
    UUID jobId = UUID.randomUUID();

    try (LocalReindexRegistry.Registration running =
        LocalReindexRegistry.register(jobId, LocalReindexRegistry.Role.COORDINATOR)) {
      LocalReindexRegistry.Activity activity = LocalReindexRegistry.activity(jobId).orElseThrow();
      assertEquals(LocalReindexRegistry.Role.COORDINATOR, activity.role());
      assertTrue(activity.ownerAlive());
    }

    assertTrue(LocalReindexRegistry.activity(jobId).isEmpty());
  }

  @Test
  void closingAnOlderRunsRegistrationKeepsTheNewerOne() {
    UUID jobId = UUID.randomUUID();
    LocalReindexRegistry.Registration older =
        LocalReindexRegistry.register(jobId, LocalReindexRegistry.Role.PARTICIPANT);

    try (LocalReindexRegistry.Registration newer =
        LocalReindexRegistry.register(jobId, LocalReindexRegistry.Role.COORDINATOR)) {
      older.close();
      older.close();

      assertEquals(
          LocalReindexRegistry.Role.COORDINATOR,
          LocalReindexRegistry.activity(jobId).orElseThrow().role());
    }
  }

  @Test
  void progressIsRecordedOnlyForJobsRunningHere() {
    UUID jobId = UUID.randomUUID();
    LocalReindexRegistry.recordProgressAt(jobId, 42L);
    assertTrue(LocalReindexRegistry.activity(jobId).isEmpty());

    try (LocalReindexRegistry.Registration running =
        LocalReindexRegistry.register(jobId, LocalReindexRegistry.Role.COORDINATOR)) {
      LocalReindexRegistry.recordProgressAt(jobId, 42L);
      assertEquals(42L, LocalReindexRegistry.activity(jobId).orElseThrow().lastProgressAt());
    }
  }

  @Test
  void aStallIsReportedAtMostOncePerInterval() {
    UUID jobId = UUID.randomUUID();
    try (LocalReindexRegistry.Registration running =
        LocalReindexRegistry.register(jobId, LocalReindexRegistry.Role.COORDINATOR)) {
      assertTrue(LocalReindexRegistry.claimStallWarning(jobId, 1_000L, 600_000L));
      assertFalse(LocalReindexRegistry.claimStallWarning(jobId, 300_000L, 600_000L));
      assertTrue(LocalReindexRegistry.claimStallWarning(jobId, 601_000L, 600_000L));
    }
    assertFalse(LocalReindexRegistry.claimStallWarning(jobId, 2_000_000L, 600_000L));
  }

  @Test
  void theStallReportShowsWhereTheWatchedHeartbeatThreadsAreWaiting() throws Exception {
    UUID jobId = UUID.randomUUID();
    CountDownLatch release = new CountDownLatch(1);
    Thread heartbeat =
        Thread.ofVirtual().name("reindex-lock-refresh-test").start(() -> awaitQuietly(release));

    try (LocalReindexRegistry.Registration running =
        LocalReindexRegistry.register(jobId, LocalReindexRegistry.Role.COORDINATOR)) {
      LocalReindexRegistry.watchHeartbeatThreads(jobId, heartbeat, null);
      waitUntilParked(heartbeat);

      String report = LocalReindexRegistry.describeHeartbeatThreads(jobId, 12);

      assertTrue(report.contains("reindex-lock-refresh-test"), report);
      assertTrue(report.contains("awaitQuietly"), report);
    } finally {
      release.countDown();
      heartbeat.join();
    }
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void waitUntilParked(Thread thread) {
    await().atMost(Duration.ofSeconds(5)).until(() -> thread.getState() == Thread.State.WAITING);
  }
}
