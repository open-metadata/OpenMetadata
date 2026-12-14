package org.openmetadata.service.events.consumer.api;

import java.time.Instant;
import java.util.Optional;

/**
 * A consumer seen from outside the runtime: its last turn, pausing it, and forgetting it once it is
 * gone.
 */
public interface ConsumerStates {
  /** When a consumer's last turn ended and on which server; empty before its first turn. */
  record LastTurn(Instant endedAt, String server) {}

  Optional<LastTurn> lastTurn(ConsumerKey key);

  /**
   * A paused consumer is never taken by any server; its turn in progress finishes. Resuming lets
   * the next scan find its work.
   */
  void setPaused(ConsumerKey key, boolean paused);

  /**
   * Deletes the consumer's claim and then does {@code withIt} in the same transaction: a turn still
   * running for the consumer can no longer commit, so nothing it does is written after the rows
   * {@code withIt} removes.
   */
  <T> T forget(ConsumerKey key, FencedWork<T> withIt);
}
