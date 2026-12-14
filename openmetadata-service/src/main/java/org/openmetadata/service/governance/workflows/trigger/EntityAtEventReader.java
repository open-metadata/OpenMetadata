package org.openmetadata.service.governance.workflows.trigger;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Reads the entities of a batch of events once each, with every field, as the trigger process read
 * them one by one: one batched read per entity type, past every cache. Each event then gets the
 * change of the version it produced, read from history only when the entity has moved on.
 */
public final class EntityAtEventReader implements EntitiesAtEvents {
  private static final String EVERY_FIELD = "*";

  /** An event whose entity a filter needs. */
  public record Wanted(
      String entityType, UUID entityId, Double version, String eventType, String changedByBot) {}

  /** The entity at each wanted event; an entity deleted since is absent. */
  @Override
  public Map<Wanted, EntityAtEvent> read(List<Wanted> wanted) {
    Map<Wanted, EntityAtEvent> read = new LinkedHashMap<>();
    Map<String, List<Wanted>> byType =
        wanted.stream().collect(Collectors.groupingBy(Wanted::entityType));
    Map<String, Map<UUID, EntityInterface>> entities = new HashMap<>();
    byType.forEach((type, events) -> entities.put(type, readType(type, events)));
    for (Wanted event : wanted) {
      Optional.ofNullable(entities.get(event.entityType()).get(event.entityId()))
          .ifPresent(entity -> read.put(event, at(entity, event)));
    }
    return read;
  }

  private static Map<UUID, EntityInterface> readType(String type, List<Wanted> events) {
    EntityRepository<? extends EntityInterface> repository = Entity.getEntityRepository(type);
    List<UUID> ids = events.stream().map(Wanted::entityId).distinct().toList();
    List<? extends EntityInterface> found;
    try (FreshReadScope.Handle ignored = WorkflowReadContext.freshReads()) {
      found = repository.get(null, ids, repository.getFields(EVERY_FIELD), Include.ALL);
    }
    return found.stream()
        .collect(Collectors.toMap(EntityInterface::getId, Function.identity(), (a, b) -> a));
  }

  private static EntityAtEvent at(EntityInterface entity, Wanted event) {
    return new EntityAtEvent(
        entity,
        TriggeringChange.of(entity, event.version()),
        event.eventType(),
        event.changedByBot());
  }
}
