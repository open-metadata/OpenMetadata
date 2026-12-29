package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * A batch's entities, read once in bulk with the fields a PATCH loads ({@link
 * org.openmetadata.service.jdbi3.EntityRepository#getForPatchByNames}), keyed by entity link, so an
 * action node saves each entity without reading it again. An entity the bulk read did not return
 * — deleted, renamed, or named differently than its link — is read on its own by the caller, as
 * before, and so is every entity of a type whose bulk read failed.
 */
@Slf4j
final class PatchOriginals {
  private final Map<String, EntityInterface<?>> byEntityLink;

  private PatchOriginals(Map<String, EntityInterface<?>> byEntityLink) {
    this.byEntityLink = byEntityLink;
  }

  static PatchOriginals read(List<String> entityLinks) {
    Map<String, Map<String, String>> linksByTypeAndFqn = new LinkedHashMap<>();
    for (String entityLink : entityLinks) {
      MessageParser.EntityLink link = MessageParser.EntityLink.parse(entityLink);
      linksByTypeAndFqn
          .computeIfAbsent(link.getEntityType(), type -> new LinkedHashMap<>())
          .put(link.getEntityFQN(), entityLink);
    }
    Map<String, EntityInterface<?>> byEntityLink = new HashMap<>();
    linksByTypeAndFqn.forEach(
        (entityType, linksByFqn) -> byEntityLink.putAll(readType(entityType, linksByFqn)));
    return new PatchOriginals(Map.copyOf(byEntityLink));
  }

  Optional<EntityInterface<?>> get(String entityLink) {
    return Optional.ofNullable(byEntityLink.get(entityLink));
  }

  private static Map<String, EntityInterface<?>> readType(
      String entityType, Map<String, String> linksByFqn) {
    Map<String, EntityInterface<?>> byEntityLink = new HashMap<>();
    try {
      for (EntityInterface<?> entity :
          Entity.getEntityRepository(entityType)
              .getForPatchByNames(List.copyOf(linksByFqn.keySet()))) {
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
}
