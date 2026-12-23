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

package org.openmetadata.service.jdbi3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;

/**
 * Both sides of a relationship must survive until commit, so a writer share-locks them as endpoints.
 * A hard delete locks its rows exclusively before it sweeps their edges, and an update locks its own
 * row for rewrite before it writes any edge. Every lock takes its rows in id order. On PostgreSQL the
 * endpoint and rewrite locks do not conflict, so edits of two entities that link to each other cannot
 * deadlock. MySQL has no such pair of modes: there they can, and the outermost boundary replays the
 * victim. See ADR:2026-12-23-entity-writes-lock-their-own-row-then-share-lock-relationship-endpoints.
 */
final class EntityRelationshipLocks {
  private static final ThreadLocal<Boolean> RESTORING_PREVIOUS =
      ThreadLocal.withInitial(() -> false);

  private final Map<String, Set<String>> idsByType = new TreeMap<>();
  private final Map<String, Set<String>> goneByType = new HashMap<>();

  /**
   * Runs {@code restore}, which writes back the relationships of an entity's previous version. Who
   * they point to may have been deleted since, so a missing endpoint is reported by {@link
   * #bothExist} instead of refused: a later edit in the same session must not fail over it
   * (ADR:2026-12-23-a-version-restore-skips-relationship-endpoints-deleted-since).
   */
  static void whileRestoringPrevious(final Runnable restore) {
    final boolean outer = RESTORING_PREVIOUS.get();
    RESTORING_PREVIOUS.set(true);
    try {
      restore.run();
    } finally {
      RESTORING_PREVIOUS.set(outer);
    }
  }

  /** The two endpoints of an edge a writer is about to insert. */
  record Endpoints(String fromType, String fromId, String toType, String toId) {}

  /**
   * Locks the endpoints of every edge in {@code edges}, in order, and returns the edges whose
   * endpoints both exist. Outside a restore a missing endpoint fails the write instead.
   */
  static <E> List<E> lockWritable(final List<E> edges, final Function<E, Endpoints> endpointsOf) {
    final EntityRelationshipLocks locks = new EntityRelationshipLocks();
    for (final E edge : edges) {
      final Endpoints endpoints = endpointsOf.apply(edge);
      locks.add(endpoints.fromType(), endpoints.fromId());
      locks.add(endpoints.toType(), endpoints.toId());
    }
    locks.lockForWrite();
    return edges.stream()
        .filter(
            edge -> {
              final Endpoints endpoints = endpointsOf.apply(edge);
              return locks.bothExist(
                  endpoints.fromType(), endpoints.fromId(), endpoints.toType(), endpoints.toId());
            })
        .toList();
  }

  void add(String type, String id) {
    idsByType.computeIfAbsent(type, ignored -> new TreeSet<>()).add(id);
  }

  void lockForWrite() {
    idsByType.forEach(this::lockExisting);
  }

  /** Whether the locked rows include both endpoints; only a restore can find one missing. */
  boolean bothExist(
      final String fromType, final String fromId, final String toType, final String toId) {
    return exists(fromType, fromId) && exists(toType, toId);
  }

  private boolean exists(final String type, final String id) {
    return !goneByType.getOrDefault(type, Set.of()).contains(id);
  }

  private void lockExisting(String type, Set<String> ids) {
    // Time-series and synthetic endpoints have no row in an entity table.
    if (CustomPropertyReferences.hasEntityTable(type)) {
      final EntityDAO<?> dao = Entity.getEntityRepository(type).getDao();
      final Set<String> present =
          new HashSet<>(
              EntityDAO.queryInChunks(
                  List.copyOf(ids), chunk -> dao.lockEndpointIds(dao.getTableName(), chunk)));
      for (String id : ids) {
        if (!present.contains(id)) {
          refuseOrSkip(type, id);
        }
      }
    }
  }

  private void refuseOrSkip(final String type, final String id) {
    if (!RESTORING_PREVIOUS.get()) {
      throw EntityNotFoundException.byMessage(CatalogExceptionMessage.entityNotFound(type, id));
    }
    goneByType.computeIfAbsent(type, ignored -> new HashSet<>()).add(id);
  }

  /** Locks rows a hard delete is about to remove; conflicts with every endpoint lock. */
  static void lockExclusively(EntityDAO<?> dao, List<UUID> ids) {
    EntityDAO.queryInChunks(ordered(ids), chunk -> dao.lockIdsForUpdate(dao.getTableName(), chunk));
  }

  /** Locks rows an update is about to rewrite; see {@link EntityDAO#lockIdsForRewrite}. */
  static void lockForRewrite(final EntityDAO<?> dao, final List<UUID> ids) {
    EntityDAO.queryInChunks(
        ordered(ids), chunk -> dao.lockIdsForRewrite(dao.getTableName(), chunk));
  }

  private static List<String> ordered(final List<UUID> ids) {
    return ids.stream().map(UUID::toString).distinct().sorted().toList();
  }
}
