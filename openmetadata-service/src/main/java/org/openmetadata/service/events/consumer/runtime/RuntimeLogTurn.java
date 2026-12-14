package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * One turn of a log consumer: a read cursor, the last event handed out and the committed position.
 * It never reads past what the scan has admitted. In careful mode, after turns that never came
 * back, a read hands out one event at a time so the consumer commits after each.
 */
final class RuntimeLogTurn implements LogTurn {
  private final ConsumerKey key;
  private final TurnClaim claim;
  private final Lease lease;
  private final Interest interest;
  private final LogReader reader;
  private final PositionStore positions;
  private final RuntimeSettings settings;
  private final long upTo;
  private final boolean careful;
  private final BooleanSupplier timeIsUp;
  private final RuntimeEvents events;
  private final BooleanSupplier failedOver;
  private long cursor;
  private long lastHandedOut;
  private long committed;
  private boolean caughtUp;

  RuntimeLogTurn(Context context, long committed, boolean careful) {
    this.key = context.key();
    this.claim = context.claim();
    this.lease = context.lease();
    this.interest = context.interest();
    this.reader = context.reader();
    this.positions = context.positions();
    this.settings = context.settings();
    this.upTo = context.upTo();
    this.timeIsUp = context.timeIsUp();
    this.events = context.events();
    this.failedOver = context.failedOver();
    this.careful = careful;
    this.committed = committed;
    this.cursor = committed;
    this.lastHandedOut = committed;
  }

  /** What every turn of a log consumer shares. */
  record Context(
      ConsumerKey key,
      TurnClaim claim,
      Lease lease,
      Interest interest,
      LogReader reader,
      PositionStore positions,
      RuntimeSettings settings,
      long upTo,
      BooleanSupplier timeIsUp,
      RuntimeEvents events,
      BooleanSupplier failedOver) {}

  @Override
  public Lease lease() {
    return lease;
  }

  @Override
  public boolean shouldStop() {
    return timeIsUp.getAsBoolean() || !lease.held();
  }

  @Override
  public <T> T fenced(FencedWork<T> work) throws LeaseLost {
    return claim.commit(work);
  }

  @Override
  public List<LogEvent> read(int maxEvents) {
    int rows = careful ? 1 : Math.clamp(maxEvents, 1, settings.readRows());
    List<LogEvent> read = reader.read(interest, cursor, upTo, rows, settings.readBytes());
    caughtUp = read.isEmpty();
    if (!read.isEmpty()) {
      cursor = read.getLast().offset();
      lastHandedOut = cursor;
      long now = System.currentTimeMillis();
      read.forEach(
          e -> events.pickedUp(Duration.ofMillis(Math.max(0, now - e.writtenAt().toEpochMilli()))));
    }
    return read;
  }

  @Override
  public void commit(long offset) throws LeaseLost {
    commit(offset, tx -> null);
  }

  @Override
  public <T> T commit(long offset, FencedWork<T> work) throws LeaseLost {
    requireCommittable(offset);
    T result =
        claim.commit(
            tx -> {
              T done = work.run(tx);
              positions.commit(tx, key, offset);
              return done;
            });
    committed = offset;
    return result;
  }

  @Override
  public void rewindTo(long offset) {
    if (offset < committed) {
      throw new IllegalArgumentException(
          "Cannot rewind to " + offset + " before the committed position " + committed);
    }
    cursor = offset;
    caughtUp = false;
  }

  /**
   * The position the turn's final commit writes: past the offsets its interest skipped when the
   * consumer caught up and committed everything it was handed, else what it committed.
   */
  long finalPosition() {
    boolean skipToHead = caughtUp && committed == lastHandedOut && !failedOver.getAsBoolean();
    return skipToHead ? Math.max(committed, upTo) : committed;
  }

  long committed() {
    return committed;
  }

  void writeFinal(TurnTransaction tx) {
    long position = finalPosition();
    if (position > committed) {
      positions.commit(tx, key, position);
    }
  }

  private void requireCommittable(long offset) {
    if (offset < committed || offset > lastHandedOut) {
      throw new IllegalArgumentException(
          "A commit moves forward and never past the last event handed out: "
              + offset
              + " is outside ["
              + committed
              + ", "
              + lastHandedOut
              + "]");
    }
  }
}
