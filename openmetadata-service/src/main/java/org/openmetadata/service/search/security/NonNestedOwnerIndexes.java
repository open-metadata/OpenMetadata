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
package org.openmetadata.service.search.security;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The indexes of a read whose {@code owners} field is mapped, but not as {@code nested}. Snapshot
 * indexes written before 1.13 map it as a plain object. A caller's owner conditions render as
 * nested queries, which such an index answers differently on each engine, so a filtered read of
 * the snapshot copy leaves those indexes out
 * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 *
 * <p>The engines report this through field capabilities; they list an object field's own type only
 * when the request names it with a pattern, hence {@link #FIELD_PATTERN}.
 */
public final class NonNestedOwnerIndexes {
  public static final String OWNERS_FIELD = "owners";
  public static final String FIELD_PATTERN = OWNERS_FIELD + "*";

  /** Types under which every owner condition is answered the same way on both engines. */
  private static final Set<String> CONSISTENT_TYPES = Set.of("nested", "unmapped");

  private static final String INDEX_SEPARATOR = ",";

  /** The query parameters of a field capabilities request that lists the types of {@code owners}. */
  public static final Map<String, String> FIELD_CAPS_PARAMETERS =
      Map.of(
          "fields", FIELD_PATTERN,
          "include_unmapped", "true",
          "ignore_unavailable", "true",
          "allow_no_indices", "true");

  private NonNestedOwnerIndexes() {}

  /**
   * The indexes a read leaves out. {@code everyIndex} says they are all the indexes it reaches, so
   * the read has no row left and sends no owner condition, which an index whose {@code owners} is
   * not nested cannot parse on OpenSearch.
   */
  public record Found(Set<String> indexes, boolean everyIndex) {
    public static final Found NONE = new Found(Set.of(), false);

    public Found {
      indexes = Set.copyOf(indexes);
    }
  }

  /**
   * The indexes to leave out. {@code indexesByType} holds, for each type the engine reports for
   * {@code owners}, the indexes with that type; an empty list stands for all of {@code
   * allIndexes}, which is how the engines answer when every index has the same type.
   */
  public static Found of(List<String> allIndexes, Map<String, List<String>> indexesByType) {
    Set<String> nonNested = new TreeSet<>();
    indexesByType.forEach(
        (type, indexes) -> {
          if (!CONSISTENT_TYPES.contains(type)) {
            nonNested.addAll(nullOrEmpty(indexes) ? allIndexes : indexes);
          }
        });
    return new Found(nonNested, !nonNested.isEmpty() && nonNested.containsAll(allIndexes));
  }

  /** The indexes to leave out, read from the body of a field capabilities response. */
  public static Found fromFieldCaps(JsonNode response) {
    Map<String, List<String>> indexesByType = new HashMap<>();
    response
        .path("fields")
        .path(OWNERS_FIELD)
        .properties()
        .forEach(type -> indexesByType.put(type.getKey(), texts(type.getValue().path("indices"))));
    return of(texts(response.path("indices")), indexesByType);
  }

  private static List<String> texts(JsonNode array) {
    List<String> texts = new ArrayList<>();
    array.forEach(element -> texts.add(element.asText()));
    return texts;
  }

  /** The names and patterns of a comma-separated index expression, as an engine request takes them. */
  public static List<String> expressionParts(String indexExpression) {
    return Arrays.stream(indexExpression.split(INDEX_SEPARATOR))
        .map(String::trim)
        .filter(part -> !part.isEmpty())
        .toList();
  }
}
