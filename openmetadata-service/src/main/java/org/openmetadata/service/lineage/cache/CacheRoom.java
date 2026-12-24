package org.openmetadata.service.lineage.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Policy.Eviction;
import org.openmetadata.service.lineage.metrics.LineageMetrics;

/** How much of its memory a cache uses, and how often it has what is asked of it. */
final class CacheRoom {
  private static final double FULL = 0.9;

  private final String name;
  private final Eviction<?, ?> eviction;

  CacheRoom(final String name, final Cache<?, ?> cache) {
    this.name = name;
    this.eviction = cache.policy().eviction().orElseThrow();
    LineageMetrics.watchCache(name, this::bytes, eviction::getMaximum);
  }

  private long bytes() {
    return eviction.weightedSize().orElse(0);
  }

  void count(final int found, final int missing) {
    LineageMetrics.countLookups(name, found, missing, bytes() > eviction.getMaximum() * FULL);
  }
}
