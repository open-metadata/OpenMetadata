package org.openmetadata.service.events.consumer.runtime.port;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.openmetadata.service.events.consumer.api.ConsumerKey;

/**
 * The claim rows: one per consumer, holding the lease of the turn that runs it. Every expiry is
 * decided on the database's clock, so no server compares its clock with another's.
 */
public interface ClaimStore {
  /** Inserts a claim row for each key that has none. */
  void ensure(Collection<ConsumerKey> keys);

  /** Deletes the claim row; the consumer's own delete takes it first, before any other row. */
  void delete(ConsumerKey key);

  /**
   * Takes the consumer's lease with a token of this turn's own, when no turn holds it or its lease
   * has expired and the consumer is not paused. Empty: leased elsewhere, paused or gone.
   */
  Optional<TurnClaim> take(ConsumerKey key);

  /** The timed consumers whose interval has passed since their last turn ended. */
  List<ConsumerKey> dueTimed(Map<ConsumerKey, Duration> intervals);

  /** A paused consumer is never taken; its turn in progress finishes. */
  void setPaused(ConsumerKey key, boolean paused);

  /** Every claim row, for operators. */
  List<ClaimRow> readAll();
}
