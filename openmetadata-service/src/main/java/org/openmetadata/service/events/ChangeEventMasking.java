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

package org.openmetadata.service.events;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.secrets.masker.MaskedFields;

/**
 * What a change event is stored as. The entity it carries leaves out every field its schema marks
 * {@code "mask": true}, such as bot tokens, password hashes and connection secrets, whichever code
 * made the event and whether it holds the entity as an object or as a string of JSON. Its recorded
 * field changes of a field that is masked as a whole keep the name and leave out the values. Every alert,
 * the audit log and {@code GET /v1/events} read the stored event.
 */
public final class ChangeEventMasking {

  private static final JsonFactory JSON_FACTORY = new JsonFactory();
  private static final String ENTITY = "entity";
  private static final String ENTITY_TYPE = "entityType";
  // The event records the change, and the entity it carries records the change that made it.
  private static final List<String> CHANGE_DESCRIPTIONS =
      List.of("changeDescription", "incrementalChangeDescription");
  private static final List<String> FIELD_CHANGE_LISTS =
      List.of("fieldsAdded", "fieldsUpdated", "fieldsDeleted");

  private ChangeEventMasking() {}

  public static String masked(final String changeEventJson) {
    return entityTypeOf(changeEventJson)
        .map(Entity::getEntityClassFromType)
        .filter(MaskedFields::anyIn)
        .map(entityClass -> withMaskedEvent(changeEventJson, entityClass))
        .orElse(changeEventJson);
  }

  private static String withMaskedEvent(final String changeEventJson, final Class<?> entityClass) {
    final ObjectNode event = (ObjectNode) JsonUtils.readTree(changeEventJson);
    final boolean isEntityMasked = maskEntity(event, entityClass);
    final boolean isChangeStripped = stripMaskedFieldValues(event, entityClass);
    return isEntityMasked || isChangeStripped ? JsonUtils.pojoToJson(event) : changeEventJson;
  }

  private static boolean maskEntity(final ObjectNode event, final Class<?> entityClass) {
    final JsonNode entity = event.path(ENTITY);
    final boolean isPresent = !entity.isMissingNode() && !entity.isNull();
    if (isPresent) {
      final Object typed =
          entity.isTextual()
              ? JsonUtils.readValueLenient(entity.asText(), entityClass)
              : JsonUtils.convertValueLenient(entity, entityClass);
      final ObjectNode masked = (ObjectNode) JsonUtils.readTree(JsonUtils.pojoToMaskedJson(typed));
      stripMaskedFieldValues(masked, entityClass);
      event.put(ENTITY, masked.toString());
    }
    return isPresent;
  }

  /**
   * A recorded field change holds the old and the new value of a field, so a change of a field
   * that is masked as a whole keeps its name and loses both values, in the event and in the entity
   * it carries. The stored event still records that the field changed, so an alert or a workflow
   * trigger that filters on a field name keeps matching, and nothing in it holds the values.
   */
  private static boolean stripMaskedFieldValues(
      final ObjectNode holder, final Class<?> entityClass) {
    final List<String> masked = MaskedFields.wholeFieldsOf(entityClass);
    boolean isStripped = false;
    for (final String description : CHANGE_DESCRIPTIONS) {
      for (final String kind : FIELD_CHANGE_LISTS) {
        if (!masked.isEmpty() && holder.path(description).path(kind) instanceof ArrayNode changes) {
          isStripped |= removeValuesOf(changes, masked);
        }
      }
    }
    return isStripped;
  }

  private static boolean removeValuesOf(final ArrayNode changes, final List<String> masked) {
    boolean isStripped = false;
    for (final JsonNode change : changes) {
      if (change instanceof ObjectNode fieldChange
          && isChangeOf(masked, fieldChange.path("name").asText())) {
        isStripped |= fieldChange.remove(List.of("oldValue", "newValue")).size() > 0;
      }
    }
    return isStripped;
  }

  // A change names a field or a path inside it, such as "authenticationMechanism.config".
  private static boolean isChangeOf(final List<String> maskedFields, final String changedField) {
    return maskedFields.stream()
        .anyMatch(field -> changedField.equals(field) || changedField.startsWith(field + "."));
  }

  // entityType comes early in a stored event, so this reads a few tokens, not the whole event.
  static Optional<String> entityTypeOf(final String changeEventJson) {
    try (JsonParser parser = JSON_FACTORY.createParser(changeEventJson)) {
      String entityType = null;
      final boolean isInObject = parser.nextToken() == JsonToken.START_OBJECT;
      while (isInObject && entityType == null && parser.nextToken() == JsonToken.FIELD_NAME) {
        final String field = parser.currentName();
        parser.nextToken();
        entityType = ENTITY_TYPE.equals(field) ? parser.getValueAsString() : null;
        parser.skipChildren();
      }
      return Optional.ofNullable(entityType);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
