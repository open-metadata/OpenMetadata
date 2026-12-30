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

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.projection.ProjectionOwnerLookup.Source;

/** The entity tables expansion reads. */
public final class ProjectionSources {
  // Their child fields (columns, schema fields, tasks, features) are tagged under the entity's own
  // FQN, so a tag on a child resolves to the entity that carries it.
  private static final Set<String> NESTED_FIELD_OWNERS =
      Set.of(
          Entity.TABLE,
          Entity.CONTAINER,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.TOPIC,
          Entity.SEARCH_INDEX,
          Entity.API_ENDPOINT,
          Entity.PIPELINE,
          Entity.MLMODEL,
          Entity.WORKSHEET);

  private final Function<String, Optional<Source>> lookup;
  private final Supplier<List<Source>> taggableSupplier;
  private volatile List<Source> taggable;

  private ProjectionSources(
      final Function<String, Optional<Source>> lookup,
      final Supplier<List<Source>> taggableSupplier) {
    this.lookup = lookup;
    this.taggableSupplier = taggableSupplier;
  }

  /** The tables the entity registry declares; it is complete once the server has started. */
  public static ProjectionSources registry() {
    return new ProjectionSources(
        type ->
            isProjectedType(type)
                ? Optional.of(source(Entity.getEntityRepository(type)))
                : Optional.empty(),
        () ->
            Entity.getEntityRepositories().stream()
                .filter(EntityRepository::isSupportsTags)
                .map(ProjectionSources::source)
                .sorted(Comparator.comparing(Source::entityType))
                .toList());
  }

  /** A fixed set of tables, every one taggable, for a database without a running server. */
  public static ProjectionSources fixed(final Collection<Source> sources) {
    final Map<String, Source> byType =
        sources.stream().collect(Collectors.toUnmodifiableMap(Source::entityType, s -> s));
    final List<Source> sorted =
        byType.values().stream().sorted(Comparator.comparing(Source::entityType)).toList();
    return new ProjectionSources(type -> Optional.ofNullable(byType.get(type)), () -> sorted);
  }

  Optional<Source> of(final String entityType) {
    return entityType == null ? Optional.empty() : lookup.apply(entityType);
  }

  /**
   * Whether the journal projects documents of this type. Time-series records keep their own live
   * writes: their repositories are not entity repositories.
   */
  static boolean isProjectedType(final String entityType) {
    return Entity.hasEntityRepository(entityType) && !Entity.isTimeSeriesEntity(entityType);
  }

  boolean isEntityType(final String entityType) {
    return of(entityType).isPresent();
  }

  List<Source> taggable() {
    List<Source> sources = taggable;
    if (sources == null) {
      sources = taggableSupplier.get();
      taggable = sources;
    }
    return sources;
  }

  private static Source source(final EntityRepository<?> repository) {
    final EntityDAO<?> dao = repository.getDao();
    return new Source(
        repository.getEntityType(),
        dao.getTableName(),
        dao.getNameHashColumn(),
        NESTED_FIELD_OWNERS.contains(repository.getEntityType()));
  }
}
