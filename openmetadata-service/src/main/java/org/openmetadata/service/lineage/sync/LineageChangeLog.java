package org.openmetadata.service.lineage.sync;

import java.util.Collection;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.sql.EdgeHistory;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ChangeDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ChangeDAO.NewChange;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Notes, in the transaction that changes an edge, the assets whose neighbours changed. A server that
 * keeps neighbours in memory reads it to learn what to drop, so nothing has to run on a timer. It is
 * written before the first such reader ships: during a rolling upgrade an older server's writes must
 * already be in it.
 */
public final class LineageChangeLog {
  /** Longer than any entry a reader may keep. */
  private static final long KEPT_MS = TimeUnit.HOURS.toMillis(1);

  private static final int WRITES_BETWEEN_CLEANUPS = 100;
  private static final int CLEANUP_ROWS = 2_000;

  private final LongSupplier clock;
  private final EdgeHistory history;
  private final IntSupplier historyDays;
  private final AtomicLong writes = new AtomicLong();

  public LineageChangeLog(
      final LongSupplier clock, final EdgeHistory history, final IntSupplier historyDays) {
    this.clock = clock;
    this.history = history;
    this.historyDays = historyDays;
  }

  public void record(final Collection<Integer> nodeKeys) {
    if (!nodeKeys.isEmpty()) {
      final long now = clock.getAsLong();
      changes().add(nodeKeys.stream().distinct().map(key -> new NewChange(key, now)).toList());
      if (writes.incrementAndGet() % WRITES_BETWEEN_CLEANUPS == 0) {
        // After the commit: old rows are the same for every writer, and deleting them inside the
        // transaction would make lineage writes wait for one another.
        PostCommitActionQueue.runOrDefer(() -> cleanUp(now));
      }
    }
  }

  private void cleanUp(final long now) {
    changes().deleteBefore(now - KEPT_MS, CLEANUP_ROWS);
    history.deleteBefore(now - TimeUnit.DAYS.toMillis(historyDays.getAsInt()), CLEANUP_ROWS);
  }

  private static ChangeDAO changes() {
    return Entity.getCollectionDAO().lineageChangeDAO();
  }
}
