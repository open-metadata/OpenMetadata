package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.openmetadata.service.events.consumer.runtime.port.ScanPage.ScannedRow;

/**
 * What a gap in the offsets means. An offset is assigned at insert and seen at commit, so a lower
 * offset can appear after a higher one: the scan stops at a gap and waits for it, and steps over
 * one that stays open longer than the wait, as a rolled-back insert leaves. Applied once per server.
 *
 * <p>A gap is waited on only while it could still be an insert in flight. Offsets are taken in
 * increasing order, so every offset below the head read when the scan started was taken before
 * then: a gap below it has been open at least since that start, however much later the scan comes
 * to it. Walking a backlog after a start or a failover therefore waits once, for the wait since the
 * start, not once per old gap. A row's own time is not used to judge a gap's age: it is the time
 * of the change, which an entity's update time or a test result's run time sets, not when the row
 * was inserted.
 */
final class GapPolicy {
  record Admitted(List<ScannedRow> rows, boolean steppedOver) {}

  private final Duration wait;
  private long gapAfter = -1;
  private long gapSeenAtNanos;
  private long takenUpTo = -1;
  private long takenByNanos;

  GapPolicy(Duration wait) {
    this.wait = wait;
  }

  /** Every offset up to {@code head} was taken by an insert by {@code nowNanos}. */
  void takenBy(long head, long nowNanos) {
    takenUpTo = head;
    takenByNanos = nowNanos;
  }

  /** The rows after {@code last} the scan may move past, in offset order. */
  Admitted admit(long last, List<ScannedRow> rows, long nowNanos) {
    List<ScannedRow> admitted = new ArrayList<>();
    long expected = last + 1;
    boolean steppedOver = false;
    for (ScannedRow row : rows) {
      boolean contiguous = row.offset() == expected;
      boolean stepOver = !contiguous && waitedLongEnough(expected - 1, nowNanos);
      if (!contiguous && !stepOver) {
        break;
      }
      steppedOver = steppedOver || stepOver;
      admitted.add(row);
      expected = row.offset() + 1;
    }
    if (admitted.size() == rows.size()) {
      gapAfter = -1;
    }
    return new Admitted(admitted, steppedOver);
  }

  private boolean waitedLongEnough(long gapAfterOffset, long nowNanos) {
    if (gapAfter != gapAfterOffset) {
      gapAfter = gapAfterOffset;
      gapSeenAtNanos = nowNanos;
    }
    return nowNanos - openSince(gapAfterOffset) >= wait.toNanos();
  }

  // A missing offset below the head read at the start was taken before that start.
  private long openSince(long gapAfterOffset) {
    boolean takenBeforeStart = gapAfterOffset + 1 < takenUpTo;
    return takenBeforeStart ? Math.min(gapSeenAtNanos, takenByNanos) : gapSeenAtNanos;
  }
}
