package org.openmetadata.service.search;

import java.util.function.Supplier;

/**
 * Whether a search document update forces an index refresh before it returns. A live edit does, so
 * the editor's next search reads it. Background work that writes many entities, such as a periodic
 * workflow batch, runs {@link #withoutForcedRefresh}: its updates become searchable at the index's
 * next scheduled refresh (every second by default) instead of each forcing a refresh of its own,
 * which turns every write into a new Lucene segment and loads the cluster users search on.
 * ADR:2026-11-23-periodic-batch-writes-read-once-and-leave-search-refresh-to-the-index
 */
public final class SearchRefreshPolicy {
  private static final ThreadLocal<Boolean> DEFERRED = new ThreadLocal<>();

  private SearchRefreshPolicy() {}

  public static boolean refreshesOnWrite() {
    return !Boolean.TRUE.equals(DEFERRED.get());
  }

  /** Runs {@code work} on this thread with its search document updates left to scheduled refresh. */
  public static <R> R withoutForcedRefresh(Supplier<R> work) {
    Boolean previous = DEFERRED.get();
    DEFERRED.set(Boolean.TRUE);
    try {
      return work.get();
    } finally {
      if (previous == null) {
        DEFERRED.remove();
      } else {
        DEFERRED.set(previous);
      }
    }
  }
}
