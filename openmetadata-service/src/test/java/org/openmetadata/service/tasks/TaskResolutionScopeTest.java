package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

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
}
