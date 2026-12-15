package org.openmetadata.service.tasks;

import java.time.Duration;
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

  /** A task lock this server holds until it releases it. */
  @FunctionalInterface
  interface Held {
    void release();
  }
}
