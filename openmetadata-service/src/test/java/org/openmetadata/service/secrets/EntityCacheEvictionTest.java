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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheProvider;
import org.openmetadata.service.util.FullyQualifiedName;

class EntityCacheEvictionTest {

  @Test
  void withoutRedisThereIsNothingToEvict() {
    CacheConfig none = new CacheConfig();

    try (EntityCacheEviction eviction = EntityCacheEviction.open(none)) {
      eviction.evict("databaseService", UUID.randomUUID(), "warehouse");
    }
    try (EntityCacheEviction eviction = EntityCacheEviction.open(null)) {
      eviction.evict("databaseService", UUID.randomUUID(), "warehouse");
    }
  }

  @Test
  void aRewrittenEntityLeavesTheSharedCacheUnderItsIdAndItsName() {
    CacheProvider redis = mock(CacheProvider.class);
    List<String> deleted = new ArrayList<>();
    UUID id = UUID.randomUUID();

    try (EntityCacheEviction eviction =
        new EntityCacheEviction.Redis(
            redis, keys -> deleted.addAll(List.of(keys)), redisConfig())) {
      eviction.evict("databaseService", id, "warehouse");
    }

    assertTrue(deleted.stream().anyMatch(key -> key.contains(id.toString())), deleted.toString());
    String nameHash = FullyQualifiedName.buildHash("warehouse");
    assertTrue(deleted.stream().anyMatch(key -> key.endsWith(nameHash)), deleted.toString());
    verify(redis, never()).del(any(String[].class));
    verify(redis).close();
  }

  @Test
  void aDeleteRedisRefusesFailsTheEvictionInsteadOfPassingForDone() {
    CacheProvider redis = mock(CacheProvider.class);
    EntityCacheEviction eviction =
        new EntityCacheEviction.Redis(
            redis,
            keys -> {
              throw new IllegalStateException(
                  "READONLY You can't write against a read only replica");
            },
            redisConfig());

    assertThrows(
        IllegalStateException.class,
        () -> eviction.evict("databaseService", UUID.randomUUID(), "warehouse"));
  }

  private static CacheConfig redisConfig() {
    CacheConfig config = new CacheConfig();
    config.provider = CacheConfig.Provider.redis;
    return config;
  }
}
