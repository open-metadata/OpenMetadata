package org.openmetadata.service.events.consumer.runtime;

import java.util.List;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * Keeps one event from stopping a consumer for good. A turn commits an "opened at position P" note
 * when it starts, and its normal end clears it; a turn that never came back, or threw, leaves it.
 * After {@value #CAREFUL_AT} such turns at one position the turn commits after every event; after
 * {@value #SET_ASIDE_AT} it sets the first event aside, recording why through the consumer, in the
 * transaction that moves the position past it.
 */
final class InterruptedTurnGuard {
  static final int CAREFUL_AT = 3;
  static final int SET_ASIDE_AT = 6;

  private final PositionStore positions;
  private final LogReader reader;
  private final RuntimeEvents events;

  InterruptedTurnGuard(PositionStore positions, LogReader reader, RuntimeEvents events) {
    this.positions = positions;
    this.reader = reader;
    this.events = events;
  }

  /** Notes the opening and returns how many earlier turns stopped at this position. */
  int open(TurnClaim claim, ConsumerKey key, long position) throws LeaseLost {
    int attempts = positions.interruptedAttempts(key);
    claim.commit(
        tx -> {
          positions.noteOpening(tx, key, position);
          return null;
        });
    return attempts;
  }

  /** Sets the first event after the position aside; returns the new position. */
  long setAsideFirst(
      TurnClaim claim, LogConsumer consumer, Interest interest, long position, long upTo)
      throws LeaseLost {
    List<LogEvent> first = reader.read(interest, position, upTo, 1, Long.MAX_VALUE);
    long moved = position;
    if (!first.isEmpty()) {
      LogEvent event = first.getFirst();
      claim.commit(
          tx -> {
            consumer.setAside(event, tx);
            positions.commit(tx, consumer.key(), event.offset());
            positions.clearOpening(tx, consumer.key());
            return null;
          });
      events.setAside(consumer.key());
      moved = event.offset();
    }
    return moved;
  }
}
