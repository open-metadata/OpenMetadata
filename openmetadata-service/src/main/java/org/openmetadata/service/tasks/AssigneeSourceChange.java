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

package org.openmetadata.service.tasks;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * A change to an entity's owners or reviewers, the fields open tasks derive their assignees from,
 * read from its change event: the entity, its own owners as they were before the change, the version
 * the change produced, and whether its author starts workflows (a bot starts only those that list
 * it in {@code triggeringBot}).
 */
public record AssigneeSourceChange(
    String entityType,
    String entityFqn,
    boolean ownersChanged,
    List<EntityReference> previousOwners,
    Double version,
    Author author) {

  private static final Set<String> ASSIGNEE_SOURCE_FIELDS =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_REVIEWERS);

  /** Who made the change, as far as which workflows it starts. */
  public record Author(boolean startsWorkflows, String triggeringBot) {
    public static final Author PERSON = new Author(true, null);
  }

  /** The change the event records, or empty when it changes neither owners nor reviewers. */
  public static Optional<AssigneeSourceChange> of(final ChangeEvent event, final Author author) {
    final ChangeDescription change = event.getChangeDescription();
    final boolean relevant =
        EventType.ENTITY_UPDATED.equals(event.getEventType())
            && !Entity.TASK.equals(event.getEntityType())
            && event.getEntityFullyQualifiedName() != null
            && change != null
            && fieldChanges(change)
                .map(FieldChange::getName)
                .anyMatch(ASSIGNEE_SOURCE_FIELDS::contains);
    return relevant
        ? Optional.of(
            new AssigneeSourceChange(
                event.getEntityType(),
                event.getEntityFullyQualifiedName(),
                namesField(change, Entity.FIELD_OWNERS),
                previousOwners(event, change),
                event.getCurrentVersion(),
                author))
        : Optional.empty();
  }

  /**
   * The entity's own owners before the change: those after it, less the ones it added, plus the
   * ones it removed. The snapshot also carries owners the entity inherits, which this change did not
   * touch, so they are left out.
   */
  private static List<EntityReference> previousOwners(
      final ChangeEvent event, final ChangeDescription change) {
    final Set<UUID> added = ids(values(change.getFieldsAdded(), FieldChange::getNewValue));
    final List<EntityReference> previous = new ArrayList<>(ownersAfter(event));
    previous.removeIf(owner -> added.contains(owner.getId()));
    previous.addAll(values(change.getFieldsDeleted(), FieldChange::getOldValue));
    previous.addAll(values(change.getFieldsUpdated(), FieldChange::getOldValue));
    return List.copyOf(previous);
  }

  /** Only the owners of the entity snapshot an event carries are read from it. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  private record OwnedSnapshot(List<EntityReference> owners) {}

  private static List<EntityReference> ownersAfter(final ChangeEvent event) {
    return event.getEntity() == null
        ? List.of()
        : listOrEmpty(JsonUtils.readOrConvertValue(event.getEntity(), OwnedSnapshot.class).owners())
            .stream()
            .filter(owner -> !Boolean.TRUE.equals(owner.getInherited()))
            .toList();
  }

  private static List<EntityReference> values(
      final List<FieldChange> changes, final Function<FieldChange, Object> side) {
    return listOrEmpty(changes).stream()
        .filter(field -> Entity.FIELD_OWNERS.equals(field.getName()))
        .map(side)
        .filter(Objects::nonNull)
        .flatMap(
            value ->
                listOrEmpty(JsonUtils.readOrConvertValues(value, EntityReference.class)).stream())
        .toList();
  }

  private static boolean namesField(final ChangeDescription change, final String field) {
    return fieldChanges(change).map(FieldChange::getName).anyMatch(field::equals);
  }

  private static Stream<FieldChange> fieldChanges(final ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(fields -> listOrEmpty(fields).stream());
  }

  private static Set<UUID> ids(final List<EntityReference> references) {
    return references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
