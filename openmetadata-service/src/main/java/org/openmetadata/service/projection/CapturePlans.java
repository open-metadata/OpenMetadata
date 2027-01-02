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

package org.openmetadata.service.projection;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * What a capture decorator derives from a DAO method alone: parsed statements, selections and
 * parameter bindings. Jdbi decorates a handler again for every attachment, and an on-demand DAO
 * attaches on every call, so deriving these each time cost tens of microseconds per write.
 */
final class CapturePlans {
  // Bounded by the DAO methods a server declares, a few thousand, times the decorators.
  private static final Cache<Key, Object> PLANS = Caffeine.newBuilder().maximumSize(16_384).build();

  private CapturePlans() {}

  /** {@code owner} is the decorator whose fields the plan uses, or a class for a shared plan. */
  @SuppressWarnings("unchecked")
  static <T> T get(
      final Object owner, final Method method, final String purpose, final Supplier<T> build) {
    return (T) PLANS.get(new Key(owner, method, purpose), key -> build.get());
  }

  private record Key(Object owner, Method method, String purpose) {}
}
