package org.openmetadata.service.tasks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A lock per task that every server sharing the database sees: a reviewer resolving a task on one
 * server and a newer run superseding it on another hold the same lock, so one of them goes first
 * and the other sees what it recorded.
 */
public interface TaskLocks {
  /** For a server alone on its database, as in unit tests: the per-server holders suffice. */
  TaskLocks THIS_SERVER_ONLY = (taskId, wait) -> Optional.of(() -> {});

  /**
   * Takes the task's lock, waiting up to {@code wait} for another holder to release it, or not at
   * all for a zero wait. Empty when another holder still has it.
   */
  Optional<Held> acquire(UUID taskId, Duration wait);

  /**
   * Takes the locks of all the tasks, in the order given, waiting up to {@code wait} in all. Empty,
   * holding none of them, when another holder still has any.
   */
  default Optional<Held> acquireAll(final List<UUID> taskIds, final Duration wait) {
    final long deadline = System.nanoTime() + wait.toNanos();
    final List<Held> taken = new ArrayList<>();
    boolean acquired = true;
    for (final UUID taskId : taskIds) {
      if (acquired) {
        final Optional<Held> held =
            acquire(taskId, Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
        held.ifPresent(taken::add);
        acquired = held.isPresent();
      }
    }
    final Held all = () -> taken.reversed().forEach(Held::release);
    if (!acquired) {
      all.release();
    }
    return acquired ? Optional.of(all) : Optional.empty();
  }

  /** A task lock this server holds until it releases it. */
  @FunctionalInterface
  interface Held {
    void release();
  }
}
