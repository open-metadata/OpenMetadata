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

package org.openmetadata.schema.utils;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonStructure;
import jakarta.json.JsonValue;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Why a JSON Patch operation does not apply, told from the operation's own pointers and the shape
 * of the document, never its values: a missing member, an index out of range, or a value that
 * holds no members. ADR:2026-12-15-a-failed-patch-does-not-answer-with-the-entity
 */
final class JsonPatchFailureReason {
  // Nine digits at most, so an index always fits an int; a longer one is out of range anyway.
  private static final Pattern ARRAY_INDEX = Pattern.compile("0|[1-9]\\d{0,8}");
  private static final String APPEND = "-";
  private static final Set<JsonPatch.Operation> WRITES_INTO_A_PARENT =
      Set.of(JsonPatch.Operation.ADD, JsonPatch.Operation.COPY, JsonPatch.Operation.MOVE);
  private static final Set<JsonPatch.Operation> READS_FROM =
      Set.of(JsonPatch.Operation.COPY, JsonPatch.Operation.MOVE);

  private JsonPatchFailureReason() {}

  /** The reason, or null when the pointers reach the document and the library failed otherwise. */
  static String of(JsonStructure document, JsonObject operation, JsonPatch.Operation kind) {
    final String fromReason =
        READS_FROM.contains(kind)
            ? unreachable(document, operation.getString("from", ""), false)
            : null;
    return fromReason != null
        ? fromReason
        : unreachable(
            document, operation.getString("path", ""), WRITES_INTO_A_PARENT.contains(kind));
  }

  /**
   * Why {@code pointer} cannot be reached, or null when it can. An operation that writes needs only
   * the parent, plus an index not past the end of an array.
   */
  private static String unreachable(JsonStructure document, String pointer, boolean parentOnly) {
    final List<String> segments = segments(pointer);
    final int depth = parentOnly ? Math.max(segments.size() - 1, 0) : segments.size();
    JsonValue current = document;
    String reason = null;
    for (int i = 0; i < depth && reason == null; i++) {
      final Step step = step(current, segments.get(i), prefix(segments, i), false);
      current = step.value();
      reason = step.reason();
    }
    final boolean checkInsert = parentOnly && reason == null && !segments.isEmpty();
    return checkInsert
        ? step(current, segments.getLast(), prefix(segments, depth), true).reason()
        : reason;
  }

  private record Step(JsonValue value, String reason) {}

  private static Step step(JsonValue current, String segment, String at, boolean insert) {
    final Step result;
    if (current instanceof JsonObject object) {
      result =
          object.containsKey(segment) || insert
              ? new Step(object.get(segment), null)
              : new Step(null, String.format("no member '%s' at %s", segment, at));
    } else if (current instanceof JsonArray array) {
      result = arrayStep(array, segment, at, insert);
    } else {
      result = new Step(null, String.format("%s holds no members", at));
    }
    return result;
  }

  private static Step arrayStep(JsonArray array, String segment, String at, boolean insert) {
    final boolean append = insert && APPEND.equals(segment);
    final int index = ARRAY_INDEX.matcher(segment).matches() ? Integer.parseInt(segment) : -1;
    final boolean inRange = index >= 0 && (insert ? index <= array.size() : index < array.size());
    return append || inRange
        ? new Step(append || index == array.size() ? null : array.get(index), null)
        : new Step(null, String.format("index %s is out of range at %s", segment, at));
  }

  private static List<String> segments(String pointer) {
    final List<String> segments = new ArrayList<>();
    if (!pointer.isEmpty()) {
      for (String raw : pointer.substring(1).split("/", -1)) {
        segments.add(raw.replace("~1", "/").replace("~0", "~"));
      }
    }
    return segments;
  }

  private static String prefix(List<String> segments, int length) {
    final StringBuilder prefix = new StringBuilder();
    for (String segment : segments.subList(0, length)) {
      prefix.append('/').append(segment.replace("~", "~0").replace("/", "~1"));
    }
    return length == 0 ? "the root" : "'" + prefix + "'";
  }
}
