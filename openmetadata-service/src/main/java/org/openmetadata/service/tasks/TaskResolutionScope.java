package org.openmetadata.service.tasks;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 * its own threads while the resolution is still in progress defers its close too.
 */
@Slf4j
public final class TaskResolutionScope implements AutoCloseable {
  private static final Map<UUID, DeferredClose> RESOLVING = new ConcurrentHashMap<>();

  private final UUID taskId;
  private final boolean owner;

  private TaskResolutionScope(final UUID taskId) {
    this.taskId = taskId;
    this.owner = RESOLVING.putIfAbsent(taskId, new DeferredClose(null)) == null;
  }

  public static TaskResolutionScope open(final UUID taskId) {
    return new TaskResolutionScope(taskId);
  }

  /**
   * Defers {@code close} to the end of the task's resolution and returns true, or returns false
   * when the task is not being resolved and the caller has to close it now.
   */
  public static boolean deferClose(final UUID taskId, final Runnable close) {
    return RESOLVING.computeIfPresent(taskId, (id, deferred) -> new DeferredClose(close)) != null;
  }

  /** A nested scope for a task already being resolved leaves the deferred close to the outer one. */
  @Override
  public void close() {
    if (owner) {
      runDeferredClose(RESOLVING.remove(taskId));
    }
  }

  private void runDeferredClose(final DeferredClose deferred) {
    if (deferred != null && deferred.close() != null) {
      try {
        deferred.close().run();
      } catch (RuntimeException e) {
        // The resolution itself has already finished or failed; failing to close the task it left
        // open must not replace that result, so it is logged for the task to be closed by hand.
        LOG.error("[TaskResolutionScope] Could not close task {} after its resolution", taskId, e);
      }
    }
  }

  private record DeferredClose(Runnable close) {}
}
