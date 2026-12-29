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

package org.openmetadata.service.lineage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.utils.JsonUtils;

final class LineageSceneSearchResponse {
  private static final String RELATION_GTE = "gte";

  private LineageSceneSearchResponse() {}

  static SearchPage parseSearchPage(Response response) {
    SearchPage page;
    if (!(response.getEntity() instanceof String responseJson)) {
      page = new SearchPage(List.of(), 0, 0, false, null, 0L, false);
    } else {
      page = parseSearchJson(responseJson);
    }
    return page;
  }

  private static SearchPage parseSearchJson(String responseJson) {
    long responseBytes = utf8ByteLength(responseJson);
    JsonNode responseRoot = JsonUtils.readTree(responseJson);
    boolean partialShardFailure = hasPartialShardFailure(responseRoot);
    int total = searchTotal(responseRoot);
    boolean totalLowerBound = isTotalLowerBound(responseRoot);
    JsonNode hits = responseRoot.path("hits").path("hits");
    SearchPage page;
    if (!hits.isArray()) {
      page =
          new SearchPage(
              List.of(), 0, total, totalLowerBound, null, responseBytes, partialShardFailure);
    } else {
      List<Map<String, Object>> assets = extractHitSources(hits);
      List<Object> lastSortValues =
          hits.isEmpty() ? null : extractSortValues(hits.get(hits.size() - 1).path("sort"));
      page =
          new SearchPage(
              assets,
              hits.size(),
              total,
              totalLowerBound,
              lastSortValues,
              responseBytes,
              partialShardFailure);
    }
    return page;
  }

  private static boolean hasPartialShardFailure(JsonNode responseRoot) {
    return responseRoot.path("timed_out").asBoolean(false)
        || responseRoot.path("_shards").path("failed").asInt(0) > 0;
  }

  private static List<Map<String, Object>> extractHitSources(JsonNode hits) {
    List<Map<String, Object>> assets = new ArrayList<>();
    for (JsonNode hit : hits) {
      JsonNode source = hit.path("_source");
      if (source.isObject()) {
        assets.add(JsonUtils.convertValue(source, new TypeReference<Map<String, Object>>() {}));
      }
    }
    return assets;
  }

  private static List<Object> extractSortValues(JsonNode sortNode) {
    List<Object> values = null;
    if (sortNode.isArray() && !sortNode.isEmpty()) {
      values = new ArrayList<>(sortNode.size());
      for (JsonNode entry : sortNode) {
        values.add(sortValue(entry));
      }
    }
    return values;
  }

  private static Object sortValue(JsonNode entry) {
    return entry == null
        ? null
        : switch (entry.getNodeType()) {
          case NULL, MISSING -> null;
          case BOOLEAN -> entry.asBoolean();
          case NUMBER -> numericSortValue(entry);
          default -> entry.asText();
        };
  }

  private static Number numericSortValue(JsonNode entry) {
    Number value;
    if (entry.isIntegralNumber()) {
      value = entry.asLong();
    } else {
      value = entry.asDouble();
    }
    return value;
  }

  private static long utf8ByteLength(String value) {
    long bytes = 0;
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      if (ch < 0x80) {
        bytes++;
      } else if (ch < 0x800) {
        bytes += 2;
      } else if (isSurrogatePair(value, ch, i)) {
        bytes += 4;
        i++;
      } else {
        bytes += 3;
      }
    }
    return bytes;
  }

  private static boolean isSurrogatePair(String value, char ch, int index) {
    return Character.isHighSurrogate(ch)
        && index + 1 < value.length()
        && Character.isLowSurrogate(value.charAt(index + 1));
  }

  private static int searchTotal(JsonNode responseRoot) {
    JsonNode total = responseRoot.path("hits").path("total");
    return total.isInt() || total.isLong() ? total.asInt() : total.path("value").asInt(0);
  }

  private static boolean isTotalLowerBound(JsonNode responseRoot) {
    return RELATION_GTE.equalsIgnoreCase(
        responseRoot.path("hits").path("total").path("relation").asText(""));
  }

  record SearchPage(
      List<Map<String, Object>> assets,
      int hitCount,
      int total,
      boolean totalLowerBound,
      List<Object> lastSortValues,
      long responseBytes,
      boolean partialShardFailure) {}
}
