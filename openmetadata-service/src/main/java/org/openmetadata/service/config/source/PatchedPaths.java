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

import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a JSON Patch says about the fields of a setting, beyond the value it produces: the pointers
 * it {@code replace}s, which the admin set and are stored even at their default, and the pointers it
 * removes, which are left out of the stored row even when the generated class fills a default back
 * in (ADR:2026-12-17-a-security-save-stores-only-what-the-admin-changed).
 */
public record PatchedPaths(Set<String> set, Set<String> removed) {
  public static final PatchedPaths NONE = new PatchedPaths(Set.of(), Set.of());

  /** Reads the operations in order: a later write of a path undoes an earlier removal of it. */
  public static PatchedPaths of(final JsonPatch patch) {
    final Set<String> set = new LinkedHashSet<>();
    final Set<String> removed = new LinkedHashSet<>();
    for (final JsonValue value : patch.toJsonArray()) {
      final JsonObject operation = value.asJsonObject();
      final String path = operation.getString("path");
      switch (operation.getString("op")) {
        case "remove" -> removeAt(path, set, removed);
        case "move" -> {
          removeAt(operation.getString("from"), set, removed);
          writeAt(path, removed);
        }
        case "replace" -> {
          writeAt(path, removed);
          set.add(path);
        }
        case "add", "copy" -> writeAt(path, removed);
        default -> {
          // "test" changes nothing.
        }
      }
    }
    return new PatchedPaths(Set.copyOf(set), Set.copyOf(removed));
  }

  /** The pointers under {@code root}, made relative to it. */
  public PatchedPaths under(final String root) {
    return new PatchedPaths(relative(set, root), relative(removed, root));
  }

  private static void removeAt(
      final String path, final Set<String> set, final Set<String> removed) {
    set.removeIf(pointer -> JsonPointers.isUnder(pointer, path));
    removed.add(path);
  }

  private static void writeAt(final String path, final Set<String> removed) {
    removed.removeIf(
        pointer -> JsonPointers.isUnder(pointer, path) || JsonPointers.isUnder(path, pointer));
  }

  private static Set<String> relative(final Set<String> pointers, final String root) {
    return pointers.stream()
        .filter(pointer -> JsonPointers.isUnder(pointer, root))
        .map(pointer -> pointer.substring(root.length()))
        .collect(Collectors.toUnmodifiableSet());
  }
}
