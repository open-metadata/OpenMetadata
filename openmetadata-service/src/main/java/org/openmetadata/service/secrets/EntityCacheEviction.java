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

import java.util.List;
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

  final class Redis implements EntityCacheEviction {
    private final CacheProvider provider;
    private final CachedEntityDao entities;
    private final CachedReadBundle bundles;

    Redis(CacheProvider provider, CacheConfig config) {
      CacheKeys keys = new CacheKeys(config.redis.keyspace);
      this.provider = provider;
      this.entities = new CachedEntityDao(provider, keys, config);
      this.bundles = new CachedReadBundle(provider, keys, config);
    }

    private static Redis connect(CacheConfig config) {
      RedisCacheProvider provider = new RedisCacheProvider(config);
      if (!provider.available()) {
        provider.close();
        throw new SecretPathMigration.Refused(
            "Redis is configured (cache.provider: redis) but cannot be reached.");
      }
      return new Redis(provider, config);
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
