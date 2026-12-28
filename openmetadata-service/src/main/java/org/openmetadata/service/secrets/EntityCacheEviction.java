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

package org.openmetadata.service.secrets;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheKeys;
import org.openmetadata.service.cache.CacheProvider;
import org.openmetadata.service.cache.CachedEntityDao;
import org.openmetadata.service.cache.CachedEntityDao.EntityKey;
import org.openmetadata.service.cache.CachedReadBundle;
import org.openmetadata.service.cache.RedisCacheProvider;

/**
 * Drops a rewritten entity from the shared Redis cache. That cache outlives a server restart, so a
 * row rewritten outside the servers would otherwise be served with its old references.
 */
interface EntityCacheEviction extends AutoCloseable {

  void evict(String entityType, UUID id, String fullyQualifiedName);

  @Override
  void close();

  static EntityCacheEviction none() {
    return new EntityCacheEviction() {
      @Override
      public void evict(String entityType, UUID id, String fullyQualifiedName) {
        // Without a shared cache the restart that applies the new settings clears every cache.
      }

      @Override
      public void close() {
        // Nothing was opened.
      }
    };
  }

  /**
   * @throws SecretPathMigration.Refused when Redis is configured but cannot be reached, since the
   *     servers would then keep serving rewritten rows with their old references
   */
  static EntityCacheEviction open(CacheConfig config) {
    return config != null && config.provider == CacheConfig.Provider.redis
        ? Redis.connect(config)
        : none();
  }

  /** Deletes keys, and throws when Redis does not. */
  @FunctionalInterface
  interface Deleter {
    void delete(String... keys);
  }

  final class Redis implements EntityCacheEviction {
    private final CacheProvider provider;
    private final CachedEntityDao entities;
    private final CachedReadBundle bundles;

    /**
     * The cache layers name the keys to drop, and {@code deleter} drops them. {@code
     * RedisCacheProvider.del} logs a failure and returns, which would report a row as evicted while
     * Redis still serves its old references.
     */
    Redis(CacheProvider provider, Deleter deleter, CacheConfig config) {
      CacheKeys keys = new CacheKeys(config.redis.keyspace);
      CacheProvider checked = new DeleteThrough(provider, deleter);
      this.provider = provider;
      this.entities = new CachedEntityDao(checked, keys, config);
      this.bundles = new CachedReadBundle(checked, keys, config);
    }

    private static Redis connect(CacheConfig config) {
      RedisCacheProvider provider = new RedisCacheProvider(config);
      if (!provider.available() || provider.getSyncCommands() == null) {
        provider.close();
        throw new SecretPathMigration.Refused(
            "Redis is configured (cache.provider: redis) but cannot be reached.");
      }
      return new Redis(provider, keys -> provider.getSyncCommands().del(keys), config);
    }

    /** The provider, with deletes sent through the deleter. */
    private record DeleteThrough(CacheProvider provider, Deleter deleter) implements CacheProvider {
      @Override
      public void del(String... keys) {
        deleter.delete(keys);
      }

      @Override
      public Optional<String> get(String key) {
        return provider.get(key);
      }

      @Override
      public void set(String key, String value, Duration ttl) {
        provider.set(key, value, ttl);
      }

      @Override
      public boolean setIfAbsent(String key, String value, Duration ttl) {
        return provider.setIfAbsent(key, value, ttl);
      }

      @Override
      public Optional<String> hget(String key, String field) {
        return provider.hget(key, field);
      }

      @Override
      public void hset(String key, Map<String, String> fields, Duration ttl) {
        provider.hset(key, fields, ttl);
      }

      @Override
      public void hdel(String key, String... fields) {
        provider.hdel(key, fields);
      }

      @Override
      public boolean available() {
        return provider.available();
      }

      @Override
      public Map<String, Object> getStats() {
        return provider.getStats();
      }

      @Override
      public void close() {
        // The eviction closes the provider it was given.
      }
    }

    @Override
    public void evict(String entityType, UUID id, String fullyQualifiedName) {
      entities.invalidateEntities(List.of(new EntityKey(entityType, id, fullyQualifiedName)));
      bundles.invalidate(entityType, id);
    }

    @Override
    public void close() {
      provider.close();
    }
  }
}
