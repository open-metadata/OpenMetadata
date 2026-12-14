package org.openmetadata.service.events.consumer.api;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Every consumer this server knows, as operators see it: what it is, how far behind it is, and
 * whether a turn of it is running or it is paused. The same consumers are known on every server.
 */
public interface ConsumerDirectory {
  /**
   * One consumer. A timed consumer has no position and no lag. One this server lists but cannot
   * build is not {@code runnable}: no turn of it runs here, and since its kind is not known it is
   * not {@code timed} and has no lag.
   */
  record ConsumerView(
      ConsumerKey key,
      Priority priority,
      boolean timed,
      OptionalLong position,
      long lagEvents,
      Duration lagAge,
      boolean running,
      boolean paused,
      Optional<ConsumerStates.LastTurn> lastTurn,
      boolean runnable) {}

  List<ConsumerView> consumers();

  default Optional<ConsumerView> consumer(ConsumerKey key) {
    return consumers().stream().filter(view -> view.key().equals(key)).findFirst();
  }
}
