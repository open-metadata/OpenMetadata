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

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.EntityStatusWorkflows;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.util.FreshReadScope;

/**
 * A change to fields an entity inherits, made on a parent: the parent and the fields. It travels
 * on a run as {@link Workflow#INHERITED_CHANGE_VARIABLE}, small by design, and the run judges it
 * in place of the entity's own stored change, which the parent's edit never touched.
 */
public record InheritedChange(String parentType, UUID parentId, List<String> fields) {
  // Stages an asset is still moving through; every other stage, including one added later, is a
  // review that ended (Approved, Archived, Deprecated, Rejected), which a parent's edit never
  // reopens.
  private static final Set<String> IN_PROGRESS =
      Set.of(
          EntityStatus.DRAFT.value(),
          EntityStatus.IN_REVIEW.value(),
          EntityStatus.UNPROCESSED.value());
  public static final String STATUS_FIELD = "entityStatus";

  public String toVariable() {
    return JsonUtils.pojoToJson(this);
  }

  /** The inherited change a run carries, or null when it was started by the entity's own event. */
  public static InheritedChange fromVariable(final Object variable) {
    // Flowable hands process variables back as Object; the change travels as its JSON text.
    return variable instanceof String json && !json.isBlank()
        ? JsonUtils.readValue(json, InheritedChange.class)
        : null;
  }

  /**
   * The change {@code child} sees: the fields whose value it still takes from the parent, read
   * now with inheritance applied. Null when it follows the parent in none of them, for example
   * because it, or an entity between them, has a value of its own.
   */
  public ChangeDescription changeFor(final EntityInterface child) {
    final String childType = child.getEntityReference().getType();
    final JsonNode childNode;
    final JsonNode parentNode;
    // Runs on the engine's job threads, which no request clears: the inherited values must be read
    // as committed, not from a cache filled before the parent changed.
    try (FreshReadScope.Handle ignored = WorkflowReadContext.freshReads()) {
      childNode =
          JsonUtils.valueToTree(
              Entity.getEntity(childType, child.getId(), childFields(childType), Include.ALL));
      parentNode =
          JsonUtils.valueToTree(
              Entity.getEntity(parentType, parentId, fieldsOf(parentType), Include.ALL));
    }
    final List<FieldChange> followed =
        fields.stream()
            .filter(
                field ->
                    InheritedFields.follows(field, childNode.get(field), parentNode.get(field)))
            .map(field -> new FieldChange().withName(field).withNewValue(valueOf(childNode, field)))
            .toList();
    return followed.isEmpty() ? null : new ChangeDescription().withFieldsUpdated(followed);
  }

  /**
   * Whether a run of {@code workflow} that a parent's change starts leaves {@code child} alone: the
   * workflow owns the child's status, and the child's review already ended: its stage is set and is
   * not one it is still moving through (Draft, In Review, Unprocessed). A parent's edit never re-decides it with nobody acting on the asset; a workflow
   * that does not set the status, such as a sink, still starts.
   */
  public static boolean leavesDecided(
      final WorkflowDefinition workflow, final EntityInterface<?> child) {
    return EntityStatusWorkflows.ownsStage(workflow)
        && isDecided(JsonUtils.valueToTree(child).path(STATUS_FIELD).asText(""));
  }

  private static boolean isDecided(final String stage) {
    return !stage.isEmpty() && !IN_PROGRESS.contains(stage);
  }

  // What the child now holds, as a change records a new value, so a node's value rules match it.
  private static String valueOf(final JsonNode entity, final String field) {
    final JsonNode value = entity.get(field);
    return value == null || value.isNull() ? null : JsonUtils.pojoToJson(value);
  }

  // A plain property such as retentionPeriod is resolved from the parent only when the child is
  // read in full, so the child is read in full whenever a changed field is not in its field set.
  private String childFields(final String entityType) {
    final String listed = fieldsOf(entityType);
    return listed.split(",").length == fields.size() && !listed.isEmpty() ? listed : "*";
  }

  // The parent's own values are read as stored; only fields in its field set are asked for.
  private String fieldsOf(final String entityType) {
    return fields.stream()
        .filter(Entity.getEntityRepository(entityType).getAllowedFields()::contains)
        .collect(Collectors.joining(","));
  }
}
