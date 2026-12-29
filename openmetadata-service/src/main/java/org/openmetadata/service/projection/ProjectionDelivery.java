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
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.rdf.RdfExcludedEntities;
import org.openmetadata.service.rdf.RdfRepository;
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

    @Override
    @SuppressWarnings("unchecked")
    public Set<UUID> deliver(final String entityType, final List<UUID> ids) {
      final SearchRepository search = Entity.getSearchRepository();
      if (search == null || !Entity.hasEntityRepository(entityType)) {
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

  /** The RDF graph is refreshed per entity from its current state, as the live RDF queue does. */
  final class Rdf implements ProjectionDelivery {
    @Override
    public ProjectionTarget target() {
      return ProjectionTarget.RDF;
    }

    @Override
    public Set<UUID> deliver(final String entityType, final List<UUID> ids) {
      final RdfRepository rdf = RdfRepository.getInstanceOrNull();
      final Set<UUID> failed = new HashSet<>();
      if (rdf == null
          || !rdf.isEnabled()
          || RdfExcludedEntities.isExcluded(entityType)
          || !Entity.hasEntityRepository(entityType)) {
        return failed;
      }
      for (final UUID id : ids) {
        try {
          rdf.refreshEntity(entityType, id);
        } catch (RuntimeException failure) {
          failed.add(id);
        }
      }
      return failed;
    }
  }
}
