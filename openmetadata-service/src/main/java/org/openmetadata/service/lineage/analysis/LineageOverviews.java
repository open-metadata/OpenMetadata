package org.openmetadata.service.lineage.analysis;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.openmetadata.schema.api.lineage.LineageOverview;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.read.EdgeDetails;
import org.openmetadata.service.lineage.read.LineageReads;

/**
 * Counts how groups of assets depend on each other by going through every edge once. Nothing is
 * stored, so nothing can drift from the edges it is counted from
 * (ADR:2026-12-24-lineage-overviews-are-counted-when-opened).
 */
public final class LineageOverviews {
  /** An overview that is counted faster than this is counted every time, so it is always current. */
  private static final Duration FAST = Duration.ofSeconds(1);

  private static final Duration REUSED_FOR = Duration.ofMinutes(5);

  private record Kept(CountedOverview overview, long startedAt, boolean slow) {}

  private static final Cache<OverviewBy, Kept> LATEST =
      Caffeine.newBuilder()
          .maximumSize(OverviewBy.values().length)
          .expireAfterWrite(REUSED_FOR)
          .build();

  /** A count holds every asset of the catalog, about 40 bytes each, so one runs at a time. */
  private static final ReentrantLock COUNTING = new ReentrantLock();

  private LineageOverviews() {}

  /** {@code refresh} counts again even what takes long. */
  public static LineageOverview by(final OverviewBy by, final boolean refresh) {
    return latest(by, refresh).toAnswer();
  }

  /**
   * The same as a lineage of its own, which can be walked, with the edges that were there during
   * {@code window}. {@code details} reads what is stored of an edge someone drew.
   */
  public static GroupLineage asLineage(
      final OverviewBy by, final EdgeFilter window, final EdgeDetails details) {
    final boolean always = window.seenFrom() == null && window.seenTo() == null;
    return new GroupLineage(always ? latest(by, false) : during(by, window), details);
  }

  /**
   * The lineage that an entity of {@code type} is in: for a service, domain or data product the one
   * between those, and otherwise {@code reads}, the one between assets.
   */
  public static LineageReads lineageAround(
      final String type, final EdgeFilter window, final LineageReads reads) {
    return groupsOf(type)
        .map(by -> reads.over(asLineage(by, window, reads.details())))
        .orElse(reads);
  }

  /** The groups that entities of this type are. Empty for an asset. */
  public static Optional<OverviewBy> groupsOf(final String type) {
    final Optional<OverviewBy> groups =
        switch (type) {
          case Entity.DOMAIN -> Optional.of(OverviewBy.DOMAIN);
          case Entity.DATA_PRODUCT -> Optional.of(OverviewBy.DATA_PRODUCT);
          default -> Optional.empty();
        };
    return Entity.getServiceEntityTypes().contains(type) ? Optional.of(OverviewBy.SERVICE) : groups;
  }

  private static CountedOverview latest(final OverviewBy by, final boolean refresh) {
    final long askedAt = System.nanoTime();
    Kept kept = LATEST.getIfPresent(by);
    if (refresh || kept == null || !kept.slow()) {
      COUNTING.lock();
      try {
        kept = LATEST.getIfPresent(by);
        // One that started while this request waited knows everything written before it asked.
        if (kept == null || kept.startedAt() - askedAt < 0) {
          kept = count(by);
          LATEST.put(by, kept);
        }
      } finally {
        COUNTING.unlock();
      }
    }
    return kept.overview();
  }

  private static Kept count(final OverviewBy by) {
    final long startedAt = System.nanoTime();
    final CountedOverview overview = OverviewCounter.count(by, OverviewCounter::allPairsAfter);
    return new Kept(overview, startedAt, System.nanoTime() - startedAt > FAST.toNanos());
  }

  private static CountedOverview during(final OverviewBy by, final EdgeFilter window) {
    final long from = window.seenFrom() == null ? 0 : window.seenFrom();
    final long to = window.seenTo() == null ? Long.MAX_VALUE : window.seenTo();
    COUNTING.lock();
    try {
      return OverviewCounter.count(by, last -> OverviewCounter.pairsSeenAfter(last, from, to));
    } finally {
      COUNTING.unlock();
    }
  }
}
