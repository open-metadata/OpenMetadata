package org.openmetadata.service.apps.bundles.insights.search;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Decides what a Data Insights data stream needs so its disk follows its retention. Each entity
 * type's stream used to live in a single backing index forever: retention deletes only mark
 * documents deleted, a sealed index is never merged again to reclaim them, and every run deletes
 * and re-adds a day of documents. Rolling the stream over periodically lets whole expired indexes
 * be dropped, and expunging a sealed index's deleted documents gives their disk back.
 * ADR:2026-12-16-data-insights-streams-roll-over-and-drop-expired-backing-indexes
 */
public final class DataAssetsRetentionPlanner {
  static final long MIN_ROLLOVER_AGE_MILLIS = TimeUnit.DAYS.toMillis(7);
  static final long MIN_ROLLOVER_BYTES = 512L * 1024 * 1024;
  static final long MAX_WRITE_INDEX_BYTES = 30L * 1024 * 1024 * 1024;
  static final double EXPUNGE_DELETED_SHARE = 0.25;

  /** One backing index of a stream; {@code newestTimestamp} is null when it holds no document. */
  public record BackingIndex(
      String name,
      long docs,
      long deletedDocs,
      long primaryBytes,
      long createdAt,
      Long newestTimestamp) {}

  public record Plan(List<String> delete, boolean rollover, List<String> expunge) {
    public boolean isEmpty() {
      return delete.isEmpty() && !rollover && expunge.isEmpty();
    }
  }

  private DataAssetsRetentionPlanner() {}

  /**
   * <ul>
   *   <li>Delete a sealed backing index that is empty, or whose newest document is older than the
   *       retention. Never the write index.
   *   <li>Roll over the write index once it is at least a quarter of the retention old (at least a
   *       week) and has 512 MB of primary data, or whenever it reaches 30 GB; small streams are not
   *       rolled, so they do not fill the cluster with shards.
   *   <li>Expunge the deleted documents of a sealed index kept, once they are a quarter of it.
   * </ul>
   *
   * <p>A retention of zero or less deletes nothing by age.
   */
  public static Plan plan(
      List<BackingIndex> indexes, String writeIndex, long now, int retentionDays) {
    long retentionMillis = TimeUnit.DAYS.toMillis(Math.max(0, retentionDays));
    List<String> delete = new ArrayList<>();
    List<String> expunge = new ArrayList<>();
    boolean rollover = false;
    for (BackingIndex index : indexes) {
      if (index.name().equals(writeIndex)) {
        rollover = needsRollover(index, now, retentionMillis);
      } else if (isExpired(index, now, retentionMillis)) {
        delete.add(index.name());
      } else if (deletedShare(index) >= EXPUNGE_DELETED_SHARE) {
        expunge.add(index.name());
      }
    }
    return new Plan(List.copyOf(delete), rollover, List.copyOf(expunge));
  }

  private static boolean isExpired(BackingIndex index, long now, long retentionMillis) {
    return index.docs() == 0
        || (retentionMillis > 0
            && index.newestTimestamp() != null
            && index.newestTimestamp() <= now - retentionMillis);
  }

  private static boolean needsRollover(BackingIndex writeIndex, long now, long retentionMillis) {
    long minAge = Math.max(MIN_ROLLOVER_AGE_MILLIS, retentionMillis / 4);
    return writeIndex.primaryBytes() >= MAX_WRITE_INDEX_BYTES
        || (now - writeIndex.createdAt() >= minAge
            && writeIndex.primaryBytes() >= MIN_ROLLOVER_BYTES);
  }

  private static double deletedShare(BackingIndex index) {
    long all = index.docs() + index.deletedDocs();
    return all == 0 ? 0 : (double) index.deletedDocs() / all;
  }
}
