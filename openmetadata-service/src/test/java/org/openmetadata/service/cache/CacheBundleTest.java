/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.dropwizard.core.setup.Environment;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.lineage.LineageCacheKey;
import org.openmetadata.service.search.lineage.LineageGraphConfiguration;
import org.openmetadata.service.search.lineage.RedisLineageGraphCache;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.security.policyevaluator.SubjectCache;

/**
 * Per-JVM authorization caches exist whatever the cache provider is, so a policy, role or team
 * write has to reach them even when no Redis layer is configured.
 */
class CacheBundleTest {
  private static final String USER_NAME = "bundleUser";
  private static final AtomicInteger USER_VERSION = new AtomicInteger();
  private static EntityRepository<?> previousUserRepository;

  @BeforeAll
  static void registerUserRepository() throws ReflectiveOperationException {
    Map<String, EntityRepository<?>> repositories = entityRepositories();
    previousUserRepository = repositories.get(Entity.USER);
    UserRepository userRepository = mock(UserRepository.class);
    when(userRepository.getByName(
            isNull(), anyString(), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            invocation ->
                new User()
                    .withName(USER_NAME)
                    .withId(UUID.randomUUID())
                    .withDisplayName("v" + USER_VERSION.incrementAndGet()));
    repositories.put(Entity.USER, userRepository);
  }

  @AfterAll
  static void restoreUserRepository() throws ReflectiveOperationException {
    Map<String, EntityRepository<?>> repositories = entityRepositories();
    if (previousUserRepository == null) {
      repositories.remove(Entity.USER);
    } else {
      repositories.put(Entity.USER, previousUserRepository);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, EntityRepository<?>> entityRepositories()
      throws ReflectiveOperationException {
    Field registry = Entity.class.getDeclaredField("ENTITY_REPOSITORY_MAP");
    registry.setAccessible(true);
    return (Map<String, EntityRepository<?>>) registry.get(null);
  }

  @BeforeEach
  void startClean() throws ReflectiveOperationException {
    clearInvalidatables();
    SubjectCache.invalidateAll();
  }

  @AfterEach
  void restoreGlobalState() throws ReflectiveOperationException {
    clearInvalidatables();
    setStaticField("cacheProvider", null);
    setStaticField("cacheConfig", null);
    SubjectCache.invalidateAll();
  }

  @Test
  void nullCacheConfigStillDropsStaleAuthorizationEntries() {
    runBundleWith(null);

    assertWriteDropsCachedUserContext();
  }

  @Test
  void providerNoneStillDropsStaleAuthorizationEntries() {
    CacheConfig config = new CacheConfig();
    config.provider = CacheConfig.Provider.none;

    runBundleWith(config);

    assertWriteDropsCachedUserContext();
  }

  @Test
  void runningTheBundleTwiceKeepsInvalidationWorking() {
    runBundleWith(null);
    runBundleWith(null);

    assertWriteDropsCachedUserContext();
  }

  @Test
  void withoutTheBundleAWriteLeavesTheCachedEntryInPlace() {
    User warm = SubjectCache.getUserContext(USER_NAME);

    CacheBundle.invalidateEntity(Entity.USER, UUID.randomUUID(), USER_NAME.toLowerCase());

    assertSame(warm, SubjectCache.getUserContext(USER_NAME));
  }

  @Test
  void teamMembershipSignalBumpsGenerationWithoutEvictingUserContextOrThrashingOnUserWrites() {
    runBundleWith(null);
    User warm = SubjectCache.getUserContext(USER_NAME);
    long beforeGen = SubjectCache.membershipGeneration();

    // Ordinary user write (e.g. login/profile update) refreshes the user without bumping global
    // team membership generation.
    CacheBundle.invalidateEntity(Entity.USER, UUID.randomUUID(), USER_NAME.toLowerCase());
    assertEquals(beforeGen, SubjectCache.membershipGeneration());

    // Dedicated team-membership signal bumps membership generation without evicting unrelated user
    // contexts.
    User refreshed = SubjectCache.getUserContext(USER_NAME);
    CacheBundle.invalidateEntity(CacheInvalidationPubSub.TYPE_TEAM_MEMBERSHIP, null, null);
    assertEquals(beforeGen + 1, SubjectCache.membershipGeneration());
    assertSame(refreshed, SubjectCache.getUserContext(USER_NAME));
    assertNotEquals(warm.getDisplayName(), refreshed.getDisplayName());
  }

  @Test
  void redisInvalidatablesFanOutEntityWritesToSearchLineageGraphCache()
      throws ReflectiveOperationException {
    InMemoryCacheProvider provider = new InMemoryCacheProvider();
    CacheConfig config = new CacheConfig();
    config.provider = CacheConfig.Provider.redis;
    config.lineageTtlSeconds = 60;
    config.redis.keyspace = "om:test";
    setStaticField("cacheProvider", provider);
    setStaticField("cacheConfig", config);
    CacheBundle.registerRedisInvalidatables();

    RedisLineageGraphCache searchLineageCache =
        new RedisLineageGraphCache(LineageGraphConfiguration.getDefault());
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(2));
    searchLineageCache.put(key, new SearchLineageResult().withNodes(Map.of()));
    assertTrue(searchLineageCache.get(key).isPresent());

    CacheBundle.invalidateEntity(Entity.TABLE, UUID.randomUUID(), "svc.db.orders");

    assertFalse(
        searchLineageCache.get(key).isPresent(),
        "CacheBundle.invalidateEntity must fan out to RedisLineageGraphCache.invalidator()");
  }

  @Test
  void entityRepositoryIndirectInvalidationDropsSearchLineageGraphHash()
      throws ReflectiveOperationException {
    InMemoryCacheProvider provider = new InMemoryCacheProvider();
    CacheConfig config = new CacheConfig();
    config.provider = CacheConfig.Provider.redis;
    config.lineageTtlSeconds = 60;
    config.redis.keyspace = "om:test";
    setStaticField("cacheProvider", provider);
    setStaticField("cacheConfig", config);

    RedisLineageGraphCache searchLineageCache =
        new RedisLineageGraphCache(LineageGraphConfiguration.getDefault());
    LineageCacheKey key =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(2));
    searchLineageCache.put(key, new SearchLineageResult().withNodes(Map.of()));
    assertTrue(searchLineageCache.get(key).isPresent());

    EntityRepository.invalidateCacheForEntity(Entity.TABLE, UUID.randomUUID(), "svc.db.orders");

    assertFalse(
        searchLineageCache.get(key).isPresent(),
        "EntityRepository.invalidateCacheForEntity must evict cached search-lineage graphs");
  }

  @Test
  void entityRepositoryIndirectInvalidationDropsSearchLineageForNonCacheableEntityType()
      throws ReflectiveOperationException {
    InMemoryCacheProvider provider = new InMemoryCacheProvider();
    CacheConfig config = new CacheConfig();
    config.provider = CacheConfig.Provider.redis;
    config.lineageTtlSeconds = 60;
    config.redis.keyspace = "om:test";
    setStaticField("cacheProvider", provider);
    setStaticField("cacheConfig", config);

    RedisLineageGraphCache searchLineageCache =
        new RedisLineageGraphCache(LineageGraphConfiguration.getDefault());
    LineageCacheKey domainKey =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("finance.domain").withDownstreamDepth(2));
    searchLineageCache.put(domainKey, new SearchLineageResult().withNodes(Map.of()));
    assertTrue(searchLineageCache.get(domainKey).isPresent());

    // Relationship cascades pass fqn=null and must remain a no-op for non-cacheable types.
    EntityRepository.invalidateCacheForEntity(Entity.DOMAIN, UUID.randomUUID(), null);
    assertTrue(searchLineageCache.get(domainKey).isPresent());

    EntityRepository.invalidateCacheForEntity(Entity.DOMAIN, UUID.randomUUID(), "finance.domain");
    assertFalse(
        searchLineageCache.get(domainKey).isPresent(),
        "EntityRepository.invalidateCacheForEntity must evict search-lineage cache for non-cacheable entity types when fqn is present");
  }

  @Test
  void searchClientsInvalidateRedisLineageCacheBeforeBuilderInitialization()
      throws ReflectiveOperationException {
    InMemoryCacheProvider provider = new InMemoryCacheProvider();
    CacheConfig config = new CacheConfig();
    config.provider = CacheConfig.Provider.redis;
    config.lineageTtlSeconds = 60;
    config.redis.keyspace = "om:test";
    setStaticField("cacheProvider", provider);
    setStaticField("cacheConfig", config);

    RedisLineageGraphCache searchLineageCache =
        new RedisLineageGraphCache(LineageGraphConfiguration.getDefault());
    LineageCacheKey esKey =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.orders").withDownstreamDepth(2));
    LineageCacheKey osKey =
        LineageCacheKey.fromRequest(
            new SearchLineageRequest().withFqn("svc.db.customers").withDownstreamDepth(2));
    searchLineageCache.put(esKey, new SearchLineageResult().withNodes(Map.of()));
    searchLineageCache.put(osKey, new SearchLineageResult().withNodes(Map.of()));

    // Passing null config leaves lineageGraphBuilder uninitialized (same state as a freshly
    // started pod before its first lineage read).
    ElasticSearchClient esClient = new ElasticSearchClient(null);
    OpenSearchClient osClient = new OpenSearchClient(null);

    esClient.invalidateLineageCache("svc.db.orders");
    osClient.invalidateLineageCache("svc.db.customers");

    assertFalse(
        searchLineageCache.get(esKey).isPresent(),
        "ElasticSearchClient must evict Redis search-lineage hash even before lineageGraphBuilder initializes");
    assertFalse(
        searchLineageCache.get(osKey).isPresent(),
        "OpenSearchClient must evict Redis search-lineage hash even before lineageGraphBuilder initializes");
  }

  private void assertWriteDropsCachedUserContext() {
    String before = SubjectCache.getUserContext(USER_NAME).getDisplayName();

    CacheBundle.invalidateEntity(Entity.USER, UUID.randomUUID(), USER_NAME.toLowerCase());

    String after = SubjectCache.getUserContext(USER_NAME).getDisplayName();
    assertNotEquals(before, after, "the write must have forced a reload of the user");
  }

  private static void runBundleWith(CacheConfig cacheConfig) {
    OpenMetadataApplicationConfig applicationConfig = mock(OpenMetadataApplicationConfig.class);
    when(applicationConfig.getCacheConfig()).thenReturn(cacheConfig);
    new CacheBundle().run(applicationConfig, mock(Environment.class));
  }

  @SuppressWarnings("unchecked")
  private static void clearInvalidatables() throws ReflectiveOperationException {
    Field registry = CacheBundle.class.getDeclaredField("INVALIDATABLES");
    registry.setAccessible(true);
    ((List<Invalidatable>) registry.get(null)).clear();
  }

  private static void setStaticField(String name, Object value)
      throws ReflectiveOperationException {
    Field field = CacheBundle.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(null, value);
  }
}
