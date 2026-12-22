/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Shares the ancestors loaded for inheritance between the entities one step of a request reads, so
 * authorizing two tables of one schema walks schema, database and service once.
 *
 * <p>Nothing is shared outside an open scope. An earlier per-thread memo without one kept serving a
 * parent from before it changed on threads that never serve a request, so open a scope only around
 * reads, never around a write or a transaction, and close it with try-with-resources. A nested scope
 * starts empty. Loaded ancestors are shared as they are: inheritance copies what it takes from them.
 */
public final class SharedInheritanceScope implements AutoCloseable {

  /** Dropping the oldest ancestor past this only costs another load. */
  private static final int MAX_ANCESTORS = 100;

  private static final ThreadLocal<SharedInheritanceScope> CURRENT = new ThreadLocal<>();

  private record AncestorKey(String entityType, UUID id, Set<String> fields, Include include) {}

  private final SharedInheritanceScope enclosing;
  private final Map<AncestorKey, EntityInterface<?>> ancestors =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(
            final Map.Entry<AncestorKey, EntityInterface<?>> eldest) {
          return size() > MAX_ANCESTORS;
        }
      };

  private SharedInheritanceScope(final SharedInheritanceScope enclosing) {
    this.enclosing = enclosing;
  }

  public static SharedInheritanceScope open() {
    final SharedInheritanceScope scope = new SharedInheritanceScope(CURRENT.get());
    CURRENT.set(scope);
    return scope;
  }

  /** The ancestor loaded earlier in the open scope, else what {@code loader} returns. */
  public static EntityInterface<?> load(
      final String entityType,
      final UUID id,
      final Fields fields,
      final Include include,
      final Supplier<? extends EntityInterface<?>> loader) {
    final SharedInheritanceScope scope = CURRENT.get();
    return scope == null
        ? loader.get()
        : scope.loadOnce(
            new AncestorKey(entityType, id, Set.copyOf(fields.getFieldList()), include), loader);
  }

  private EntityInterface<?> loadOnce(
      final AncestorKey key, final Supplier<? extends EntityInterface<?>> loader) {
    EntityInterface<?> ancestor = ancestors.get(key);
    if (ancestor == null) {
      // Not computeIfAbsent: loading an ancestor loads its own parent through this same map.
      ancestor = loader.get();
      ancestors.put(key, ancestor);
    }
    return ancestor;
  }

  /**
   * Scopes close in the reverse of the order they opened, on the thread that opened them. Any other
   * close stops sharing on this thread before it fails: restoring {@code enclosing} could bring back
   * a scope that is already closed, whose ancestors a reused thread would then keep serving.
   */
  @Override
  public void close() {
    if (CURRENT.get() != this) {
      CURRENT.remove();
      throw new IllegalStateException(
          "A SharedInheritanceScope must be closed once, on its own thread, innermost first");
    }
    if (enclosing == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(enclosing);
    }
  }
}
