package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.exception.TaskStateConflictException;

class TaskResolutionScopeTest {
  private final SharedLocks sharedLocks = new SharedLocks();

  @BeforeEach
  void shareLocksWithOtherServers() {
    TaskResolutionScope.useTaskLocks(sharedLocks);
  }

  @AfterEach
  void standAlone() {
    TaskResolutionScope.useTaskLocks(TaskLocks.THIS_SERVER_ONLY);
  }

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
  void everyCloseDeferredDuringTheResolutionRunsInTheOrderItWasDeferred() {
    final UUID taskId = UUID.randomUUID();
    final List<String> closes = new CopyOnWriteArrayList<>();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      TaskResolutionScope.deferClose(taskId, () -> closes.add("status change"));
      TaskResolutionScope.deferClose(taskId, () -> closes.add("supersede"));
    }
    assertEquals(List.of("status change", "supersede"), closes);
  }

  @Test
  void aDeferredCloseThatFailsDoesNotStopTheOnesAfterIt() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      TaskResolutionScope.deferClose(
          taskId,
          () -> {
            throw new IllegalStateException("task repository unavailable");
          });
      TaskResolutionScope.deferClose(taskId, closes::incrementAndGet);
    }
    assertEquals(1, closes.get());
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
    // Each close deferred in either scope runs once, both after the outer one ends.
    assertEquals(2, closes.get());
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
    assertEquals(2, closes.get());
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
  void aResolutionStartingWhileACloseHoldsTheTaskIsRefused() {
    final UUID taskId = UUID.randomUUID();
    final AtomicBoolean refused = new AtomicBoolean();
    final boolean closed =
        TaskResolutionScope.holdExclusively(
            taskId,
            () -> {
              assertFalse(TaskResolutionScope.isResolving(taskId));
              assertFalse(TaskResolutionScope.deferClose(taskId, () -> {}));
              refused.set(
                  CompletableFuture.supplyAsync(() -> opensAScope(taskId)).join() == Boolean.FALSE);
            });
    assertTrue(closed);
    assertTrue(refused.get());
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.isResolving(taskId));
    }
  }

  @Test
  void aCloseRunsOnlyAfterTheResolutionInProgressEnds() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final AtomicBoolean resolutionEnded = new AtomicBoolean();
    final AtomicBoolean closedAfterIt = new AtomicBoolean();
    final CompletableFuture<Boolean> close;
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      close =
          CompletableFuture.supplyAsync(
              () ->
                  TaskResolutionScope.holdExclusively(
                      taskId, () -> closedAfterIt.set(resolutionEnded.get())));
      Awaitility.await()
          .during(Duration.ofMillis(300))
          .atMost(Duration.ofSeconds(5))
          .until(() -> !close.isDone());
      resolutionEnded.set(true);
    }
    assertTrue(close.get(10, TimeUnit.SECONDS));
    assertTrue(closedAfterIt.get());
  }

  @Test
  void aCloseWaitsForAnotherServerHoldingTheTask() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    final TaskLocks.Held otherServer = sharedLocks.acquire(taskId, Duration.ZERO).orElseThrow();
    final CompletableFuture<Boolean> close =
        CompletableFuture.supplyAsync(
            () -> TaskResolutionScope.holdExclusively(taskId, closes::incrementAndGet));

    assertFalse(sharedLocks.waitsFor(taskId, close));
    assertEquals(0, closes.get());
    otherServer.release();

    assertTrue(close.get(10, TimeUnit.SECONDS));
    assertEquals(1, closes.get());
  }

  @Test
  void aThreadResolvingOneTaskDoesNotWaitToCloseAnotherBeingResolved() {
    final UUID resolving = UUID.randomUUID();
    final UUID other = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    final TaskLocks.Held otherServer = sharedLocks.acquire(other, Duration.ZERO).orElseThrow();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(resolving)) {
      assertTimeout(
          Duration.ofSeconds(5),
          () -> assertFalse(TaskResolutionScope.holdExclusively(other, closes::incrementAndGet)));
    } finally {
      otherServer.release();
    }
    assertEquals(0, closes.get());
  }

  @Test
  void aCloseThatCannotWaitForTheResolutionRunsWhenItEnds() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    final CountDownLatch holding = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CompletableFuture<Void> resolution =
        CompletableFuture.runAsync(
            () -> {
              try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
                holding.countDown();
                awaitQuietly(release);
              }
            });
    assertTrue(holding.await(5, TimeUnit.SECONDS));

    try (TaskResolutionScope ignored = TaskResolutionScope.open(UUID.randomUUID())) {
      assertTimeout(
          Duration.ofSeconds(5),
          () -> assertTrue(TaskResolutionScope.holdOrDefer(taskId, closes::incrementAndGet)));
    }
    assertEquals(0, closes.get());
    release.countDown();
    resolution.get(10, TimeUnit.SECONDS);

    assertEquals(1, closes.get());
  }

  @Test
  void automaticCleanupOnTheResolvingThreadWaitsForItsDecision() {
    UUID taskId = UUID.randomUUID();
    AtomicBoolean decided = new AtomicBoolean();
    List<Boolean> decisionsSeenByCleanup = new CopyOnWriteArrayList<>();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(
          TaskResolutionScope.holdOrDefer(taskId, () -> decisionsSeenByCleanup.add(decided.get())));
      assertTrue(decisionsSeenByCleanup.isEmpty());
      decided.set(true);
    }
    assertEquals(List.of(true), decisionsSeenByCleanup);
  }

  @Test
  void aCloseAnotherServerKeepsTheTaskFromIsNotDeferred() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    final TaskLocks.Held otherServer = sharedLocks.acquire(taskId, Duration.ZERO).orElseThrow();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(UUID.randomUUID())) {
      assertFalse(TaskResolutionScope.holdOrDefer(taskId, closes::incrementAndGet));
    } finally {
      otherServer.release();
    }
    assertEquals(0, closes.get());
  }

  @Test
  void holdingSeveralTasksRunsNothingWhileOneIsHeldAndLetsGoOfTheOthers() {
    final UUID free = UUID.randomUUID();
    final UUID heldElsewhere = UUID.randomUUID();
    final AtomicInteger runs = new AtomicInteger();
    final TaskLocks.Held otherServer =
        sharedLocks.acquire(heldElsewhere, Duration.ZERO).orElseThrow();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(UUID.randomUUID())) {
      assertFalse(
          TaskResolutionScope.holdAllExclusively(
              List.of(free, heldElsewhere), runs::incrementAndGet));
    } finally {
      otherServer.release();
    }
    assertEquals(0, runs.get());

    assertTrue(
        TaskResolutionScope.holdAllExclusively(
            List.of(heldElsewhere, free, free), runs::incrementAndGet));
    assertEquals(1, runs.get());
    assertTrue(sharedLocks.acquire(free, Duration.ZERO).isPresent());
  }

  @Test
  void holdingSeveralTasksTakesAllTheirLocksOnOneSession() {
    final List<UUID> taskIds = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    final AtomicInteger runs = new AtomicInteger();

    assertTrue(TaskResolutionScope.holdAllExclusively(taskIds, runs::incrementAndGet));

    assertEquals(1, runs.get());
    assertEquals(1, sharedLocks.sessions());
    taskIds.forEach(taskId -> assertEquals(1, sharedLocks.acquisitions(taskId)));
    taskIds.forEach(taskId -> assertTrue(sharedLocks.acquire(taskId, Duration.ZERO).isPresent()));
  }

  @Test
  void aCloseDeferredToAResolutionThatNeverGetsTheLockTakesTheLockItself() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final CountDownLatch otherServerKeepsTheTask = new CountDownLatch(1);
    final AtomicBoolean firstAttempt = new AtomicBoolean(true);
    final AtomicBoolean lockHeld = new AtomicBoolean();
    final AtomicBoolean closedHoldingTheLock = new AtomicBoolean();
    TaskResolutionScope.useTaskLocks(
        (id, wait) -> {
          Optional<TaskLocks.Held> held = Optional.of(() -> {});
          if (id.equals(taskId) && firstAttempt.getAndSet(false)) {
            awaitQuietly(otherServerKeepsTheTask);
            held = Optional.empty();
          } else if (id.equals(taskId)) {
            lockHeld.set(true);
            held = Optional.of(() -> lockHeld.set(false));
          }
          return held;
        });
    final CompletableFuture<Void> resolution =
        CompletableFuture.runAsync(() -> TaskResolutionScope.open(taskId).close());
    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> TaskResolutionScope.isResolving(taskId));

    try (TaskResolutionScope ignored = TaskResolutionScope.open(UUID.randomUUID())) {
      assertTrue(
          TaskResolutionScope.holdOrDefer(taskId, () -> closedHoldingTheLock.set(lockHeld.get())));
    }
    otherServerKeepsTheTask.countDown();

    final ExecutionException refused =
        assertThrows(ExecutionException.class, () -> resolution.get(10, TimeUnit.SECONDS));
    assertInstanceOf(TaskStateConflictException.class, refused.getCause());
    assertTrue(closedHoldingTheLock.get());
    assertFalse(lockHeld.get());
  }

  @Test
  void aThreadHoldingTheTaskClosesItAtOnce() {
    final UUID taskId = UUID.randomUUID();
    final AtomicInteger closes = new AtomicInteger();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.holdExclusively(taskId, closes::incrementAndGet));
      assertTrue(
          TaskResolutionScope.deferClose(
              taskId, () -> TaskResolutionScope.holdExclusively(taskId, closes::incrementAndGet)));
    }
    assertEquals(2, closes.get());
    assertFalse(TaskResolutionScope.holdsAnyTaskOnThisThread());
  }

  @Test
  void aResolutionWaitsForAnotherServerToReleaseTheTask() throws Exception {
    final UUID taskId = UUID.randomUUID();
    final TaskLocks.Held otherServer = sharedLocks.acquire(taskId, Duration.ZERO).orElseThrow();
    final CompletableFuture<Boolean> resolution =
        CompletableFuture.supplyAsync(() -> opensAScope(taskId));

    assertFalse(sharedLocks.waitsFor(taskId, resolution));
    otherServer.release();

    assertTrue(resolution.get(10, TimeUnit.SECONDS));
  }

  @Test
  void aResolutionAnotherServerKeepsTheTaskFromIsRefusedAndHoldsNothing() {
    final UUID taskId = UUID.randomUUID();
    TaskResolutionScope.useTaskLocks((id, wait) -> Optional.empty());

    assertThrows(TaskStateConflictException.class, () -> TaskResolutionScope.open(taskId));

    assertFalse(TaskResolutionScope.isResolving(taskId));
    assertFalse(TaskResolutionScope.deferClose(taskId, () -> {}));
  }

  @Test
  void theResolutionsOfATaskHoldItsLockFromTheFirstStartToTheLastEnd() {
    final UUID taskId = UUID.randomUUID();
    final TaskResolutionScope first = TaskResolutionScope.open(taskId);
    final TaskResolutionScope second = TaskResolutionScope.open(taskId);

    first.close();
    assertTrue(sharedLocks.acquire(taskId, Duration.ZERO).isEmpty());
    second.close();

    assertEquals(1, sharedLocks.acquisitions(taskId));
    assertTrue(sharedLocks.acquire(taskId, Duration.ZERO).isPresent());
  }

  private static void awaitQuietly(final CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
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

  /** The database's task locks, as every server sharing it sees them. */
  private static final class SharedLocks implements TaskLocks {
    private final Map<UUID, Semaphore> locks = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> acquisitions = new ConcurrentHashMap<>();
    private final AtomicInteger sessions = new AtomicInteger();

    // Each call stands for one database session, as DatabaseTaskLocks takes all the locks on one.
    @Override
    public Optional<Held> acquireAll(final List<UUID> taskIds, final Duration wait) {
      sessions.incrementAndGet();
      return TaskLocks.super.acquireAll(taskIds, wait);
    }

    @Override
    public Optional<Held> acquire(final UUID taskId, final Duration wait) {
      final Semaphore lock = locks.computeIfAbsent(taskId, id -> new Semaphore(1));
      boolean acquired;
      try {
        acquired = lock.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        acquired = false;
      }
      if (acquired) {
        acquisitions.computeIfAbsent(taskId, id -> new AtomicInteger()).incrementAndGet();
      }
      return acquired ? Optional.of(lock::release) : Optional.empty();
    }

    int sessions() {
      return sessions.get();
    }

    int acquisitions(final UUID taskId) {
      return acquisitions.getOrDefault(taskId, new AtomicInteger()).get();
    }

    // Whether the holder finished on its own while another server still holds the lock: a queued
    // waiter on the lock proves it is waiting rather than done.
    boolean waitsFor(final UUID taskId, final CompletableFuture<Boolean> holder) {
      Awaitility.await()
          .atMost(Duration.ofSeconds(10))
          .until(() -> locks.get(taskId).hasQueuedThreads());
      return holder.isDone();
    }
  }
}
