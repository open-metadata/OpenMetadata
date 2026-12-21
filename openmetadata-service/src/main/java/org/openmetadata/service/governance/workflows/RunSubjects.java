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

package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/** The entity a run is about, as its variables name it. */
final class RunSubjects {
  static final String LINK = getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE);
  static final String ID = getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE);

  private RunSubjects() {}

  /**
   * The entity the run's link names, read by its id variable when the run has one and by name
   * otherwise. Empty for a run about no single entity, such as a periodic batch trigger, and for an
   * entity deleted since: whoever acts on the run meets the deletion as it always has.
   */
  static Optional<EntityReference> of(Function<String, Object> variable) {
    Optional<EntityReference> subject = Optional.empty();
    if (variable.apply(LINK) instanceof String link) {
      EntityLink entityLink = EntityLink.parse(link);
      subject =
          variable.apply(ID) instanceof String id
              ? Optional.of(
                  new EntityReference()
                      .withType(entityLink.getEntityType())
                      .withId(UUID.fromString(id)))
              : byName(entityLink);
    }
    return subject;
  }

  private static Optional<EntityReference> byName(EntityLink link) {
    try {
      return Optional.of(
          Entity.getEntityReferenceByName(link.getEntityType(), link.getEntityFQN(), Include.ALL));
    } catch (EntityNotFoundException gone) {
      return Optional.empty();
    }
  }
}
