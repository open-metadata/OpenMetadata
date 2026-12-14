package org.openmetadata.service.events.consumer.runtime.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/** Each consumer's committed position, its in-progress note and when its last turn ended. */
public interface PositionStore {
  /** Every consumer's committed position, in one query. */
  List<ConsumerPosition> readAll();

  /** One consumer's committed position, read when its turn starts. */
  Optional<Long> position(ConsumerKey key);

  /** Inserts a position for a consumer that has none; one that has one keeps it. */
  void startAt(ConsumerKey key, long offset);

  /** Moves the position, never backwards, in the turn's fenced transaction. */
  void commit(TurnTransaction tx, ConsumerKey key, long offset);

  /** Notes that a turn opened at this position; a normal end clears the note. */
  void noteOpening(TurnTransaction tx, ConsumerKey key, long position);

  /** Clears the note a turn opened. */
  void clearOpening(TurnTransaction tx, ConsumerKey key);

  /** How many turns opened at the current position and never came back or failed there. */
  int interruptedAttempts(ConsumerKey key);

  /** Records when the turn ended, on the database's clock, and on which server. */
  void recordTurnEnd(TurnTransaction tx, ConsumerKey key, String server);

  /** When the previous turn ended, on the database's clock; empty before the first one. */
  Optional<Instant> previousRun(ConsumerKey key);
}
