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
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.TriggeringChange;

/**
 * A change to an entity that the entities under it see: its owners, reviewers, domains or other
 * fields they inherit, or a move to another parent. Read once from its change event - the entity,
 * the version the change produced, the fields it names and whether its author starts workflows (a
 * bot starts only those that list it in {@code triggeringBots}) - and handed to each listener: the
 * refresh of open tasks' assignees and the start of children's workflows on inherited changes.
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
  // A move changes what the moved entity's children inherit, whichever fields those are.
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
    final Set<String> fields = updated ? namedFields(changeOf(event)) : Set.of();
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

  /**
   * The fields it changes for what the entity's children inherit: the inheritable fields it names,
   * or, for a move, every field children inherit from an entity of this type.
   */
  public Set<String> inheritedFields() {
    final boolean moved = fields.stream().anyMatch(MOVE_FIELDS::contains);
    return moved
        ? InheritedFields.inheritableFrom(entityType)
        : fields.stream()
            .filter(InheritedFields.inheritable()::contains)
            .collect(Collectors.toUnmodifiableSet());
  }

  private static Set<String> namedFields(final ChangeDescription change) {
    return change == null
        ? Set.of()
        : Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
            .flatMap(changes -> listOrEmpty(changes).stream())
            .map(FieldChange::getName)
            .collect(Collectors.toUnmodifiableSet());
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
