package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.TimedConsumer;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.ConsumerPosition;

/**
 * Which consumers have work: a log consumer whose committed position is below the scanned head of
 * its interest, or far enough behind the head of the whole log that its position should follow
 * it; a timed consumer whose interval has passed since its last turn ended, on the database's
 * clock. Work is read from committed positions every round, so a wake-up cannot be lost.
 */
final class WorkFinder {
  private final ClaimStore claims;
  private final long idleFollowOffsets;

  WorkFinder(ClaimStore claims, long idleFollowOffsets) {
    this.claims = claims;
    this.idleFollowOffsets = idleFollowOffsets;
  }

  List<ConsumerKey> find(Heads heads, List<ConsumerPosition> positions, List<ConsumerSlot> slots) {
    Map<ConsumerKey, Long> committed = new HashMap<>();
    positions.forEach(position -> committed.put(position.key(), position.offset()));
    List<ConsumerKey> work = new ArrayList<>();
    Map<ConsumerKey, Duration> timed = new HashMap<>();
    for (ConsumerSlot slot : slots) {
      switch (slot.consumer()) {
        case LogConsumer log -> addIfBehind(work, heads, log, committed.get(slot.key()));
        case TimedConsumer clock -> timed.put(slot.key(), clock.interval());
      }
    }
    work.addAll(claims.dueTimed(timed));
    return work;
  }

  private void addIfBehind(
      List<ConsumerKey> work, Heads heads, LogConsumer consumer, Long position) {
    boolean behind =
        position != null
            && (position < heads.headOf(consumer.interest())
                || heads.scanned() - position >= idleFollowOffsets);
    if (behind) {
      work.add(consumer.key());
    }
  }
}
