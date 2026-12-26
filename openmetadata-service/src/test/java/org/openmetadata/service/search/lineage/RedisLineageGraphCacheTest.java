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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.cache.CacheStats;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.lineage.GraphPerformanceConfig;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheKeys;
import org.openmetadata.service.cache.CacheProvider;
import org.openmetadata.service.cache.CacheValueCodec;
import org.openmetadata.service.cache.EntityCacheBypass;
import org.openmetadata.service.cache.InMemoryCacheProvider;
import org.openmetadata.service.cache.NoopCacheProvider;

class RedisLineageGraphCacheTest {

  private static final String KEYSPACE = "om:test";

  private InMemoryCacheProvider provider;
  private CacheConfig cacheConfig;
  private LineageGraphConfiguration lineageConfig;
  private RedisLineageGraphCache cache;

  @BeforeEach
  void setUp() {
    provider = new InMemoryCacheProvider();
    cacheConfig = new CacheConfig();
    cacheConfig.provider = CacheConfig.Provider.redis;
    cacheConfig.lineageTtlSeconds = 60;
    cacheConfig.compressionThresholdBytes = 2048;
    cacheConfig.maxEntrySizeBytes = 0;
    cacheConfig.redis.keyspace = KEYSPACE;
    lineageConfig = LineageGraphConfiguration.getDefault();
    cache = new RedisLineageGraphCache(lineageConfig, () -> provider, () -> cacheConfig);
  }

  @Test
  void cacheMissAndHitRoundTripWithReaderIsolation() {
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withUpstreamDepth(2));
    assertFalse(cache.get(key).isPresent());

    SearchLineageResult stored = createResult(15);
    cache.put(key, stored);
    stored.getNodes().clear();

    SearchLineageResult firstRead = cache.get(key).orElseThrow();
    assertEquals(15, firstRead.getNodes().size());
    firstRead.getNodes().clear();

    SearchLineageResult secondRead = cache.get(key).orElseThrow();
    assertEquals(15, secondRead.getNodes().size());
    CacheStats stats = cache.getStats();
    assertEquals(2, stats.hitCount());
    assertEquals(1, stats.missCount());
  }

  @Test
  void compressesLargePayloadsAndCapsEntrySize() {
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.wide").withDownstreamDepth(3));
    cache.put(key, createResult(120));

    CacheKeys keys = new CacheKeys(KEYSPACE);
    String hashKey = keys.searchLineageGraphHash("svc.db.wide");
    String field = RedisLineageGraphCache.versionedField(provider, keys, key);
    String stored = provider.hget(hashKey, field).orElseThrow();
    assertTrue(
        CacheValueCodec.isCompressed(stored),
        "Payloads above compressionThresholdBytes must be stored GZIP-compressed");
    assertEquals(Duration.ofSeconds(60), provider.ttlFor(hashKey).orElseThrow());

    cacheConfig.maxEntrySizeBytes = 100;
    LineageCacheKey oversizedKey =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.oversized").withDownstreamDepth(3));
    cache.put(oversizedKey, createResult(120));
    assertFalse(
        cache.get(oversizedKey).isPresent(),
        "Entries exceeding maxEntrySizeBytes must not be written to Redis");
  }

  @Test
  void skipsGraphsAboveMediumGraphThreshold() {
    LineageGraphConfiguration smallThreshold =
        new LineageGraphConfiguration(
            new GraphPerformanceConfig()
                .withSmallGraphThreshold(5)
                .withMediumGraphThreshold(10)
                .withMaxInMemoryNodes(20)
                .withSmallGraphBatchSize(5)
                .withMediumGraphBatchSize(5)
                .withLargeGraphBatchSize(5)
                .withStreamingBatchSize(5)
                .withEnableCaching(true)
                .withCacheTTLSeconds(300)
                .withMaxCachedGraphs(10)
                .withEnableProgressTracking(false)
                .withProgressReportInterval(100)
                .withUseScrollForLargeGraphs(true)
                .withScrollTimeoutMinutes(5));
    RedisLineageGraphCache bounded =
        new RedisLineageGraphCache(smallThreshold, () -> provider, () -> cacheConfig);

    LineageCacheKey key =
        LineageCacheKey.fromRequest(new SearchLineageRequest().withFqn("svc.db.huge"));
    bounded.put(key, createResult(11));

    assertFalse(bounded.get(key).isPresent());
  }

  @Test
  void effectiveTtlTakesMinimumOfLineageSettingsAndCacheConfigAndPreservesInitialExpiry() {
    cacheConfig.lineageTtlSeconds = 60;
    LineageCacheKey keyA =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.root").withUpstreamDepth(1));
    LineageCacheKey keyB =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.root").withUpstreamDepth(2));

    cache.put(keyA, createResult(3));
    CacheKeys keys = new CacheKeys(KEYSPACE);
    String hashKey = keys.searchLineageGraphHash("svc.db.root");
    assertEquals(Duration.ofSeconds(60), provider.ttlFor(hashKey).orElseThrow());

    // Writing a second variant under the same root must not replace the initial TTL via EXPIRE NX.
    cacheConfig.lineageTtlSeconds = 120;
    cache.put(keyB, createResult(4));
    assertEquals(Duration.ofSeconds(60), provider.ttlFor(hashKey).orElseThrow());

    // When CacheConfig.lineageTtlSeconds exceeds LineageGraphConfiguration.cacheTTLSeconds (300s),
    // the shorter LineageSettings TTL must cap the new root hash.
    cacheConfig.lineageTtlSeconds = 600;
    LineageCacheKey cappedKey =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.capped").withUpstreamDepth(1));
    cache.put(cappedKey, createResult(2));
    String cappedHashKey = keys.searchLineageGraphHash("svc.db.capped");
    assertEquals(Duration.ofSeconds(300), provider.ttlFor(cappedHashKey).orElseThrow());
  }

  @Test
  void invalidateKeyDropsOnlyThatVariantAndInvalidateRootDropsAllVariants() {
    LineageCacheKey depth1 =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(1));
    LineageCacheKey depth2 =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(2));
    LineageCacheKey otherRoot =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.customers").withDownstreamDepth(1));

    cache.put(depth1, createResult(2));
    cache.put(depth2, createResult(4));
    cache.put(otherRoot, createResult(3));
    assertEquals(2L, cache.size());

    cache.invalidate(depth1);
    assertFalse(cache.get(depth1).isPresent());
    assertTrue(cache.get(depth2).isPresent());

    cache.invalidateIfGraphContains("svc.db.orders");
    assertFalse(cache.get(depth2).isPresent());
    assertTrue(cache.get(otherRoot).isPresent());
    assertEquals(1L, cache.size());

    cache.invalidateAll();
    assertFalse(cache.get(otherRoot).isPresent());
    assertEquals(0L, cache.size());
  }

  /** A deleted asset may sit in any root's cached page, so a delete drops every root at once. */
  @Test
  void invalidateEveryRootDropsEveryCachedVariantOfEveryRoot() {
    LineageCacheKey orders =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(1));
    LineageCacheKey customers =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.customers").withUpstreamDepth(2));
    cache.put(orders, createResult(2));
    cache.put(customers, createResult(3));

    cache.invalidateEveryRoot();

    assertFalse(cache.get(orders).isPresent());
    assertFalse(cache.get(customers).isPresent());
    cache.put(orders, createResult(2));
    assertTrue(cache.get(orders).isPresent(), "a variant cached after the delete is read again");
  }

  @Test
  void invalidatorAdapterDropsRootHashThroughCacheBundle() {
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(2));
    cache.put(key, createResult(5));
    assertTrue(cache.get(key).isPresent());

    try (MockedStatic<CacheBundle> bundle = mockStatic(CacheBundle.class)) {
      bundle.when(CacheBundle::getCacheProvider).thenReturn(provider);
      bundle.when(CacheBundle::getCacheConfig).thenReturn(cacheConfig);

      RedisLineageGraphCache.invalidator().invalidate("table", UUID.randomUUID(), "svc.db.orders");
    }

    assertFalse(cache.get(key).isPresent());
    assertEquals(
        RedisLineageGraphCache.invalidator(),
        RedisLineageGraphCache.invalidator(),
        "invalidator() must return a singleton so CacheBundle.registerInvalidatable stays idempotent");
  }

  @Test
  void evictsCorruptedPayloadOnRead() {
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.corrupt").withUpstreamDepth(1));
    CacheKeys keys = new CacheKeys(KEYSPACE);
    String hashKey = keys.searchLineageGraphHash("svc.db.corrupt");
    String field = RedisLineageGraphCache.versionedField(provider, keys, key);
    provider.hset(hashKey, Map.of(field, "om:gz1:not-valid-base64!!!"));

    assertFalse(cache.get(key).isPresent());
    assertFalse(
        provider.hget(hashKey, field).isPresent(),
        "Corrupted cache entries must be evicted on read");
  }

  @Test
  void degradesToNoopWhenRedisDisabledOrTtlZeroOrBypassed() {
    RedisLineageGraphCache noopCache =
        new RedisLineageGraphCache(lineageConfig, NoopCacheProvider::new, () -> cacheConfig);
    LineageCacheKey key =
        LineageCacheKey.fromRequest(new SearchLineageRequest().withFqn("svc.db.orders"));
    noopCache.put(key, createResult(5));
    assertFalse(noopCache.get(key).isPresent());
    assertEquals(0L, noopCache.size());

    cacheConfig.lineageTtlSeconds = 0;
    cache.put(key, createResult(5));
    assertFalse(cache.get(key).isPresent());

    cacheConfig.lineageTtlSeconds = 60;
    try (var ignored = EntityCacheBypass.skip()) {
      cache.put(key, createResult(5));
      assertFalse(cache.get(key).isPresent());
    }
    assertFalse(cache.get(key).isPresent());

    CacheProvider spyProvider = mock(CacheProvider.class);
    CacheConfig noneConfig = new CacheConfig();
    noneConfig.provider = CacheConfig.Provider.none;
    noneConfig.lineageTtlSeconds = 60;
    RedisLineageGraphCache noneCache =
        new RedisLineageGraphCache(lineageConfig, () -> spyProvider, () -> noneConfig);
    noneCache.put(key, createResult(5));
    assertFalse(noneCache.get(key).isPresent());
    noneCache.invalidate(key);
    noneCache.invalidateIfGraphContains("svc.db.orders");
    verify(spyProvider, never()).hdel(anyString(), anyString());
    verify(spyProvider, never()).del(anyString());
  }

  @Test
  void ignoresEmptyOrMalformedFqnWithoutThrowing() {
    LineageCacheKey emptyKey = LineageCacheKey.fromRequest(new SearchLineageRequest().withFqn(""));
    cache.put(emptyKey, createResult(2));
    assertFalse(cache.get(emptyKey).isPresent());
    assertEquals(0L, cache.size());

    // EntityLink strings throw IllegalArgumentException in FullyQualifiedName.buildHash;
    // cache methods must absorb that so callers' invalidation pipelines are not aborted.
    LineageCacheKey linkKey =
        LineageCacheKey.fromRequest(new SearchLineageRequest().withFqn("<#E::table::svc.db.t>"));
    cache.put(linkKey, createResult(2));
    assertFalse(cache.get(linkKey).isPresent());
    cache.invalidate(linkKey);
    cache.invalidateIfGraphContains("<#E::table::svc.db.t>");
  }

  @Test
  void degradesGracefullyWhenProviderThrows() {
    CacheProvider failing = mock(CacheProvider.class);
    when(failing.available()).thenReturn(true);
    when(failing.hget(anyString(), anyString())).thenThrow(new RuntimeException("redis down"));
    doThrow(new RuntimeException("redis down")).when(failing).hset(anyString(), anyMap());
    RedisLineageGraphCache resilient =
        new RedisLineageGraphCache(lineageConfig, () -> failing, () -> cacheConfig);
    LineageCacheKey key =
        LineageCacheKey.fromRequest(new SearchLineageRequest().withFqn("svc.db.orders"));

    resilient.put(key, createResult(3));
    assertFalse(resilient.get(key).isPresent());
  }

  @Test
  void pointInvalidationsStillReachProviderWhileCircuitBreakerIsOpen() {
    CacheProvider unavailable = mock(CacheProvider.class);
    when(unavailable.available()).thenReturn(false);
    RedisLineageGraphCache outageCache =
        new RedisLineageGraphCache(lineageConfig, () -> unavailable, () -> cacheConfig);
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(2));
    CacheKeys keys = new CacheKeys(KEYSPACE);
    String hashKey = keys.searchLineageGraphHash("svc.db.orders");

    // Without the version stamp the variant cannot be named, so its whole root goes.
    outageCache.invalidate(key);
    verify(unavailable).del(hashKey);

    outageCache.invalidateIfGraphContains("svc.db.orders");
    verify(unavailable, times(2)).del(hashKey);

    outageCache.invalidateEveryRoot();
    verify(unavailable).set(eq(keys.searchLineageGraphVersion()), anyString(), any());

    outageCache.invalidateAll();
    verify(unavailable, never()).scanDelete(anyString());

    try (MockedStatic<CacheBundle> bundle = mockStatic(CacheBundle.class)) {
      bundle.when(CacheBundle::getCacheProvider).thenReturn(unavailable);
      bundle.when(CacheBundle::getCacheConfig).thenReturn(cacheConfig);

      RedisLineageGraphCache.invalidator().invalidate("table", UUID.randomUUID(), "svc.db.other");
    }
    verify(unavailable).del(keys.searchLineageGraphHash("svc.db.other"));
  }

  @Test
  void fieldForKeyDifferentiatesAllVariantsAndIsOrderIndependentForSourceFields() {
    SearchLineageRequest base =
        new SearchLineageRequest()
            .withFqn("svc.db.orders")
            .withUpstreamDepth(2)
            .withIncludeSourceFields(Set.of("columns", "tags"));
    SearchLineageRequest reorderedFields =
        new SearchLineageRequest()
            .withFqn("svc.db.orders")
            .withUpstreamDepth(2)
            .withIncludeSourceFields(Set.of("tags", "columns"));
    SearchLineageRequest includeDeletedFalse =
        new SearchLineageRequest()
            .withFqn("svc.db.orders")
            .withUpstreamDepth(2)
            .withIncludeDeleted(false)
            .withIncludeSourceFields(Set.of("columns", "tags"));

    assertEquals(
        RedisLineageGraphCache.fieldForKey(LineageCacheKey.fromRequest(base)),
        RedisLineageGraphCache.fieldForKey(LineageCacheKey.fromRequest(reorderedFields)));
    assertNotEquals(
        RedisLineageGraphCache.fieldForKey(LineageCacheKey.fromRequest(base)),
        RedisLineageGraphCache.fieldForKey(LineageCacheKey.fromRequest(includeDeletedFalse)));
  }

  private static SearchLineageResult createResult(int nodeCount) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    for (int i = 0; i < nodeCount; i++) {
      String fqn = "svc.db.schema.table_" + i;
      nodes.put(
          fqn,
          new NodeInformation()
              .withNodeDepth(i % 3)
              .withEntity(Map.of("fullyQualifiedName", fqn, "name", "table_" + i)));
    }
    return new SearchLineageResult().withNodes(nodes);
  }
}
