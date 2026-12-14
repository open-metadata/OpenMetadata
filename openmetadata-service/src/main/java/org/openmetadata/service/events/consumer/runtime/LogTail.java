package org.openmetadata.service.events.consumer.runtime;

import java.util.List;
import java.util.OptionalLong;
import java.util.function.Supplier;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.ScanPage;

/**
 * The only scan of new rows on this server: offsets, types, times and sizes, never JSON. It starts,
 * and starts again after a failover, at the lowest committed position of the log consumers this
 * server runs, not at the head: an offset below the head may belong to an insert that has not
 * committed yet, and every offset a turn reads must first pass the gap policy. A paused consumer is
 * left out: it takes no turn, so nothing it would read needs that check while it is paused, and one
 * paused far behind would otherwise hold every consumer at the head until the scan had walked its
 * whole backlog. Until the first scan no turn reads anything. Each scan starts at the last row it read, inclusive, and checks the row
 * is still there unchanged: a database failover can lose recent commits. A missing row older than
 * the retention period, less a margin, was deleted by retention instead.
 */
final class LogTail {
  /** How a scan ended. */
  enum Round {
    MOVED,
    FULL_PAGE,
    FAILOVER
  }

  private final LogReader reader;
  private final GapPolicy gaps;
  private final RuntimeSettings settings;
  private final RuntimeEvents events;
  private final Supplier<OptionalLong> lowestPosition;
  private volatile Heads heads = Heads.startingAt(0);
  private boolean started;
  private long lastWrittenAt;

  LogTail(
      LogReader reader,
      RuntimeSettings settings,
      RuntimeEvents events,
      Supplier<OptionalLong> lowestPosition) {
    this.reader = reader;
    this.gaps = new GapPolicy(settings.gapWait());
    this.settings = settings;
    this.events = events;
    this.lowestPosition = lowestPosition;
  }

  Heads heads() {
    return heads;
  }

  Round scan(long nowNanos) {
    if (!started) {
      restart(nowNanos);
      started = true;
    }
    long last = heads.scanned();
    ScanPage page = reader.scan(last, settings.scanPage());
    Round round;
    if (lastRowKept(page, last)) {
      round = advance(rowsAfter(page, last), last, nowNanos);
    } else if (deletedByRetention()) {
      round = afterRetention(page, nowNanos);
    } else {
      restart(nowNanos);
      events.failover();
      round = Round.FAILOVER;
    }
    return round;
  }

  // At the lowest committed position, kept within what retention left and never past the head;
  // with no log consumer to wait for, at the head. Every offset up to the head was taken by now.
  private void restart(long nowNanos) {
    long newest = reader.newestOffset();
    gaps.takenBy(newest, nowNanos);
    long keptFrom = Math.max(0, reader.oldestOffset() - 1);
    long from = lowestPosition.get().orElse(newest);
    heads = Heads.startingAt(Math.min(Math.max(from, keptFrom), newest));
    lastWrittenAt = 0;
  }

  // The row the last scan ended on is still there, unchanged; before the first scan its time is not
  // known yet, and the row itself is enough.
  private boolean lastRowKept(ScanPage page, long last) {
    boolean startsAtLast = !page.rows().isEmpty() && page.rows().getFirst().offset() == last;
    if (startsAtLast && lastWrittenAt == 0) {
      lastWrittenAt = page.rows().getFirst().writtenAt();
    }
    return last == 0 || page.startsWith(last, lastWrittenAt);
  }

  // Rows deleted by retention leave no gap to wait at: the scan goes on after them.
  private Round afterRetention(ScanPage page, long nowNanos) {
    Round round = Round.MOVED;
    if (!page.rows().isEmpty()) {
      round = advance(page.rows(), page.rows().getFirst().offset() - 1, nowNanos);
    }
    return round;
  }

  private static List<ScanPage.ScannedRow> rowsAfter(ScanPage page, long last) {
    return !page.rows().isEmpty() && page.rows().getFirst().offset() == last
        ? page.rowsAfterFirst()
        : page.rows();
  }

  private Round advance(List<ScanPage.ScannedRow> rows, long last, long nowNanos) {
    GapPolicy.Admitted admitted = gaps.admit(last, rows, nowNanos);
    if (admitted.steppedOver()) {
      events.offsetGapSteppedOver();
    }
    if (!admitted.rows().isEmpty()) {
      lastWrittenAt = admitted.rows().getLast().writtenAt();
      heads = heads.advance(admitted.rows());
    }
    return admitted.rows().size() >= settings.scanPage() - 1 ? Round.FULL_PAGE : Round.MOVED;
  }

  // The row the last scan ended on is gone. Retention deleted it if it was older than the
  // retention period less a margin, or if its time was never known; on an idle log that is the
  // normal case. A recent row that is gone was lost by a failover.
  private boolean deletedByRetention() {
    long horizon =
        reader.databaseNow()
            - settings.retention().toMillis()
            + RuntimeSettings.RETENTION_MARGIN.toMillis();
    return lastWrittenAt == 0 || lastWrittenAt < horizon;
  }
}
