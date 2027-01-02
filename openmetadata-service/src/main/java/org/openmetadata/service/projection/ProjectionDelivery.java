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

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.search.SearchRepository;

/**
 * Brings one target in line with the current database state of a batch of entities of one type.
 * Delivery reads the state after its work was claimed, so a later commit dirties the entity again
 * and is delivered by a later pass: the last delivery always carries the latest committed state.
 */
public interface ProjectionDelivery {
  ProjectionTarget target();

  /** The production delivery for each target. */
  static Map<ProjectionTarget, ProjectionDelivery> forTargets(final Set<ProjectionTarget> targets) {
    final Map<ProjectionTarget, ProjectionDelivery> deliveries =
        new EnumMap<>(ProjectionTarget.class);
    for (final ProjectionTarget target : targets) {
      deliveries.put(
          target,
          switch (target) {
            case SEARCH -> new Search();
            case RDF -> new Rdf();
          });
    }
    return deliveries;
  }

  /** Returns the ids whose projection did not reach the target; the rest are delivered. */
  Set<UUID> deliver(String entityType, List<UUID> ids);

  /** Search documents are rebuilt whole from the database, as a reindex builds them. */
  final class Search implements ProjectionDelivery {
    @Override
    public ProjectionTarget target() {
      return ProjectionTarget.SEARCH;
    }

    /**
     * A context memory's document carries its embedding and chunk documents, which its live
     * pipeline keeps or clears by the memory's content fingerprint. A document rebuilt from the
     * database has neither, so memories keep only their live writes.
     */
    private static final Set<String> LIVE_ONLY = Set.of(Entity.CONTEXT_MEMORY);

    @Override
    @SuppressWarnings("unchecked")
    public Set<UUID> deliver(final String entityType, final List<UUID> ids) {
      final SearchRepository search = Entity.getSearchRepository();
      if (search == null) {
        // Not initialized yet: completing the claims would lose them.
        return Set.copyOf(ids);
      }
      if (!ProjectionSources.isProjectedType(entityType) || LIVE_ONLY.contains(entityType)) {
        return Set.of();
      }
      final EntityRepository<EntityInterface<?>> repository =
          (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(entityType);
      final List<EntityInterface<?>> found = repository.find(ids, Include.ALL);
      repository.hydrateForSearchIndex(found);
      final Set<UUID> present =
          found.stream().map(EntityInterface::getId).collect(Collectors.toSet());
      final Set<UUID> failed = new HashSet<>(search.writeProjectedDocuments(entityType, found));
      failed.addAll(
          search.removeProjectedDocuments(
              entityType, ids.stream().filter(id -> !present.contains(id)).toList()));
      return failed;
    }
  }

  /**
   * RDF deliveries join the durable live RDF queue, whose single ordered writer refreshes each
   * entity from its current state. Writing the graph directly would race that writer, block on a
   * maintenance pause, and mark the projection degraded for a failure the journal retries itself.
   */
  final class Rdf implements ProjectionDelivery {
    @Override
    public ProjectionTarget target() {
      return ProjectionTarget.RDF;
    }

    @Override
    public Set<UUID> deliver(final String entityType, final List<UUID> ids) {
      if (!ProjectionSources.isProjectedType(entityType)) {
        return Set.of();
      }
      try {
        RdfUpdater.refreshEntities(
            ids.stream().map(id -> new EntityReference().withType(entityType).withId(id)).toList());
        return Set.of();
      } catch (RuntimeException failure) {
        return Set.copyOf(ids);
      }
    }
  }
}
