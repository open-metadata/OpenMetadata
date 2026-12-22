package org.openmetadata.service.tasks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.exception.TaskStateConflictException;

/**
 * The tasks this server is resolving. Resolving a task can change the entity it is about, through
 * the workflow step the resolve call completes or through the task's own entity change, and an
 * entity leaving review closes its open approval task. While a task is being resolved, that close
 * is deferred to the end of the resolution: it runs then only if the resolution left the task open,
 * so a resolved task records its outcome and never a Cancelled update just before it
 * (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
 *
 * <p>The scope is held per server, not per thread, so a workflow step the engine runs on one of
 * its own threads while the resolution is still in progress defers its close too. Every resolution
 * of a task holds the scope, and the deferred close waits for the last of them: two reviewers voting
 * on the same task at once never run each other's close early.
 *
 * <p>Closing a task from outside its resolution, which a newer run superseding it does too, and
 * resolving it exclude each other on every server sharing the database, through the task's {@link
 * TaskLocks lock}. The resolutions of a task on one server hold it together, from the first one's
 * start to the last one's end. A close {@link #holdExclusively holds} the task alone: it waits for
 * the resolutions in progress, and one that starts while it holds the task is refused.
 */
@Slf4j
public final class TaskResolutionScope implements AutoCloseable {
  /**
   * How long a resolution waits for the task's lock, and a close for the resolutions in progress. A
   * resolution completes one workflow step, so the wait is normally well under a second.
   */
  public static final Duration HOLD_WAIT = Duration.ofSeconds(30);

  private static final Map<UUID, Holders> RESOLVING = new ConcurrentHashMap<>();
  // The tasks this thread holds, so a close it makes while holding one (the close a resolution
  // defers, the close a supersede runs) does not wait for itself. Emptied as each hold ends.
  private static final ThreadLocal<List<UUID>> HELD_BY_THIS_THREAD = new ThreadLocal<>();
  private static volatile TaskLocks taskLocks = TaskLocks.THIS_SERVER_ONLY;

  private final UUID taskId;

  private TaskResolutionScope(final UUID taskId) {
    this.taskId = taskId;
    final AtomicBoolean first = new AtomicBoolean();
    final Holders holders =
        RESOLVING.compute(taskId, (id, current) -> joinResolution(id, current, first));
    try {
      if (first.get()) {
        acquireForResolutions(taskId, holders.taskLock());
      }
      awaitTaskLock(taskId, holders.taskLock());
    } catch (RuntimeException e) {
      leave();
      throw e;
    }
    rememberOnThisThread(taskId);
  }

  /** The locks every resolution and close takes; the server installs its database's at start. */
  public static void useTaskLocks(final TaskLocks locks) {
    taskLocks = locks;
  }

  /**
   * Holds the task for a resolution. Throws {@link TaskStateConflictException} while a close holds
   * it, or when another server still holds it after {@link #HOLD_WAIT}.
   */
  public static TaskResolutionScope open(final UUID taskId) {
    return new TaskResolutionScope(taskId);
  }

  /** Whether this server is resolving the task now. */
  public static boolean isResolving(final UUID taskId) {
    final Holders holders = RESOLVING.get(taskId);
    return holders != null && holders.isResolution();
  }

  /** Whether this thread holds any task: it is resolving one, or closing one. */
  public static boolean holdsAnyTaskOnThisThread() {
    return HELD_BY_THIS_THREAD.get() != null;
  }

  /**
   * Defers {@code close} to the end of the task's resolution and returns true, or returns false
   * when the task is not being resolved and the caller has to close it now.
   */
  public static boolean deferClose(final UUID taskId, final Runnable close) {
    final Holders holders =
        RESOLVING.computeIfPresent(
            taskId, (id, current) -> current.isResolution() ? current.withClose(close) : current);
    return holders != null && holders.isResolution();
  }

  /**
   * Runs {@code close} holding the task against resolutions on every server and returns true, so
   * it sees the outcome of any resolution in progress and none starts until it ends. Waits up to
   * {@link #HOLD_WAIT} for them, and returns false without running it when one still holds the
   * task. A thread that already holds the task runs it at once. A thread holding another task does
   * not wait at all: it is inside a resolution, holding a resolution permit and a workflow
   * transaction, and the task it could not hold is left to the reviewer resolving it.
   */
  public static boolean holdExclusively(final UUID taskId, final Runnable close) {
    boolean ran = true;
    if (isHeldByThisThread(taskId)) {
      close.run();
    } else {
      final Duration wait = holdsAnyTaskOnThisThread() ? Duration.ZERO : HOLD_WAIT;
      ran = claimInOrder(List.of(taskId), 0, System.nanoTime() + wait.toNanos(), close);
    }
    return ran;
  }

  /**
   * Runs {@code action} holding every one of the tasks, as {@link #holdExclusively} holds one, and
   * returns true; returns false without running it when any of them is still held once {@link
   * #HOLD_WAIT} has passed. The tasks are taken in id order, so two callers holding overlapping
   * sets never wait on each other in a cycle.
   */
  public static boolean holdAllExclusively(final List<UUID> taskIds, final Runnable action) {
    final Duration wait = holdsAnyTaskOnThisThread() ? Duration.ZERO : HOLD_WAIT;
    final List<UUID> toHold =
        taskIds.stream().distinct().filter(id -> !isHeldByThisThread(id)).sorted().toList();
    return claimInOrder(toHold, 0, System.nanoTime() + wait.toNanos(), action);
  }

  /** How often {@link #holdAllAsReadAgain} takes the hold again when the tasks change meanwhile. */
  static final int HOLD_AS_READ_ATTEMPTS = 3;

  /** Whether the tasks were held, and what the work done holding them returned. */
  public record HeldTasks(boolean isHeld, boolean isDone) {}

  /**
   * Holds the tasks {@code readTaskIds} returns, as {@link #holdAllExclusively} does, then reads
   * them again and runs {@code work} with them: completing a task the hold waited for can open the
   * next task of its run, which the work must hold too. When they changed, the hold is let go and
   * taken again, {@link #HOLD_AS_READ_ATTEMPTS} times at most; tasks that still change after that
   * are left as if one of them were being resolved.
   */
  public static HeldTasks holdAllAsReadAgain(
      final Supplier<List<UUID>> readTaskIds, final Predicate<List<UUID>> work) {
    HeldTasks held = new HeldTasks(false, false);
    boolean isSettled = false;
    for (int attempt = 0; attempt < HOLD_AS_READ_ATTEMPTS && !isSettled; attempt++) {
      final List<UUID> heldTaskIds = readTaskIds.get();
      final AtomicReference<Boolean> isDone = new AtomicReference<>();
      final boolean isHeld =
          holdAllExclusively(
              heldTaskIds, () -> runIfUnchanged(readTaskIds, heldTaskIds, work, isDone));
      isSettled = !isHeld || isDone.get() != null;
      held = new HeldTasks(isHeld && isDone.get() != null, Boolean.TRUE.equals(isDone.get()));
    }
    return held;
  }

  private static void runIfUnchanged(
      final Supplier<List<UUID>> readTaskIds,
      final List<UUID> heldTaskIds,
      final Predicate<List<UUID>> work,
      final AtomicReference<Boolean> isDone) {
    final List<UUID> taskIds = readTaskIds.get();
    if (heldTaskIds.containsAll(taskIds)) {
      isDone.set(work.test(taskIds));
    }
  }

  /**
   * Runs automatic cleanup holding the task, or defers it until the resolution ends. A workflow
   * step on the resolver's own thread already holds the lock but still owes the task its decision.
   * Returns false, without running it, only while another server holds the task past {@link
   * #HOLD_WAIT} or another close holds it here.
   */
  public static boolean holdOrDefer(final UUID taskId, final Runnable close) {
    return (isHeldByThisThread(taskId) && deferClose(taskId, close))
        || holdExclusively(taskId, close)
        || deferClose(taskId, close);
  }

  /**
   * The last resolution of the task to end runs the close deferred during any of them, then
   * releases the task lock.
   */
  @Override
  public void close() {
    try {
      leave();
    } finally {
      forgetOnThisThread(taskId);
    }
  }

  private void leave() {
    final AtomicReference<Holders> lastHolders = new AtomicReference<>();
    RESOLVING.computeIfPresent(
        taskId,
        (id, holders) -> {
          final Holders remaining = holders.withoutOne();
          if (remaining == null) {
            lastHolders.set(holders);
          }
          return remaining;
        });
    final Holders ended = lastHolders.get();
    if (ended != null) {
      endHolding(ended, heldLock(ended.taskLock()));
    }
  }

  /**
   * Runs the deferred close while the resolutions' lock is still held, then lets the task go. When
   * they never took the lock, because another server kept it past {@link #HOLD_WAIT}, the close
   * has to take it itself once the task is let go, so it never acts while that server holds it.
   */
  private void endHolding(final Holders ended, final Optional<TaskLocks.Held> lock) {
    try {
      if (lock.isPresent()) {
        runDeferredClose(ended.close());
      }
    } finally {
      lock.ifPresent(TaskLocks.Held::release);
      ended.released().countDown();
    }
    if (lock.isEmpty() && ended.close() != null) {
      runDeferredClose(() -> closeHoldingTheTask(ended.close()));
    }
  }

  private void closeHoldingTheTask(final Runnable close) {
    if (!holdOrDefer(taskId, close)) {
      LOG.warn("[TaskResolutionScope] Task {} is held by another server and stays open", taskId);
    }
  }

  private static Holders joinResolution(
      final UUID taskId, final Holders holders, final AtomicBoolean first) {
    if (holders != null && !holders.isResolution()) {
      throw TaskStateConflictException.of(
          "Task '%s' is being closed or superseded by a newer run of its workflow"
              .formatted(taskId));
    }
    first.set(holders == null);
    return holders == null ? Holders.firstResolution() : holders.joinedByOne();
  }

  private static void acquireForResolutions(
      final UUID taskId, final CompletableFuture<Optional<TaskLocks.Held>> taskLock) {
    try {
      taskLock.complete(taskLocks.acquire(taskId, HOLD_WAIT));
    } catch (RuntimeException e) {
      taskLock.completeExceptionally(e);
    }
  }

  // The first resolution takes the lock for all of them; one joining meanwhile waits for it.
  private static void awaitTaskLock(
      final UUID taskId, final CompletableFuture<Optional<TaskLocks.Held>> taskLock) {
    Optional<TaskLocks.Held> held;
    try {
      held = taskLock.get(HOLD_WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (ExecutionException e) {
      throw new IllegalStateException(
          "Could not take the lock of task '%s'".formatted(taskId), e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      held = Optional.empty();
    } catch (TimeoutException e) {
      held = Optional.empty();
    }
    if (held.isEmpty()) {
      throw TaskStateConflictException.of(
          "Task '%s' is being resolved or closed on another server".formatted(taskId));
    }
  }

  // Claims the tasks on this server one at a time, in order, then takes all their locks on one
  // database session, so holding many tasks costs one pooled connection, not one per task.
  private static boolean claimInOrder(
      final List<UUID> taskIds, final int next, final long deadline, final Runnable action) {
    return next == taskIds.size()
        ? runHoldingTaskLocks(taskIds, Duration.ofNanos(remaining(deadline)), action)
        : whileClaimed(
            taskIds.get(next), deadline, () -> claimInOrder(taskIds, next + 1, deadline, action));
  }

  private static boolean whileClaimed(
      final UUID taskId, final long deadline, final BooleanSupplier body) {
    final Holders claim = Holders.closeClaim();
    boolean ran = false;
    if (awaitClaim(taskId, claim, deadline)) {
      rememberOnThisThread(taskId);
      try {
        ran = body.getAsBoolean();
      } finally {
        forgetOnThisThread(taskId);
        RESOLVING.remove(taskId, claim);
        claim.released().countDown();
      }
    }
    return ran;
  }

  // Waits for whoever holds the task on this server to leave it, until the deadline.
  private static boolean awaitClaim(final UUID taskId, final Holders claim, final long deadline) {
    Holders current = RESOLVING.putIfAbsent(taskId, claim);
    boolean released = true;
    while (current != null && released) {
      released = awaitRelease(current, deadline);
      current = released ? RESOLVING.putIfAbsent(taskId, claim) : current;
    }
    return released;
  }

  private static boolean awaitRelease(final Holders current, final long deadline) {
    boolean released;
    try {
      released = current.released().await(remaining(deadline), TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      released = false;
    }
    return released;
  }

  private static boolean runHoldingTaskLocks(
      final List<UUID> taskIds, final Duration wait, final Runnable action) {
    final Optional<TaskLocks.Held> held =
        taskIds.isEmpty() ? Optional.of(() -> {}) : taskLocks.acquireAll(taskIds, wait);
    held.ifPresent(
        lock -> {
          try {
            action.run();
          } finally {
            lock.release();
          }
        });
    return held.isPresent();
  }

  private static long remaining(final long deadline) {
    return Math.max(0, deadline - System.nanoTime());
  }

  private static Optional<TaskLocks.Held> heldLock(
      final CompletableFuture<Optional<TaskLocks.Held>> taskLock) {
    return taskLock.exceptionally(e -> Optional.empty()).getNow(Optional.empty());
  }

  private static boolean isHeldByThisThread(final UUID taskId) {
    final List<UUID> held = HELD_BY_THIS_THREAD.get();
    return held != null && held.contains(taskId);
  }

  private static void rememberOnThisThread(final UUID taskId) {
    List<UUID> held = HELD_BY_THIS_THREAD.get();
    if (held == null) {
      held = new ArrayList<>();
      HELD_BY_THIS_THREAD.set(held);
    }
    held.add(taskId);
  }

  private static void forgetOnThisThread(final UUID taskId) {
    final List<UUID> held = HELD_BY_THIS_THREAD.get();
    if (held != null) {
      held.remove(taskId);
      if (held.isEmpty()) {
        HELD_BY_THIS_THREAD.remove();
      }
    }
  }

  private void runDeferredClose(final Runnable close) {
    if (close != null) {
      try {
        close.run();
      } catch (RuntimeException e) {
        // The resolution itself has already finished or failed; failing to close the task it left
        // open must not replace that result, so it is logged for the task to be closed by hand.
        LOG.error("[TaskResolutionScope] Could not close task {} after its resolution", taskId, e);
      }
    }
  }

  /**
   * Who holds a task: {@code count} resolutions, the close deferred until they end and the task
   * lock the first of them takes for all; or, with a count of zero, a close holding it alone.
   * {@code released} opens when the holders leave.
   */
  private record Holders(
      int count,
      Runnable close,
      CompletableFuture<Optional<TaskLocks.Held>> taskLock,
      CountDownLatch released) {
    static Holders firstResolution() {
      return new Holders(1, null, new CompletableFuture<>(), new CountDownLatch(1));
    }

    static Holders closeClaim() {
      return new Holders(
          0, null, CompletableFuture.completedFuture(Optional.empty()), new CountDownLatch(1));
    }

    boolean isResolution() {
      return count > 0;
    }

    Holders joinedByOne() {
      return new Holders(count + 1, close, taskLock, released);
    }

    /** Adds a close to run at the end, after any deferred before it, each re-reading the task. */
    Holders withClose(final Runnable deferredClose) {
      final Runnable earlier = close;
      final Runnable closes =
          earlier == null
              ? deferredClose
              : () -> {
                try {
                  earlier.run();
                } finally {
                  deferredClose.run();
                }
              };
      return new Holders(count, closes, taskLock, released);
    }

    /** One holder fewer, or null once none is left. */
    Holders withoutOne() {
      return count > 1 ? new Holders(count - 1, close, taskLock, released) : null;
    }
  }
}
