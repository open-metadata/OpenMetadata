/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search.lineage;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.cache.CacheStats;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheKeys;
import org.openmetadata.service.cache.CacheMetrics;
import org.openmetadata.service.cache.CacheProvider;
import org.openmetadata.service.cache.CacheValueCodec;
import org.openmetadata.service.cache.EntityCacheBypass;
import org.openmetadata.service.cache.Invalidatable;

/**
 * Redis-backed implementation of {@link LineageGraphCache} using the shared {@link CacheProvider}
 * infrastructure (ADR:2026-12-17-search-lineage-graph-cache-uses-redis).
 *
 * <p>Storage shape: one Redis hash per root FQN ({@code <ns>:lineage:sgraph:{<fqnHash>}}) whose
 * fields are SHA-256 digests of the canonicalized {@link LineageCacheKey} variants and whose values
 * are GZIP-compressed {@link SearchLineageResult} JSON blobs via {@link CacheValueCodec}. Each hit
 * deserializes a fresh copy so per-caller RBAC filtering stays isolated
 * (ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view).
 *
 * <p>When Redis caching is not configured ({@code cache.provider: none}) or {@code
 * lineageTtlSeconds <= 0}, all operations degrade to clean no-ops with zero JVM heap usage.
 */
@Slf4j
public class RedisLineageGraphCache implements LineageGraphCache {

  private static final String METRICS_LAYER = "search_lineage";
  private static final int FIELD_HASH_BYTES = 16;
  private static final String NULL_MARKER = "<null>";

  /** Outlives every cached variant, so an idle keyspace keeps reading under one stamp. */
  private static final Duration VERSION_TTL = Duration.ofDays(1);

  private static final Invalidatable INVALIDATOR =
      (type, id, fqn) -> {
        if (fqn != null && !fqn.isEmpty()) {
          CacheProvider provider = CacheBundle.getCacheProvider();
          CacheConfig cacheConfig = CacheBundle.getCacheConfig();
          // Intentionally omit provider.available(): RedisCacheProvider records del() calls made
          // while its circuit breaker is open in unconfirmedWrites so stale keys are evicted on
          // recovery, while NoopCacheProvider handles del() as a no-op.
          if (isCacheConfigured(provider, cacheConfig)) {
            invalidateRootHash(provider, new CacheKeys(cacheConfig.redis.keyspace), fqn);
          }
        }
      };

  private static final ThreadLocal<MessageDigest> SHA256 =
      ThreadLocal.withInitial(
          () -> {
            try {
              return MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
              throw new IllegalStateException("SHA-256 unavailable from JVM provider", e);
            }
          });

  private final LineageGraphConfiguration config;
  private final Supplier<CacheProvider> providerSupplier;
  private final Supplier<CacheConfig> cacheConfigSupplier;
  private final AtomicLong hitCount = new AtomicLong();
  private final AtomicLong missCount = new AtomicLong();

  public RedisLineageGraphCache(LineageGraphConfiguration config) {
    this(config, CacheBundle::getCacheProvider, CacheBundle::getCacheConfig);
  }

  public RedisLineageGraphCache(
      LineageGraphConfiguration config,
      Supplier<CacheProvider> providerSupplier,
      Supplier<CacheConfig> cacheConfigSupplier) {
    this.config = config;
    this.providerSupplier = providerSupplier;
    this.cacheConfigSupplier = cacheConfigSupplier;
  }

  @Override
  public Optional<SearchLineageResult> get(LineageCacheKey key) {
    Optional<SearchLineageResult> result = Optional.empty();
    ActiveCache active = resolveActiveCache();
    if (hasValidFqn(key) && !EntityCacheBypass.isSkipped() && active != null) {
      result = readEntry(active, key);
    }
    return result;
  }

  @Override
  public void put(LineageCacheKey key, SearchLineageResult result) {
    ActiveCache active = resolveActiveCache();
    if (hasValidFqn(key) && result != null && !EntityCacheBypass.isSkipped() && active != null) {
      int nodeCount = result.getNodes() != null ? result.getNodes().size() : 0;
      if (nodeCount > config.getMediumGraphThreshold()) {
        LOG.warn(
            "Skipping Redis cache for large graph ({} nodes > {} threshold): fqn={}",
            nodeCount,
            config.getMediumGraphThreshold(),
            key.getFqn());
      } else {
        writeEntry(active, key, result, nodeCount);
      }
    }
  }

  @Override
  public void invalidate(LineageCacheKey key) {
    ActiveCache configured = resolveConfiguredCache();
    if (hasValidFqn(key) && configured != null) {
      try {
        String hashKey = configured.keys().searchLineageGraphHash(key.getFqn());
        Optional<String> version =
            configured.provider().get(configured.keys().searchLineageGraphVersion());
        if (version.isPresent()) {
          String field = fieldForKey(key) + "@" + version.get();
          configured.provider().hdel(hashKey, field);
          LOG.debug("Search lineage cache HDEL key={} field={}", hashKey, field);
        } else {
          // Without the stamp the variant cannot be named (Redis is down), so its root goes.
          configured.provider().del(hashKey);
          LOG.debug("Search lineage cache DEL key={} (version unknown)", hashKey);
        }
      } catch (Exception e) {
        LOG.debug("Search lineage cache HDEL failed fqn={}", key.getFqn(), e);
        recordError();
      }
    }
  }

  @Override
  public void invalidateAll() {
    ActiveCache active = resolveActiveCache();
    if (active != null) {
      String pattern = active.keys().searchLineageGraphPattern();
      try {
        long deleted = active.provider().scanDelete(pattern);
        LOG.info("Search lineage cache INVALIDATE_ALL pattern={} deleted={}", pattern, deleted);
      } catch (Exception e) {
        LOG.debug("Search lineage cache scanDelete failed pattern={}", pattern, e);
        recordError();
      }
    }
  }

  /**
   * Rotates the version stamp, so no cached variant of any root is read again. A delete, soft delete
   * or restore takes this path: the asset may sit in any root's cached page, and only the root's own
   * hash is known to the per-root invalidation that lineage writes use.
   */
  @Override
  public void invalidateEveryRoot() {
    ActiveCache configured = resolveConfiguredCache();
    if (configured != null) {
      rotateVersion(configured.provider(), configured.keys());
    }
  }

  /** {@link #invalidateEveryRoot} for a server whose lineage builder has not started yet. */
  public static void invalidateEveryRootShared() {
    CacheProvider provider = CacheBundle.getCacheProvider();
    CacheConfig cacheConfig = CacheBundle.getCacheConfig();
    if (isCacheConfigured(provider, cacheConfig)) {
      rotateVersion(provider, new CacheKeys(cacheConfig.redis.keyspace));
    }
  }

  private static void rotateVersion(CacheProvider provider, CacheKeys keys) {
    try {
      provider.set(keys.searchLineageGraphVersion(), UUID.randomUUID().toString(), VERSION_TTL);
      LOG.debug("Search lineage cache version rotated");
    } catch (Exception e) {
      LOG.debug("Search lineage cache version rotation failed", e);
      recordError();
    }
  }

  /** The cached field for {@code key}: its digest under the current version stamp. */
  @VisibleForTesting
  static String versionedField(CacheProvider provider, CacheKeys keys, LineageCacheKey key) {
    return fieldForKey(key) + "@" + currentVersion(provider, keys);
  }

  private static String currentVersion(CacheProvider provider, CacheKeys keys) {
    String versionKey = keys.searchLineageGraphVersion();
    String candidate = UUID.randomUUID().toString();
    return provider
        .get(versionKey)
        .orElseGet(
            () ->
                provider.setIfAbsent(versionKey, candidate, VERSION_TTL)
                    ? candidate
                    : provider.get(versionKey).orElse(candidate));
  }

  @Override
  public void invalidateIfGraphContains(String fqn) {
    ActiveCache configured = resolveConfiguredCache();
    if (fqn != null && !fqn.isEmpty() && configured != null) {
      invalidateRootHash(configured.provider(), configured.keys(), fqn);
    }
  }

  @Override
  public CacheStats getStats() {
    return new CacheStats(hitCount.get(), missCount.get(), 0L, 0L, 0L, 0L);
  }

  @Override
  public long size() {
    long count = 0L;
    ActiveCache active = resolveActiveCache();
    if (active != null) {
      try {
        long scanned = active.provider().scanCount(active.keys().searchLineageGraphPattern());
        count = Math.max(0L, scanned);
      } catch (Exception e) {
        LOG.debug("Search lineage cache scanCount failed", e);
      }
    }
    return count;
  }

  /**
   * Returns a singleton {@link Invalidatable} adapter registered with {@link CacheBundle} so entity
   * writes and remote-pod invalidations drop cached search-lineage graphs rooted at the entity's
   * FQN.
   */
  public static Invalidatable invalidator() {
    return INVALIDATOR;
  }

  static void invalidateRootHash(CacheProvider provider, CacheKeys keys, String fqn) {
    try {
      String hashKey = keys.searchLineageGraphHash(fqn);
      provider.del(hashKey);
      LOG.debug("Search lineage cache invalidated root fqn={} key={}", fqn, hashKey);
    } catch (Exception e) {
      LOG.debug("Search lineage cache invalidate failed fqn={}", fqn, e);
      recordError();
    }
  }

  private Optional<SearchLineageResult> readEntry(ActiveCache active, LineageCacheKey key) {
    Optional<SearchLineageResult> result = Optional.empty();
    try {
      String hashKey = active.keys().searchLineageGraphHash(key.getFqn());
      String field = versionedField(active.provider(), active.keys(), key);
      Optional<String> stored = active.provider().hget(hashKey, field);
      if (stored.isPresent()) {
        result = decodeEntry(active.provider(), hashKey, field, stored.get(), key);
      } else {
        missCount.incrementAndGet();
        recordMiss();
      }
    } catch (Exception e) {
      missCount.incrementAndGet();
      recordError();
      LOG.debug("Search lineage cache HGET failed fqn={}", key.getFqn(), e);
    }
    return result;
  }

  private Optional<SearchLineageResult> decodeEntry(
      CacheProvider provider, String hashKey, String field, String stored, LineageCacheKey key) {
    Optional<SearchLineageResult> result = Optional.empty();
    try {
      String json = CacheValueCodec.decode(stored);
      SearchLineageResult parsed = JsonUtils.readValue(json, SearchLineageResult.class);
      if (parsed != null) {
        hitCount.incrementAndGet();
        recordHit();
        LOG.debug("Search lineage cache HIT key={}", key);
        result = Optional.of(parsed);
      } else {
        missCount.incrementAndGet();
        recordMiss();
      }
    } catch (Exception e) {
      missCount.incrementAndGet();
      recordMiss();
      recordError();
      LOG.debug("Evicting corrupted search lineage cache entry key={} field={}", hashKey, field, e);
      evictCorruptField(provider, hashKey, field);
    }
    return result;
  }

  private void writeEntry(
      ActiveCache active, LineageCacheKey key, SearchLineageResult result, int nodeCount) {
    try {
      String hashKey = active.keys().searchLineageGraphHash(key.getFqn());
      String field = versionedField(active.provider(), active.keys(), key);
      String json = JsonUtils.pojoToJson(result);
      String encoded = CacheValueCodec.encode(json, active.cacheConfig().compressionThresholdBytes);
      if (CacheValueCodec.exceedsMaxEntrySize(encoded, active.cacheConfig().maxEntrySizeBytes)) {
        LOG.debug(
            "Skipping search lineage cache write (entry {} bytes > max {} bytes): fqn={}",
            CacheValueCodec.encodedByteSize(encoded),
            active.cacheConfig().maxEntrySizeBytes,
            key.getFqn());
      } else {
        // Plain HSET + EXPIRE NX matches CachedLineage so subsequent variant writes on a hot root
        // never extend the TTL window of earlier cached variants.
        active.provider().hset(hashKey, Map.of(field, encoded));
        active.provider().expireIfAbsent(hashKey, Duration.ofSeconds(active.ttlSeconds()));
        recordWrite();
        LOG.debug(
            "Search lineage cache PUT fqn={} nodes={} field={}", key.getFqn(), nodeCount, field);
      }
    } catch (Exception e) {
      recordError();
      LOG.debug("Search lineage cache HSET failed fqn={}", key.getFqn(), e);
    }
  }

  private static boolean hasValidFqn(LineageCacheKey key) {
    return key != null && key.getFqn() != null && !key.getFqn().isEmpty();
  }

  private void evictCorruptField(CacheProvider provider, String hashKey, String field) {
    try {
      provider.hdel(hashKey, field);
    } catch (Exception e) {
      LOG.debug(
          "Failed to evict corrupted search lineage field key={} field={}", hashKey, field, e);
    }
  }

  private ActiveCache resolveActiveCache() {
    ActiveCache configured = resolveConfiguredCache();
    return configured != null && configured.provider().available() ? configured : null;
  }

  private ActiveCache resolveConfiguredCache() {
    ActiveCache configured = null;
    CacheProvider provider = providerSupplier.get();
    CacheConfig cacheConfig = cacheConfigSupplier.get();
    if (isCacheConfigured(provider, cacheConfig)) {
      int ttlSeconds = effectiveTtlSeconds(cacheConfig);
      if (ttlSeconds > 0) {
        configured =
            new ActiveCache(
                provider, cacheConfig, new CacheKeys(cacheConfig.redis.keyspace), ttlSeconds);
      }
    }
    return configured;
  }

  private static boolean isCacheConfigured(CacheProvider provider, CacheConfig cacheConfig) {
    return provider != null
        && cacheConfig != null
        && cacheConfig.provider != CacheConfig.Provider.none
        && cacheConfig.redis != null
        && cacheConfig.redis.keyspace != null
        && !cacheConfig.redis.keyspace.isEmpty()
        && cacheConfig.lineageTtlSeconds > 0;
  }

  private int effectiveTtlSeconds(CacheConfig cacheConfig) {
    int configuredTtl = config.getCacheTTLSeconds();
    return configuredTtl > 0
        ? Math.min(configuredTtl, cacheConfig.lineageTtlSeconds)
        : cacheConfig.lineageTtlSeconds;
  }

  /**
   * Produces a deterministic 32-hex-char SHA-256 digest covering every field of {@link
   * LineageCacheKey}, preserving null-vs-false distinctions and order-independent field sets.
   */
  static String fieldForKey(LineageCacheKey key) {
    StringBuilder canonical = new StringBuilder(256);
    appendField(canonical, key.getFqn());
    appendField(canonical, key.getEntityType());
    appendNullable(canonical, key.getRootId());
    appendField(canonical, Integer.toString(key.getUpstreamDepth()));
    appendField(canonical, Integer.toString(key.getDownstreamDepth()));
    appendField(canonical, key.getQueryFilter());
    appendField(canonical, key.getColumnFilter());
    appendNullable(canonical, key.getPreservePaths());
    appendField(canonical, key.getDirection());
    appendNullable(canonical, key.getIsConnectedVia());
    appendField(canonical, Integer.toString(key.getFrom()));
    appendField(canonical, Integer.toString(key.getSize()));
    appendField(canonical, Integer.toString(key.getNodeDepth()));
    appendNullable(canonical, key.getIncludePaginationInfo());
    appendField(canonical, Integer.toString(key.getPaginationUpstreamDepth()));
    appendField(canonical, Integer.toString(key.getPaginationDownstreamDepth()));
    appendNullable(canonical, key.getStartTime());
    appendNullable(canonical, key.getEndTime());
    appendField(canonical, Integer.toString(key.getLayerFrom()));
    appendField(canonical, Integer.toString(key.getLayerSize()));
    appendNullable(canonical, key.getIncludeDeleted());
    appendSortedSet(canonical, key.getIncludeSourceFields());

    MessageDigest digest = SHA256.get();
    digest.reset();
    byte[] hash = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(hash, 0, FIELD_HASH_BYTES);
  }

  private static void appendField(StringBuilder out, String value) {
    if (value == null) {
      out.append(NULL_MARKER).append('|');
    } else {
      out.append(value.length()).append(':').append(value).append('|');
    }
  }

  private static void appendNullable(StringBuilder out, Object value) {
    appendField(out, value == null ? null : value.toString());
  }

  private static void appendSortedSet(StringBuilder out, Set<String> values) {
    if (values == null || values.isEmpty()) {
      out.append("0:|");
    } else {
      List<String> sorted = new ArrayList<>(values);
      Collections.sort(sorted);
      out.append(sorted.size()).append(':');
      for (String value : sorted) {
        appendField(out, value);
      }
      out.append('|');
    }
  }

  private static void recordHit() {
    CacheMetrics metrics = CacheMetrics.getInstance();
    if (metrics != null) {
      metrics.recordLayerHit(METRICS_LAYER);
    }
  }

  private static void recordMiss() {
    CacheMetrics metrics = CacheMetrics.getInstance();
    if (metrics != null) {
      metrics.recordLayerMiss(METRICS_LAYER);
    }
  }

  private static void recordWrite() {
    CacheMetrics metrics = CacheMetrics.getInstance();
    if (metrics != null) {
      metrics.recordLayerWrite(METRICS_LAYER);
    }
  }

  private static void recordError() {
    CacheMetrics metrics = CacheMetrics.getInstance();
    if (metrics != null) {
      metrics.recordError();
    }
  }

  private record ActiveCache(
      CacheProvider provider, CacheConfig cacheConfig, CacheKeys keys, int ttlSeconds) {}
}
