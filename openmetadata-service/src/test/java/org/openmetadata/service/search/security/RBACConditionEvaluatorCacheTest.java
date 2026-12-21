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
package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Cache;
import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class RBACConditionEvaluatorCacheTest {

  @BeforeEach
  void setUp() {
    PolicyPushdownCache.resize(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);
  }

  @AfterEach
  void tearDown() {
    PolicyPushdownCache.resize(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);
  }

  @Test
  void reusesCachedPushdownPlansForSameScopeAndSubject() {
    SubjectContext subject = subjectWithId(UUID.randomUUID());
    AtomicInteger computations = new AtomicInteger();

    String first =
        PolicyPushdownCache.get(
            "opensearch:test", subject, () -> "q-" + computations.incrementAndGet());
    String second =
        PolicyPushdownCache.get(
            "opensearch:test", subject, () -> "q-" + computations.incrementAndGet());

    assertSame(first, second);
    assertEquals(1, computations.get());
  }

  @Test
  void boundsUnifiedPolicyPushdownCacheToConfiguredSize() throws ReflectiveOperationException {
    PolicyPushdownCache.resize(16);
    for (int i = 0; i < 64; i++) {
      SubjectContext subject = subjectWithId(UUID.randomUUID());
      int index = i;
      PolicyPushdownCache.get("opensearch:test", subject, () -> "query-" + index);
    }

    Cache<?, ?> cache = getPushdownCache();
    cache.cleanUp();

    assertTrue(cache.estimatedSize() <= 16);
  }

  private static SubjectContext subjectWithId(UUID id) {
    User user = new User().withId(id).withName("user-" + id);
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(user);
    return subject;
  }

  private static Cache<?, ?> getPushdownCache() throws ReflectiveOperationException {
    Field field = PolicyPushdownCache.class.getDeclaredField("CACHE");
    field.setAccessible(true);
    return (Cache<?, ?>) field.get(null);
  }
}
