package org.openmetadata.service.lineage.sync;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ChangeDAO.Change;

/**
 * Tells a cache which assets changed, on this server or any other, before a read answers from it.
 *
 * <p>An id is handed out before its transaction commits, so a slow write can turn up behind ids that
 * were read already. An id that is skipped is therefore remembered, and looked for again until it
 * turns up or is older than anything the cache can still hold.
 */
public final class LineageChangeReader {
  /** What this reads, so it can be tested without a database. */
  public interface Changes {
    long last();

    List<Change> after(long last, int limit);

    List<Change> find(List<Long> ids);
  }

  /** What is told what changed. */
  public interface Listener {
    void changed(Set<Integer> nodeKeys);

    void everythingMayHaveChanged();
  }

  /** With more changes than this waiting, starting afresh is quicker than dropping each. */
  static final int MAX_CHANGES = 2_000;

  /** More missing ids than this are not worth asking for before every read. */
  static final int MAX_GAPS = 1_000;

  private final Changes changes;
  private final Listener listener;
  private final Duration entriesLiveFor;
  private final LongSupplier nanoClock;
  private final ReentrantLock lock = new ReentrantLock();
  private final Map<Long, Long> gaps = new HashMap<>();
  private long last = -1;
  private long readStartedAt;

  public LineageChangeReader(
      final Changes changes,
      final Listener listener,
      final Duration entriesLiveFor,
      final LongSupplier nanoClock) {
    this.changes = changes;
    this.listener = listener;
    this.entriesLiveFor = entriesLiveFor;
    this.nanoClock = nanoClock;
  }

  /**
   * Returns once the cache knows every change that was committed before this was called. Reads that
   * arrive together wait for one look at the log.
   */
  public void catchUp() {
    final long askedAt = nanoClock.getAsLong();
    lock.lock();
    try {
      // A look that started after this read arrived has seen all this read needs to know.
      if (last < 0 || readStartedAt - askedAt <= 0) {
        readStartedAt = nanoClock.getAsLong();
        read();
      }
    } finally {
      lock.unlock();
    }
  }

  /** How many ids are still missing. */
  public int gaps() {
    lock.lock();
    try {
      return gaps.size();
    } finally {
      lock.unlock();
    }
  }

  private void read() {
    if (last < 0) {
      startAfresh();
    } else {
      final List<Change> found = new ArrayList<>(changes.after(last, MAX_CHANGES + 1));
      if (found.size() > MAX_CHANGES) {
        startAfresh();
      } else {
        noteGaps(found);
        found.addAll(late());
        final Set<Integer> changed = new HashSet<>();
        found.forEach(change -> changed.add(change.nodeKey()));
        if (!changed.isEmpty()) {
          listener.changed(changed);
        }
      }
    }
  }

  private void noteGaps(final List<Change> found) {
    for (final Change change : found) {
      noteMissing(last + 1, change.changeId());
      last = change.changeId();
    }
    if (gaps.size() > MAX_GAPS) {
      startAfresh();
    }
  }

  private void noteMissing(final long from, final long before) {
    for (long missing = from; missing < before && gaps.size() <= MAX_GAPS; missing++) {
      gaps.put(missing, readStartedAt);
    }
  }

  private List<Change> late() {
    gaps.values().removeIf(since -> readStartedAt - since > entriesLiveFor.toNanos());
    final List<Change> late = gaps.isEmpty() ? List.of() : changes.find(List.copyOf(gaps.keySet()));
    late.forEach(change -> gaps.remove(change.changeId()));
    return late;
  }

  /**
   * Forgets everything and goes on from the end of the log. A write that has its id and has not
   * committed yet lies just before that end, so the last ids that are missing there are looked for.
   */
  private void startAfresh() {
    final long end = changes.last();
    final long lookedBackTo = Math.max(0, end - MAX_GAPS);
    gaps.clear();
    last = lookedBackTo;
    for (final Change change : changes.after(lookedBackTo, MAX_GAPS)) {
      noteMissing(last + 1, change.changeId());
      last = change.changeId();
    }
    listener.everythingMayHaveChanged();
  }
}
