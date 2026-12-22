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

package org.openmetadata.service.config.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The value a write of a setting stores: the stored JSON, changed only where the written value
 * differs from the stored value as the server reads it, schema defaults filled in, or where the
 * request set a field explicitly; a field the request removed is left out. Every object the write
 * holds is kept, empty when nothing in it changed: code that reads the setting may need an object
 * whose class has no default for it. A default the generated class fills in is never written back
 * unless it changed, so a field the row leaves out keeps taking the deployment's value
 * (ADR:2026-12-17-a-security-save-stores-only-what-the-admin-changed).
 */
public final class StoredSettingChanges {
  private StoredSettingChanges() {}

  /**
   * @param stored the stored JSON; null when nothing is stored
   * @param read {@code stored} as the server reads it, defaults filled in
   * @param written the value the write produces, defaults filled in
   * @param paths pointers, relative to the setting, the request set or removed
   */
  public static JsonNode of(
      final JsonNode stored,
      final JsonNode read,
      final JsonNode written,
      final PatchedPaths paths) {
    return merged(new Values(stored, read, written), "", paths);
  }

  private record Values(JsonNode stored, JsonNode read, JsonNode written) {
    Values child(final String key) {
      return new Values(fieldOf(stored, key), fieldOf(read, key), fieldOf(written, key));
    }

    boolean areObjects() {
      return read instanceof ObjectNode && written instanceof ObjectNode;
    }

    private static JsonNode fieldOf(final JsonNode node, final String key) {
      return node instanceof ObjectNode object ? object.get(key) : null;
    }
  }

  private static JsonNode merged(
      final Values values, final String pointer, final PatchedPaths paths) {
    final boolean isSet = paths.set().stream().anyMatch(set -> JsonPointers.isUnder(pointer, set));
    final boolean hasSetInside =
        paths.set().stream().anyMatch(set -> JsonPointers.isUnder(set, pointer));
    final JsonNode result;
    if (paths.removed().contains(pointer)) {
      result = null;
    } else if (values.written() == null) {
      result = null;
    } else if (isSet) {
      result = withoutRemovedInside(values.written(), pointer, paths.removed());
    } else if (values.written().equals(values.read())
        && !hasSetInside
        && !values.written().isObject()) {
      result = values.stored();
    } else if (values.areObjects()) {
      result = mergedObject(values, pointer, paths);
    } else {
      result = values.written();
    }
    return result;
  }

  /**
   * {@code written} without the fields a later operation removed inside it: a replaced object holds
   * the default the generated class filled back in for each of them.
   */
  private static JsonNode withoutRemovedInside(
      final JsonNode written, final String pointer, final Set<String> removed) {
    final JsonNode result = written.deepCopy();
    if (result instanceof ObjectNode object) {
      removed.stream()
          .filter(path -> JsonPointers.isUnder(path, pointer) && !path.equals(pointer))
          .forEach(path -> JsonPointers.removeValue(object, path.substring(pointer.length())));
    }
    return result;
  }

  private static ObjectNode mergedObject(
      final Values values, final String pointer, final PatchedPaths paths) {
    final Set<String> keys = new LinkedHashSet<>();
    values.written().fieldNames().forEachRemaining(keys::add);
    values.read().fieldNames().forEachRemaining(keys::add);
    final ObjectNode result = JsonNodeFactory.instance.objectNode();
    for (final String key : keys) {
      final JsonNode value = merged(values.child(key), JsonPointers.child(pointer, key), paths);
      if (value != null) {
        result.set(key, value);
      }
    }
    return result;
  }
}
