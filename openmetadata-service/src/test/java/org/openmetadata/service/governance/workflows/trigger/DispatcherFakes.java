package org.openmetadata.service.governance.workflows.trigger;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/** In-memory parts for the workflow dispatcher: a starter, a reader and pending starts. */
final class DispatcherFakes {
  final Set<UUID> failingEntities = new HashSet<>();
  final Set<UUID> deletedEntities = new HashSet<>();
  // Terms read as stored here, with their own change, instead of the generic term the reader makes.
  final Map<UUID, GlossaryTerm> storedTerms = new HashMap<>();
  final List<WorkflowStart> starts = new ArrayList<>();
  final List<ChangeEvent> parentChanges = new ArrayList<>();
  final Set<UUID> runs = new LinkedHashSet<>();
  final InMemoryPendingStarts pending = new InMemoryPendingStarts();
  final List<PendingStarts.PendingStart> pendingRows = pending.rows();
  final AtomicReference<String> epoch = new AtomicReference<>("e1");
  final AtomicReference<List<WorkflowDefinition>> definitions = new AtomicReference<>(List.of());
  final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  int indexBuilds;

  WorkflowDispatcher dispatcher() {
    return new WorkflowDispatcher(
        new WorkflowDispatcher.Parts(
            epoch::get,
            () -> {
              indexBuilds++;
              return new TriggerIndexBuilder(names -> Set.of())
                  .build(epoch.get(), definitions.get(), Set.of("ingestion-bot"));
            },
            this::read,
            this::start,
            pending,
            change -> Map.of("global_relatedEntity", "<#E::tag::PII.Sensitive>"),
            parentChanges::add,
            ignored -> {},
            WorkflowDispatcher.quickRetry(),
            meters));
  }

  private Map<EntityAtEventReader.Wanted, EntityAtEvent> read(
      List<EntityAtEventReader.Wanted> wanted) {
    Map<EntityAtEventReader.Wanted, EntityAtEvent> read = new HashMap<>();
    wanted.stream()
        .filter(w -> !deletedEntities.contains(w.entityId()))
        .forEach(w -> read.put(w, atEvent(w)));
    return read;
  }

  private EntityAtEvent atEvent(EntityAtEventReader.Wanted w) {
    GlossaryTerm stored = storedTerms.get(w.entityId());
    return stored == null
        ? new EntityAtEvent(
            new GlossaryTerm()
                .withId(w.entityId())
                .withName("t")
                .withFullyQualifiedName("g.t" + w.entityId())
                .withVersion(w.version()),
            changeOf(w.eventType()),
            w.eventType(),
            w.changedByBot())
        : new EntityAtEvent(stored, stored.getChangeDescription(), w.eventType(), w.changedByBot());
  }

  // An update's version changed its description; a create's carries no change.
  private static ChangeDescription changeOf(String eventType) {
    return EventType.ENTITY_UPDATED.value().equals(eventType)
        ? new ChangeDescription()
            .withFieldsUpdated(List.of(new FieldChange().withName("description")))
        : null;
  }

  private WorkflowStarter.Outcome start(WorkflowStart start) {
    if (failingEntities.contains(start.entityId())) {
      throw new IllegalStateException("Flowable is down");
    }
    starts.add(start);
    return runs.add(start.runId())
        ? WorkflowStarter.Outcome.STARTED
        : WorkflowStarter.Outcome.ALREADY_STARTED;
  }

  /** A change event of a glossary term, as stored. */
  static String termEvent(UUID termId, EventType type, String user, String... fields) {
    ChangeEvent event =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(type)
            .withEntityType(Entity.GLOSSARY_TERM)
            .withEntityId(termId)
            .withUserName(user)
            .withCurrentVersion(0.2)
            .withTimestamp(System.currentTimeMillis());
    if (fields.length > 0) {
      event.withChangeDescription(
          new ChangeDescription()
              .withFieldsUpdated(
                  Arrays.stream(fields).map(name -> new FieldChange().withName(name)).toList()));
    }
    return JsonUtils.pojoToJson(event);
  }

  /** A table's creation, as stored. */
  static String tableEvent(UUID tableId, String user) {
    return JsonUtils.pojoToJson(
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_CREATED)
            .withEntityType(Entity.TABLE)
            .withEntityId(tableId)
            .withUserName(user)
            .withCurrentVersion(0.1)
            .withTimestamp(System.currentTimeMillis()));
  }
}
