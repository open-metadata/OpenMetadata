package org.openmetadata.service.events.consumer.api;

import java.util.List;

/**
 * A turn of a {@link LogConsumer}.
 *
 * <ul>
 *   <li><b>Order.</b> {@link #read} hands out the events of the interest in offset order.
 *   <li><b>Repeats.</b> Events after the committed position are handed out again after a crash, a
 *       lost lease or {@link #rewindTo}. Rows written with {@link #commit(long, FencedWork)} or
 *       {@link #fenced} are written exactly once with the position. Effects outside the database
 *       can repeat, so they must be idempotent or tolerate a repeat.
 *   <li><b>Positions.</b> Monotonic. When every event handed out has been committed, the runtime
 *       also commits the cursor past the offsets the interest skipped, so an idle consumer's
 *       position follows the head.
 * </ul>
 */
public interface LogTurn extends Turn {
  /**
   * The next events of the interest after the read cursor, in offset order, bounded in rows and
   * bytes, and at least one when any is waiting. Empty: caught up.
   */
  List<LogEvent> read(int maxEvents);

  /** Moves the committed position, never backwards and never past the last event handed out. */
  void commit(long offset) throws LeaseLost;

  /** The position and the consumer's own rows, in one transaction fenced by the turn's token. */
  <T> T commit(long offset, FencedWork<T> work) throws LeaseLost;

  /** Read again from this offset, for example after the interest grew. */
  void rewindTo(long offset);
}
