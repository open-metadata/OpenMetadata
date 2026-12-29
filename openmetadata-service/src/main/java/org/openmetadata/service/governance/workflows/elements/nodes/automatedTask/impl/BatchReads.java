package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * A batch's entities, read once in bulk per entity type and keyed by entity link, so a node handles
 * each entity without reading it again. An entity the bulk read did not return (deleted, renamed,
 * or named differently than its link) is read on its own by the caller, and so is every entity of
 * a type whose bulk read failed.
 */
@Slf4j
final class BatchReads {
  private final Map<String, EntityInterface<?>> byEntityLink;

  private BatchReads(Map<String, EntityInterface<?>> byEntityLink) {
    this.byEntityLink = byEntityLink;
  }

  /**
   * Read with the fields a PATCH loads ({@link EntityRepository#getForPatchByNames}), for an action
   * node that saves each entity with {@link EntityRepository#patchLoaded}.
   */
  static BatchReads forPatch(List<String> entityLinks) {
    return read(entityLinks, (repository, fqns) -> repository.getForPatchByNames(fqns));
  }

  /**
   * Read with the fields {@code fieldsByEntityType} names for each entity type, including deleted
   * entities, as {@link Entity#getEntity} reads one entity for a condition node.
   */
  static BatchReads withFields(
      List<String> entityLinks, Function<String, String> fieldsByEntityType) {
    return read(
        entityLinks,
        (repository, fqns) ->
            repository.getByNames(
                null,
                fqns,
                repository.getFields(fieldsByEntityType.apply(repository.getEntityType())),
                Include.ALL));
  }

  Optional<EntityInterface<?>> get(String entityLink) {
    return Optional.ofNullable(byEntityLink.get(entityLink));
  }

  private static BatchReads read(List<String> entityLinks, BulkRead bulkRead) {
    Map<String, Map<String, String>> linksByTypeAndFqn = new LinkedHashMap<>();
    for (String entityLink : entityLinks) {
      MessageParser.EntityLink link = MessageParser.EntityLink.parse(entityLink);
      linksByTypeAndFqn
          .computeIfAbsent(link.getEntityType(), type -> new LinkedHashMap<>())
          .put(link.getEntityFQN(), entityLink);
    }
    Map<String, EntityInterface<?>> byEntityLink = new HashMap<>();
    linksByTypeAndFqn.forEach(
        (entityType, linksByFqn) ->
            byEntityLink.putAll(readType(entityType, linksByFqn, bulkRead)));
    return new BatchReads(Map.copyOf(byEntityLink));
  }

  private static Map<String, EntityInterface<?>> readType(
      String entityType, Map<String, String> linksByFqn, BulkRead bulkRead) {
    Map<String, EntityInterface<?>> byEntityLink = new HashMap<>();
    try {
      for (EntityInterface<?> entity :
          bulkRead.apply(
              Entity.getEntityRepository(entityType), List.copyOf(linksByFqn.keySet()))) {
        Optional.ofNullable(linksByFqn.get(entity.getFullyQualifiedName()))
            .ifPresent(entityLink -> byEntityLink.put(entityLink, entity));
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "Bulk read of {} {} entities failed; each is read on its own: {}",
          linksByFqn.size(),
          entityType,
          e.getMessage());
    }
    return byEntityLink;
  }

  private interface BulkRead
      extends BiFunction<
          EntityRepository<? extends EntityInterface<?>>,
          List<String>,
          List<? extends EntityInterface<?>>> {}
}
