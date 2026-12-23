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

package org.openmetadata.service.search.lineage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * A search response's hits as a caller whose search reads are filtered may see what they name about
 * other assets. The query already left out the hits the caller may not read; each remaining hit's
 * {@code upstreamLineage} follows {@link UpstreamLineageEntries}, decided in one batch for the whole
 * response. Admins and callers whose search reads are not filtered get the response as it is.
 * ADR:2026-12-11-search-hits-name-only-the-lineage-the-caller-can-view
 */
public final class SearchHitLineageFilter {
  private static final List<String> LINEAGE_FIELDS =
      List.of(UpstreamLineageEntries.FIELD, UpstreamLineageEntries.SQL_QUERIES);
  private static final String HITS = "hits";
  private static final String SOURCE = "_source";
  private static final String INNER_HITS = "inner_hits";
  private static final String AGGREGATIONS = "aggregations";

  private final SearchLineagePermissionFilter permissionFilter;

  SearchHitLineageFilter(SearchLineagePermissionFilter permissionFilter) {
    this.permissionFilter = permissionFilter;
  }

  /**
   * {@code response} as the caller may see it. {@code decision} is the Search enforcement decision
   * the hits were read under.
   */
  public static Response filter(
      Response response,
      Authorizer authorizer,
      SecurityContext securityContext,
      SubjectContext subject,
      SearchAccessDecision decision) {
    return isFiltered(subject, decision)
        ? new SearchHitLineageFilter(new SearchLineagePermissionFilter(authorizer))
            .filter(response, securityContext)
        : response;
  }

  /** Whether the caller's search reads are filtered, as the search query was. */
  static boolean isFiltered(SubjectContext subject, SearchAccessDecision decision) {
    return decision == SearchAccessDecision.ENFORCED && subject != null && !subject.isAdmin();
  }

  Response filter(Response response, SecurityContext securityContext) {
    Object body = response.getEntity();
    Response result = response;
    if (response.getStatus() == Response.Status.OK.getStatusCode() && mayNameLineage(body)) {
      JsonNode root =
          body instanceof String json ? JsonUtils.readTree(json) : JsonUtils.valueToTree(body);
      List<ObjectNode> sources = sourcesWithLineage(root);
      if (!sources.isEmpty()) {
        filterSources(sources, securityContext);
        result =
            Response.fromResponse(response)
                .entity(body instanceof String ? root.toString() : root)
                .build();
      }
    }
    return result;
  }

  /** The hit sources that carry lineage: hits, inner hits and aggregation hits. */
  static List<ObjectNode> sourcesWithLineage(JsonNode root) {
    List<ObjectNode> sources = new ArrayList<>();
    addHitSources(root.path(HITS).path(HITS), sources);
    addAggregationHitSources(root.path(AGGREGATIONS), sources);
    return sources;
  }

  private static boolean mayNameLineage(Object body) {
    return body instanceof String json
        ? LINEAGE_FIELDS.stream().anyMatch(field -> json.contains("\"" + field + "\""))
        : body != null;
  }

  private void filterSources(List<ObjectNode> sources, SecurityContext securityContext) {
    List<Map<String, Object>> documents =
        sources.stream().map(SearchHitLineageFilter::lineageOf).toList();
    permissionFilter.filterUpstreamLineage(securityContext, documents);
    for (int i = 0; i < sources.size(); i++) {
      writeLineage(documents.get(i), sources.get(i));
    }
  }

  private static Map<String, Object> lineageOf(ObjectNode source) {
    Map<String, Object> document = new HashMap<>();
    LINEAGE_FIELDS.stream()
        .filter(source::hasNonNull)
        .forEach(
            field -> document.put(field, JsonUtils.convertValue(source.get(field), Object.class)));
    return document;
  }

  private static void writeLineage(Map<String, Object> document, ObjectNode source) {
    document.forEach((field, value) -> source.set(field, JsonUtils.valueToTree(value)));
  }

  private static boolean carriesLineage(ObjectNode source) {
    return LINEAGE_FIELDS.stream().anyMatch(source::hasNonNull);
  }

  private static void addHitSources(JsonNode hits, List<ObjectNode> sources) {
    for (JsonNode hit : hits) {
      if (hit.path(SOURCE) instanceof ObjectNode source && carriesLineage(source)) {
        sources.add(source);
      }
      for (JsonNode innerHits : hit.path(INNER_HITS)) {
        addHitSources(innerHits.path(HITS).path(HITS), sources);
      }
    }
  }

  private static void addAggregationHitSources(JsonNode aggregation, List<ObjectNode> sources) {
    if (aggregation.isObject()) {
      addHitSources(aggregation.path(HITS).path(HITS), sources);
      aggregation.properties().stream()
          .filter(property -> !HITS.equals(property.getKey()))
          .forEach(property -> addAggregationHitSources(property.getValue(), sources));
    } else if (aggregation.isArray()) {
      aggregation.forEach(child -> addAggregationHitSources(child, sources));
    }
  }
}
