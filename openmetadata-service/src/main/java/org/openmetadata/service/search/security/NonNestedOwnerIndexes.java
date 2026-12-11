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
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.openmetadata.schema.utils.JsonUtils;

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
  private static final String FIELD_CAPS_API = "/_field_caps";
  private static final String FIELDS = "fields";
  private static final String INDICES = "indices";
  private static final String FAILURES = "failures";

  /** The query parameters of a field capabilities request that lists the types of {@code owners}. */
  public static final Map<String, String> FIELD_CAPS_PARAMETERS =
      Map.of(
          FIELDS,
          FIELD_PATTERN,
          "include_unmapped",
          "true",
          "ignore_unavailable",
          "true",
          "allow_no_indices",
          "true");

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

  /**
   * The indexes to leave out, read from a field capabilities response. An answer that cannot be
   * trusted to list every index's {@code owners} type is an error, so the read fails rather than
   * keeping an index whose type is unknown.
   */
  public static Found fromFieldCapsResponse(String indexExpression, int status, String body)
      throws IOException {
    if (status >= 300) {
      throw new IOException(
          "Field capabilities of '"
              + indexExpression
              + "' failed with status "
              + status
              + ": "
              + body);
    }
    return fromFieldCaps(indexExpression, JsonUtils.readTree(body));
  }

  /** The indexes to leave out, read from the body of a field capabilities response. */
  public static Found fromFieldCaps(String indexExpression, JsonNode response) throws IOException {
    requireEveryIndexAnswered(indexExpression, response);
    Map<String, List<String>> indexesByType = new HashMap<>();
    response
        .path(FIELDS)
        .path(OWNERS_FIELD)
        .properties()
        .forEach(type -> indexesByType.put(type.getKey(), texts(type.getValue().path(INDICES))));
    return of(texts(response.path(INDICES)), indexesByType);
  }

  /**
   * Refuses an answer with failed indexes, which it leaves out of {@code indices}, and one that
   * lists indexes but no type for {@code owners}, which {@code include_unmapped} rules out.
   */
  private static void requireEveryIndexAnswered(String indexExpression, JsonNode response)
      throws IOException {
    boolean failed = !response.path(FAILURES).isEmpty();
    boolean ownersMissing =
        !response.path(INDICES).isEmpty() && response.path(FIELDS).path(OWNERS_FIELD).isEmpty();
    if (failed || ownersMissing) {
      throw new IOException(
          "Field capabilities of '"
              + indexExpression
              + "' do not give the owners type of every index: "
              + response);
    }
  }

  /** The path of a field capabilities request on the indexes of {@code indexExpression}. */
  public static String fieldCapsPath(String indexExpression) {
    return "/"
        + expressionParts(indexExpression).stream()
            .map(part -> URLEncoder.encode(part, StandardCharsets.UTF_8))
            .collect(Collectors.joining(INDEX_SEPARATOR))
        + FIELD_CAPS_API;
  }

  /** {@link #fieldCapsPath} with {@link #FIELD_CAPS_PARAMETERS} as its query string. */
  public static String fieldCapsEndpoint(String indexExpression) {
    return fieldCapsPath(indexExpression)
        + "?"
        + new TreeSet<>(FIELD_CAPS_PARAMETERS.keySet())
            .stream()
                .map(name -> name + "=" + FIELD_CAPS_PARAMETERS.get(name))
                .collect(Collectors.joining("&"));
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
