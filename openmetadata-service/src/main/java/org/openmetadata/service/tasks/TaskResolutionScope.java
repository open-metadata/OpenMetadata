package org.openmetadata.service.tasks;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
 * <p>A newer run of the task's workflow superseding it and a reviewer resolving it exclude each
 * other: the supersede waits for the resolutions in progress, and a resolution that starts while
 * the supersede holds the task is refused before it records anything.
 */
@Slf4j
public final class TaskResolutionScope implements AutoCloseable {
  private static final Map<UUID, Holders> RESOLVING = new ConcurrentHashMap<>();

  private final UUID taskId;

  private TaskResolutionScope(final UUID taskId) {
    this.taskId = taskId;
    RESOLVING.compute(taskId, TaskResolutionScope::joinResolution);
  }

  /**
   * Holds the task for a resolution; throws {@link TaskStateConflictException} while a newer run
   * is superseding it.
   */
  public static TaskResolutionScope open(final UUID taskId) {
    return new TaskResolutionScope(taskId);
  }

  /** Whether this server is resolving the task now. */
  public static boolean isResolving(final UUID taskId) {
    final Holders holders = RESOLVING.get(taskId);
    return holders != null && holders.isResolution();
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
   * Runs {@code closeForNewerRun} with the task held against resolutions. A resolution in progress
   * is waited for first, up to {@code wait}, so the close sees the outcome it recorded; one that
   * starts while the close runs is refused. Throws {@link TaskStateConflictException} without
   * running the close when the task is still being resolved after {@code wait}.
   */
  public static void supersede(
      final UUID taskId, final Duration wait, final Runnable closeForNewerRun) {
    final Holders claim = Holders.supersedeClaim();
    awaitClaim(taskId, claim, System.nanoTime() + wait.toNanos());
    try {
      closeForNewerRun.run();
    } finally {
      RESOLVING.remove(taskId, claim);
      claim.released().countDown();
    }
  }

  /** The last resolution of the task to end runs the close deferred during any of them. */
  @Override
  public void close() {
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
      ended.released().countDown();
      runDeferredClose(ended.close());
    }
  }

  private static Holders joinResolution(final UUID taskId, final Holders holders) {
    if (holders != null && !holders.isResolution()) {
      throw TaskStateConflictException.of(
          "Task '%s' is being superseded by a newer run of its workflow".formatted(taskId));
    }
    return holders == null ? Holders.firstResolution() : holders.joinedByOne();
  }

  private static void awaitClaim(final UUID taskId, final Holders claim, final long deadline) {
    Holders current = RESOLVING.putIfAbsent(taskId, claim);
    while (current != null) {
      awaitRelease(taskId, current, deadline);
      current = RESOLVING.putIfAbsent(taskId, claim);
    }
  }

  private static void awaitRelease(final UUID taskId, final Holders current, final long deadline) {
    boolean released;
    try {
      released =
          current.released().await(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      released = false;
    }
    if (!released) {
      throw TaskStateConflictException.of(
          "Task '%s' is still being resolved; a newer run did not supersede it".formatted(taskId));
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
   * Who holds a task: {@code count} resolutions and the close deferred until they end, or, with
   * a count of zero, a newer run superseding it. {@code released} opens when the holders leave.
   */
  private record Holders(int count, Runnable close, CountDownLatch released) {
    static Holders firstResolution() {
      return new Holders(1, null, new CountDownLatch(1));
    }

    static Holders supersedeClaim() {
      return new Holders(0, null, new CountDownLatch(1));
    }

    boolean isResolution() {
      return count > 0;
    }

    Holders joinedByOne() {
      return new Holders(count + 1, close, released);
    }

    Holders withClose(final Runnable deferredClose) {
      return new Holders(count, deferredClose, released);
    }

    /** One holder fewer, or null once none is left. */
    Holders withoutOne() {
      return count > 1 ? new Holders(count - 1, close, released) : null;
    }
  }
}
