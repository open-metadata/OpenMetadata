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

package org.openmetadata.service.governance.workflows.inheritance;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.FreshReadScope;

/**
 * A change to an entity that the entities under it see: its owners, reviewers, domains or other
 * fields they inherit, or a move to another parent. Read once from its change event - the entity,
 * the version the change produced, the fields it names (a move also names the inherited fields
 * it changes) and whether its author starts workflows (a bot starts only those that list it in {@code
 * triggeringBots}) - and handed to each listener: the refresh of open tasks' assignees and the
 * start of children's workflows on inherited changes.
 * ADR:2026-12-09-derived-task-assignees-follow-the-entity
 */
@Slf4j
public record ParentChange(
    String entityType,
    UUID entityId,
    String entityFqn,
    Double version,
    Set<String> fields,
    String updatedBy,
    Author author) {

  // Fields open tasks take their assignees from, directly or through the parent they inherit from.
  private static final Set<String> ASSIGNEE_SOURCE_FIELDS =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_REVIEWERS, Entity.FIELD_PARENT, Entity.GLOSSARY);
  // A move also names the inherited fields it changes, which are read from both parents.
  private static final Set<String> MOVE_FIELDS = Set.of(Entity.FIELD_PARENT, Entity.GLOSSARY);

  /** Who made the change, as far as which workflows it starts. */
  public record Author(boolean startsWorkflows, String triggeringBot) {
    public static final Author PERSON = new Author(true, null);
  }

  /** The change the event records, or empty when nothing under the entity can see it. */
  public static Optional<ParentChange> of(final ChangeEvent event, final Author author) {
    final boolean updated =
        EventType.ENTITY_UPDATED.equals(event.getEventType())
            && !Entity.TASK.equals(event.getEntityType())
            && event.getEntityFullyQualifiedName() != null;
    final Set<String> fields = updated ? fieldsSeenBelow(event, changeOf(event)) : Set.of();
    final boolean seenBelow =
        fields.stream()
            .anyMatch(
                field ->
                    ASSIGNEE_SOURCE_FIELDS.contains(field)
                        || InheritedFields.inheritable().contains(field));
    return seenBelow
        ? Optional.of(
            new ParentChange(
                event.getEntityType(),
                event.getEntityId(),
                event.getEntityFullyQualifiedName(),
                event.getCurrentVersion(),
                fields,
                event.getUserName(),
                author))
        : Optional.empty();
  }

  /** Whether it changes where open tasks under the entity take their assignees from. */
  public boolean changesAssigneeSources() {
    return fields.stream().anyMatch(ASSIGNEE_SOURCE_FIELDS::contains);
  }

  /** The fields it changes for what the entity's children inherit. */
  public Set<String> inheritedFields() {
    return fields.stream()
        .filter(InheritedFields.inheritable()::contains)
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * The fields the change names and, for a move, the inherited fields it changes: those whose value
   * the entity holds differently under the parent it joined than under the one it left. A move that
   * changes none of them restarts no workflow under the entity. It still refreshes the open
   * tasks there, which writes only what differs, so a parent edited before this event is handled
   * is still followed.
   */
  private static Set<String> fieldsSeenBelow(
      final ChangeEvent event, final ChangeDescription change) {
    final List<FieldChange> named = fieldChanges(change);
    final List<FieldChange> moves =
        named.stream().filter(field -> MOVE_FIELDS.contains(field.getName())).toList();
    final Set<String> fields =
        named.stream().map(FieldChange::getName).collect(Collectors.toCollection(HashSet::new));
    if (!moves.isEmpty()) {
      fields.addAll(changedByMove(event, moves));
    }
    return Set.copyOf(fields);
  }

  private static List<FieldChange> fieldChanges(final ChangeDescription change) {
    return change == null
        ? List.of()
        : Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
            .flatMap(changes -> listOrEmpty(changes).stream())
            .toList();
  }

  // The moved entity is compared with itself: as read now, inheriting from the parent it joined,
  // and as it was under the parent it left, its own values with that parent's inheritance applied
  // by its repository. A value of its own that hides the parent's, such as its own owners, so
  // never counts. A failed read keeps every field the children inherit, so a move that cannot be
  // judged still reaches them. A type nothing inherits from is not read at all.
  private static Set<String> changedByMove(final ChangeEvent event, final List<FieldChange> moves) {
    final Set<String> inherited = InheritedFields.inheritableFrom(event.getEntityType());
    return inherited.isEmpty() ? inherited : changedAmong(inherited, event, moves);
  }

  private static Set<String> changedAmong(
      final Set<String> inherited, final ChangeEvent event, final List<FieldChange> moves) {
    Set<String> changed = inherited;
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      final String fields = String.join(",", inherited);
      final EntityInterface<?> moved =
          Entity.getEntity(event.getEntityType(), event.getEntityId(), fields, Include.ALL);
      final JsonNode joined = JsonUtils.valueToTree(moved);
      final ObjectNode before = ownValues(joined, inherited);
      moves.forEach(move -> before.set(move.getName(), valueOf(move.getOldValue())));
      final JsonNode left =
          inheritedUnder(
              Entity.getEntityRepository(event.getEntityType()),
              JsonUtils.treeToValue(before, moved.getClass()),
              fields);
      changed =
          inherited.stream()
              .filter(
                  field -> !InheritedFields.sameValue(field, left.get(field), joined.get(field)))
              .collect(Collectors.toUnmodifiableSet());
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not compare what {} {} inherited before and after its move; its children see"
              + " every inherited field change",
          event.getEntityType(),
          event.getEntityFullyQualifiedName(),
          e);
    }
    return changed;
  }

  // shortcut: only references carry the inherited mark, so a plain inherited value (such as a
  // retention period) is kept as it is now; revisit if a movable type comes to inherit one.
  private static ObjectNode ownValues(final JsonNode entity, final Set<String> fields) {
    final ObjectNode own = entity.deepCopy();
    fields.stream()
        .filter(field -> own.path(field).isArray())
        .forEach(
            field -> {
              final ArrayNode kept = own.arrayNode();
              own.get(field).forEach(ref -> addUnlessInherited(kept, ref));
              own.set(field, kept);
            });
    return own;
  }

  private static void addUnlessInherited(final ArrayNode kept, final JsonNode reference) {
    if (!reference.path("inherited").asBoolean(false)) {
      kept.add(reference);
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends EntityInterface<?>> JsonNode inheritedUnder(
      final EntityRepository<?> repository, final EntityInterface<?> entity, final String fields) {
    final EntityRepository<T> typed = (EntityRepository<T>) repository;
    typed.setInheritedFieldsInternal((T) entity, typed.getFields(fields));
    return JsonUtils.valueToTree(entity);
  }

  // A recorded value is the JSON of the reference, or absent when the entity had none.
  private static JsonNode valueOf(final Object recorded) {
    final JsonNode value =
        recorded instanceof String json
            ? JsonUtils.readTree(json)
            : JsonUtils.valueToTree(recorded);
    return value == null ? NullNode.getInstance() : value;
  }

  /**
   * The change the event carries, or, when it carries none, the one stored at its version, as the
   * workflow trigger reads it: a term move records its change on the entity's version only.
   */
  private static ChangeDescription changeOf(final ChangeEvent event) {
    return event.getChangeDescription() != null
        ? event.getChangeDescription()
        : storedChange(event);
  }

  private static ChangeDescription storedChange(final ChangeEvent event) {
    ChangeDescription stored = null;
    try {
      final EntityInterface entity =
          Entity.getEntity(event.getEntityType(), event.getEntityId(), "", Include.ALL);
      stored = TriggeringChange.of(entity, event.getCurrentVersion());
    } catch (EntityNotFoundException e) {
      LOG.debug("{} {} no longer exists", event.getEntityType(), event.getEntityId());
    }
    return stored;
  }
}
