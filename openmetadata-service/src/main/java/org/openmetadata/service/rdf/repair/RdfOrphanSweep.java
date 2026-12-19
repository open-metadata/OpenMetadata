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
package org.openmetadata.service.rdf.repair;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.rdf.RdfEntityLiveness;

/**
 * Removes from the RDF store the entities that are no longer live: a hard or soft delete whose live
 * write was lost leaves its entity in the graph, and nothing else would remove it. Listing a type's
 * projections means scanning them, so a type is listed only when the store holds more projections
 * of it than the table has live rows; the graph holds the live catalog only
 * (ADR:2026-10-26-the-rdf-graph-projects-the-live-catalog-only), so in step the counts match. A type
 * is listed by the first hex digit of its ids, one query each, and every id without a live row is
 * queued for a refresh, which removes it.
 */
@Slf4j
public class RdfOrphanSweep {
  static final List<String> ID_PREFIXES =
      List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "a", "b", "c", "d", "e", "f");
  static final int IDS_PER_LOOKUP = 1000;

  private final RdfProjectedEntities projected;
  private final RdfEntityLiveness liveness;
  private final BiConsumer<String, UUID> refresh;

  /**
   * @param liveness which entities the graph may hold
   * @param refresh queues a refresh of one entity's projection
   */
  public RdfOrphanSweep(
      final RdfProjectedEntities projected,
      final RdfEntityLiveness liveness,
      final BiConsumer<String, UUID> refresh) {
    this.projected = projected;
    this.liveness = liveness;
    this.refresh = refresh;
  }

  /**
   * Queues the removal of the projected entities of {@code entityTypes} without a live row. A
   * type that fails is logged and left to the next sweep.
   *
   * @param heartbeat run after each id prefix, to keep the pass's lock
   * @return how many were queued
   */
  public long sweep(final List<String> entityTypes, final Runnable heartbeat) {
    final Map<String, Long> projectedCounts = projected.counts();
    long queued = 0;
    for (final String entityType : entityTypes) {
      queued += sweepType(entityType, projectedCounts.getOrDefault(entityType, 0L), heartbeat);
    }
    return queued;
  }

  private long sweepType(
      final String entityType, final long projectedCount, final Runnable heartbeat) {
    long queued = 0;
    try {
      final EntityDAO<?> rows = Entity.getEntityRepository(entityType).getDao();
      if (projectedCount > liveRows(rows)) {
        for (final String idPrefix : ID_PREFIXES) {
          queued += removeGone(entityType, projected.ids(entityType, idPrefix));
          heartbeat.run();
        }
      }
    } catch (RuntimeException e) {
      LOG.warn("RDF repair could not sweep {} entities; the next sweep tries again", entityType, e);
    }
    if (queued > 0) {
      LOG.info(
          "RDF repair queued the removal of {} {} entities without a live row", queued, entityType);
    }
    return queued;
  }

  /** A table without a deleted column holds live rows only, and filtering on it would fail. */
  private static long liveRows(final EntityDAO<?> rows) {
    final Include include = rows.supportsSoftDelete() ? Include.NON_DELETED : Include.ALL;
    return rows.listCount(new ListFilter(include));
  }

  private long removeGone(final String entityType, final List<String> projectedIds) {
    long queued = 0;
    for (int start = 0; start < projectedIds.size(); start += IDS_PER_LOOKUP) {
      final List<UUID> ids =
          projectedIds
              .subList(start, Math.min(start + IDS_PER_LOOKUP, projectedIds.size()))
              .stream()
              .map(UUID::fromString)
              .toList();
      final Set<UUID> live = liveness.liveIds(entityType, ids);
      for (final UUID id : ids) {
        if (!live.contains(id)) {
          refresh.accept(entityType, id);
          queued++;
        }
      }
    }
    return queued;
  }
}
