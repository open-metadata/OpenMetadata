package org.openmetadata.service.tasks;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The tasks the current thread is resolving. Resolving a task can change the entity it is about,
 * through the workflow step the resolve call completes or through the task's own entity change, and
 * an entity leaving review closes its open approval task. The task being resolved belongs to its
 * resolver until the call returns: closing it would record a Cancelled update just before the real
 * outcome (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
 *
 * <p>Bound to the resolving thread, like {@code ImpersonationContext}. A workflow step the engine
 * runs later on another thread is outside it.
 */
public final class TaskResolutionScope implements AutoCloseable {
  private static final ThreadLocal<Set<UUID>> RESOLVING = new ThreadLocal<>();

  private final UUID taskId;
  private final boolean opened;

  private TaskResolutionScope(final UUID taskId) {
    Set<UUID> resolving = RESOLVING.get();
    if (resolving == null) {
      resolving = new HashSet<>();
      RESOLVING.set(resolving);
    }
    this.taskId = taskId;
    this.opened = resolving.add(taskId);
  }

  public static TaskResolutionScope open(final UUID taskId) {
    return new TaskResolutionScope(taskId);
  }

  public static boolean isResolving(final UUID taskId) {
    final Set<UUID> resolving = RESOLVING.get();
    return resolving != null && resolving.contains(taskId);
  }

  /** A nested scope for a task already in scope leaves it to the outer one. */
  @Override
  public void close() {
    final Set<UUID> resolving = RESOLVING.get();
    if (opened && resolving != null) {
      resolving.remove(taskId);
    }
    if (resolving != null && resolving.isEmpty()) {
      RESOLVING.remove();
    }
  }
}
