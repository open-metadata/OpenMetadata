package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.exception.TaskStateConflictException;

class TaskResolutionScopeTest {

  @Test
  void aCloseOutsideAResolutionIsNotDeferred() {
    final AtomicInteger closes = new AtomicInteger();
    assertFalse(TaskResolutionScope.deferClose(UUID.randomUUID(), closes::incrementAndGet));
    assertEquals(0, closes.get());
  }

  @Test
  void aCloseDuringTheResolutionRunsOnlyWhenTheResolutionEnds() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.deferClose(taskId, closes::incrementAndGet));
      assertEquals(0, closes.get());
    }
    assertEquals(1, closes.get());
    assertFalse(TaskResolutionScope.deferClose(taskId, closes::incrementAndGet));
  }

  @Test
  void aResolutionThatFailsStillRunsTheDeferredClose() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    assertThrows(
        IllegalStateException.class,
        () -> {
          try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
            TaskResolutionScope.deferClose(taskId, closes::incrementAndGet);
            throw new IllegalStateException("applying the resolution failed");
          }
        });
    assertEquals(1, closes.get());
  }

  @Test
  void onlyTheTaskBeingResolvedIsDeferred() {
    final UUID taskId = UUID.randomUUID();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertFalse(TaskResolutionScope.deferClose(UUID.randomUUID(), () -> {}));
    }
    assertFalse(TaskResolutionScope.deferClose(taskId, () -> {}));
  }

  @Test
  void aTaskIsBeingResolvedOnlyWhileAResolutionHoldsIt() {
    final UUID taskId = UUID.randomUUID();
    assertFalse(TaskResolutionScope.isResolving(taskId));
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.isResolving(taskId));
      assertFalse(TaskResolutionScope.isResolving(UUID.randomUUID()));
    }
    assertFalse(TaskResolutionScope.isResolving(taskId));
  }

  @Test
  void theLatestDeferredCloseIsTheOneThatRuns() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger first = new AtomicInteger();
    final AtomicInteger second = new AtomicInteger();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      TaskResolutionScope.deferClose(taskId, first::incrementAndGet);
      TaskResolutionScope.deferClose(taskId, second::incrementAndGet);
    }
    assertEquals(0, first.get());
    assertEquals(1, second.get());
  }

  @Test
  void aNestedScopeForTheSameTaskLeavesTheCloseToTheOuterOne() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    try (TaskResolutionScope outer = TaskResolutionScope.open(taskId)) {
      try (TaskResolutionScope inner = TaskResolutionScope.open(taskId)) {
        TaskResolutionScope.deferClose(taskId, closes::incrementAndGet);
      }
      assertEquals(0, closes.get());
      assertTrue(TaskResolutionScope.deferClose(taskId, closes::incrementAndGet));
    }
    assertEquals(1, closes.get());
  }

  @Test
  void overlappingResolutionsOfOneTaskCloseItOnlyAfterTheLastEnds() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    final TaskResolutionScope firstVote =
        CompletableFuture.supplyAsync(() -> TaskResolutionScope.open(taskId)).join();
    try (TaskResolutionScope decidingVote = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.deferClose(taskId, closes::incrementAndGet));
      CompletableFuture.runAsync(firstVote::close).join();
      assertEquals(0, closes.get());
      assertTrue(TaskResolutionScope.deferClose(taskId, closes::incrementAndGet));
    }
    assertEquals(1, closes.get());
    assertFalse(TaskResolutionScope.deferClose(taskId, closes::incrementAndGet));
  }

  @Test
  void aCloseFromAnotherThreadDuringTheResolutionIsDeferredToo() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(
          CompletableFuture.supplyAsync(
                  () -> TaskResolutionScope.deferClose(taskId, closes::incrementAndGet))
              .join());
      assertEquals(0, closes.get());
    }
    assertEquals(1, closes.get());
  }

  @Test
  void aFailingDeferredCloseDoesNotReplaceTheResolutionResult() {
    final UUID taskId = UUID.randomUUID();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      TaskResolutionScope.deferClose(
          taskId,
          () -> {
            throw new IllegalStateException("the task could not be closed");
          });
    }
    assertFalse(TaskResolutionScope.deferClose(taskId, () -> {}));
  }

  @Test
  void aResolutionStartingWhileANewerRunSupersedesTheTaskIsRefused() {
    final UUID taskId = UUID.randomUUID();
    final AtomicBoolean refused = new AtomicBoolean();
    TaskResolutionScope.supersede(
        taskId,
        Duration.ofSeconds(5),
        () -> {
          assertFalse(TaskResolutionScope.isResolving(taskId));
          assertFalse(TaskResolutionScope.deferClose(taskId, () -> {}));
          refused.set(
              CompletableFuture.supplyAsync(() -> opensAScope(taskId)).join() == Boolean.FALSE);
        });
    assertTrue(refused.get());
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.isResolving(taskId));
    }
  }

  @Test
  void aSupersedeRunsOnlyAfterTheResolutionInProgressEnds() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final AtomicBoolean resolutionEnded = new AtomicBoolean();
    final AtomicBoolean supersededAfterIt = new AtomicBoolean();
    final CountDownLatch supersedeWaiting = new CountDownLatch(1);
    final CompletableFuture<Void> supersede;
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      supersede =
          CompletableFuture.runAsync(
              () -> {
                supersedeWaiting.countDown();
                TaskResolutionScope.supersede(
                    taskId,
                    Duration.ofSeconds(10),
                    () -> supersededAfterIt.set(resolutionEnded.get()));
              });
      assertTrue(supersedeWaiting.await(5, TimeUnit.SECONDS));
      resolutionEnded.set(true);
    }
    supersede.get(10, TimeUnit.SECONDS);
    assertTrue(supersededAfterIt.get());
  }

  @Test
  void aSupersedeGivesUpWhenTheResolutionOutlastsItsWait() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger supersedes = new AtomicInteger();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertThrows(
          TaskStateConflictException.class,
          () -> TaskResolutionScope.supersede(taskId, Duration.ZERO, supersedes::incrementAndGet));
      assertTrue(TaskResolutionScope.isResolving(taskId));
    }
    assertEquals(0, supersedes.get());
  }

  private static Boolean opensAScope(final UUID taskId) {
    boolean opened;
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      opened = true;
    } catch (TaskStateConflictException e) {
      opened = false;
    }
    return opened;
  }
}
