package org.openmetadata.service.tasks;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;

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
 */
@Slf4j
public final class TaskResolutionScope implements AutoCloseable {
  private static final Map<UUID, Holders> RESOLVING = new ConcurrentHashMap<>();

  private final UUID taskId;

  private TaskResolutionScope(final UUID taskId) {
    this.taskId = taskId;
    RESOLVING.merge(taskId, new Holders(1, null), Holders::joinedBy);
  }

  public static TaskResolutionScope open(final UUID taskId) {
    return new TaskResolutionScope(taskId);
  }

  /**
   * Defers {@code close} to the end of the task's resolution and returns true, or returns false
   * when the task is not being resolved and the caller has to close it now.
   */
  public static boolean deferClose(final UUID taskId, final Runnable close) {
    return RESOLVING.computeIfPresent(taskId, (id, holders) -> holders.withClose(close)) != null;
  }

  /** The last resolution of the task to end runs the close deferred during any of them. */
  @Override
  public void close() {
    final AtomicReference<Runnable> lastHolderClose = new AtomicReference<>();
    RESOLVING.computeIfPresent(
        taskId,
        (id, holders) -> {
          final Holders remaining = holders.withoutOne();
          if (remaining == null) {
            lastHolderClose.set(holders.close());
          }
          return remaining;
        });
    runDeferredClose(lastHolderClose.get());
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

  /** How many resolutions of one task are in progress, and the close deferred until they end. */
  private record Holders(int count, Runnable close) {
    Holders joinedBy(final Holders other) {
      return new Holders(count + other.count(), close);
    }

    Holders withClose(final Runnable deferredClose) {
      return new Holders(count, deferredClose);
    }

    /** One holder fewer, or null once none is left. */
    Holders withoutOne() {
      return count > 1 ? new Holders(count - 1, close) : null;
    }
  }
}
