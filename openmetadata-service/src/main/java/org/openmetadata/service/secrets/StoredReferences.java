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

package org.openmetadata.service.secrets;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.macasaet.fernet.TokenValidationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.fernet.Fernet;

/**
 * Finds the {@code secret:} references of a stored entity row wherever they sit, the way they are
 * stored: each one wrapped in a Fernet token. Reading the raw row also reaches values the typed
 * entity cannot, such as a connection that matches no option of its schema.
 */
@Slf4j
final class StoredReferences {

  /** A reference and where it sits in the row, as an RFC 6901 JSON pointer. */
  record StoredReference(String pointer, String name) {}

  private StoredReferences() {}

  static List<StoredReference> in(JsonNode row, Fernet fernet) {
    List<StoredReference> references = new ArrayList<>();
    walk(
        row,
        "",
        (pointer, text) ->
            referencedName(text, fernet)
                .ifPresent(name -> references.add(new StoredReference(pointer, name))));
    return List.copyOf(references);
  }

  /**
   * How many stored values are Fernet tokens no configured key opens. Such a value may hide a
   * reference, so a scan that met one cannot vouch that a secret is unreferenced.
   */
  static int unopenable(JsonNode row, Fernet fernet) {
    int[] count = {0};
    walk(
        row,
        "",
        (pointer, text) -> {
          if (Fernet.isTokenized(text) && openQuietly(text, fernet) == null) {
            count[0]++;
          }
        });
    return count[0];
  }

  /** The secret name at {@code pointer}, when the value there is a reference. */
  static Optional<String> at(JsonNode row, String pointer, Fernet fernet) {
    JsonNode value = row.at(pointer);
    return value.isTextual() ? referencedName(value.textValue(), fernet) : Optional.empty();
  }

  /** Puts {@code value} where {@code pointer} points; the field or element must already exist. */
  static void replace(JsonNode row, String pointer, String value) {
    JsonPointer target = JsonPointer.compile(pointer);
    JsonNode parent = row.at(target.head());
    if (parent instanceof ObjectNode object) {
      object.set(target.last().getMatchingProperty(), TextNode.valueOf(value));
    } else if (parent instanceof ArrayNode array) {
      array.set(target.last().getMatchingIndex(), TextNode.valueOf(value));
    } else {
      throw new IllegalArgumentException("No stored value at " + pointer);
    }
  }

  /** Calls {@code visitor} with the pointer and text of every string value in the row. */
  private static void walk(JsonNode node, String pointer, BiConsumer<String, String> visitor) {
    if (node.isTextual()) {
      visitor.accept(pointer, node.textValue());
    } else if (node.isObject()) {
      node.properties()
          .forEach(field -> walk(field.getValue(), child(pointer, field.getKey()), visitor));
    } else if (node.isArray()) {
      for (int index = 0; index < node.size(); index++) {
        walk(node.get(index), pointer + "/" + index, visitor);
      }
    }
  }

  private static String child(String pointer, String field) {
    return pointer + "/" + field.replace("~", "~0").replace("/", "~1");
  }

  private static Optional<String> referencedName(String value, Fernet fernet) {
    String clear = openQuietly(value, fernet);
    return clear != null && clear.startsWith(SecretsManager.SECRET_FIELD_PREFIX)
        ? Optional.of(clear.substring(SecretsManager.SECRET_FIELD_PREFIX.length()))
        : Optional.empty();
  }

  /** The value as stored in the clear, or null for a token no configured key opens. */
  private static String openQuietly(String value, Fernet fernet) {
    String clear = null;
    try {
      clear = fernet.decryptIfApplies(value);
    } catch (TokenValidationException | IllegalArgumentException e) {
      LOG.debug(
          "Skipping a stored value no configured key opens ({})", e.getClass().getSimpleName());
    }
    return clear;
  }
}
