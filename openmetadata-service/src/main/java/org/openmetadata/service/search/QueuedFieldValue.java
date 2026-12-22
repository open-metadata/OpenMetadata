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

package org.openmetadata.service.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.lang.reflect.Method;
import java.util.Optional;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Whether a parent still holds the value a queued change of one of its fields set, compared by id
 * for references and by text for plain values, so that a value read back from the retry queue
 * compares equal to the one on the entity.
 */
final class QueuedFieldValue {
  private static final String ID = "id";

  private QueuedFieldValue() {}

  /**
   * An add or update is still current while the parent holds its new value, a delete while the
   * parent holds none. A field the parent's type has no getter for is taken as current.
   */
  static boolean isStillOn(EntityInterface<?> parent, FieldChange change, boolean setsValue) {
    return currentValue(parent, change.getName())
        .map(
            current ->
                setsValue ? sameValue(asNode(change.getNewValue()), current) : isEmpty(current))
        .orElse(true);
  }

  private static Optional<JsonNode> currentValue(EntityInterface<?> parent, String fieldName) {
    Optional<JsonNode> value;
    try {
      Method getter =
          parent
              .getClass()
              .getMethod(
                  "get" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1));
      value = Optional.of(asNode(getter.invoke(parent)));
    } catch (ReflectiveOperationException e) {
      value = Optional.empty();
    }
    return value;
  }

  // A reference recorded in a change description is serialized JSON text.
  private static JsonNode asNode(Object value) {
    JsonNode node;
    if (value == null) {
      node = NullNode.getInstance();
    } else if (value instanceof String text && isJsonContainer(text)) {
      node = JsonUtils.readTree(text);
    } else {
      node = JsonUtils.valueToTree(value);
    }
    return node;
  }

  private static boolean isJsonContainer(String text) {
    String trimmed = text.trim();
    return trimmed.startsWith("{") || trimmed.startsWith("[");
  }

  private static boolean isEmpty(JsonNode value) {
    return value == null
        || value.isNull()
        || (value.isContainerNode() && value.isEmpty())
        || (value.isTextual() && value.asText().isEmpty());
  }

  private static boolean sameValue(JsonNode queued, JsonNode current) {
    return identityOf(queued).equals(identityOf(current));
  }

  private static JsonNode identityOf(JsonNode value) {
    JsonNode identity;
    if (value == null || value.isNull()) {
      identity = NullNode.getInstance();
    } else if (value.isObject() && value.hasNonNull(ID)) {
      identity = TextNode.valueOf(value.get(ID).asText());
    } else if (value.isArray()) {
      ArrayNode identities = JsonNodeFactory.instance.arrayNode();
      value.forEach(element -> identities.add(identityOf(element)));
      identity = identities;
    } else {
      identity = value.isValueNode() ? TextNode.valueOf(value.asText()) : value;
    }
    return identity;
  }
}
