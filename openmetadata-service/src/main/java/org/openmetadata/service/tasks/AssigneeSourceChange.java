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

import java.util.Optional;
import java.util.Set;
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
 * A change to where an entity's open tasks, and those of everything under it, take their assignees
 * from: its own owners or reviewers, or the parent it inherits them from. Read from its change
 * event: the entity, the version the change produced, and whether its author starts workflows (a
 * bot starts only those that list it in {@code triggeringBot}). A new source that is an FQN ancestor
 * of the tasks it feeds is added by naming its field in {@link #ASSIGNEE_SOURCE_FIELDS}.
 */
@Slf4j
public record AssigneeSourceChange(
    String entityType, String entityFqn, Double version, Author author) {

  private static final Set<String> ASSIGNEE_SOURCE_FIELDS =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_REVIEWERS, Entity.FIELD_PARENT, Entity.GLOSSARY);

  /** Who made the change, as far as which workflows it starts. */
  public record Author(boolean startsWorkflows, String triggeringBot) {
    public static final Author PERSON = new Author(true, null);
  }

  /** The change the event records, or empty when it changes no field assignees come from. */
  public static Optional<AssigneeSourceChange> of(final ChangeEvent event, final Author author) {
    final boolean updated =
        EventType.ENTITY_UPDATED.equals(event.getEventType())
            && !Entity.TASK.equals(event.getEntityType())
            && event.getEntityFullyQualifiedName() != null;
    final ChangeDescription change = updated ? changeOf(event) : null;
    final boolean relevant =
        change != null
            && Stream.of(
                    change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
                .flatMap(fields -> listOrEmpty(fields).stream())
                .map(FieldChange::getName)
                .anyMatch(ASSIGNEE_SOURCE_FIELDS::contains);
    return relevant
        ? Optional.of(
            new AssigneeSourceChange(
                event.getEntityType(),
                event.getEntityFullyQualifiedName(),
                event.getCurrentVersion(),
                author))
        : Optional.empty();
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
