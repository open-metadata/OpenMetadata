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
package org.openmetadata.it.tests.search.scale;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The lineage requests the UI sends, built the way the UI builds them: {@code rest/lineageAPI.ts},
 * {@code utils/Lineage/LineageQuery.utils.ts} and {@code ExploreUtils.getAggregationOptions}. A
 * benchmark of anything else would measure traffic no user produces.
 */
final class LineageUiRequests {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** {@code LINEAGE_SEARCH_SIZE}: the search box asks for at most this many matches. */
  static final int SEARCH_SIZE = 20;

  /** Filter dropdowns list this many options. */
  static final int OPTIONS_SIZE = 10;

  record Request(String method, String path, Map<String, String> query, String body) {}

  private LineageUiRequests() {}

  /** {@code getQuickFilterQuery}: one must clause per field, its values OR-ed as terms. */
  static String quickFilter(final String field, final String... values) {
    final ObjectNode root = MAPPER.createObjectNode();
    final ArrayNode should =
        root.putObject("query")
            .putObject("bool")
            .putArray("must")
            .addObject()
            .putObject("bool")
            .putArray("should");
    for (final String value : values) {
      should.addObject().putObject("term").put(field, value);
    }
    return root.toString();
  }

  /** Several quick filters selected at once: their must clauses in one bool. */
  static String combine(final String... filters) {
    final ObjectNode root = MAPPER.createObjectNode();
    final ArrayNode must = root.putObject("query").putObject("bool").putArray("must");
    for (final String filter : filters) {
      if (filter != null) {
        read(filter).path("query").path("bool").path("must").forEach(must::add);
      }
    }
    return root.toString();
  }

  /** {@code getLineageDomainScope} with an active domain: the domain or any of its subdomains. */
  static String domainScope(final String domainFqn) {
    final ObjectNode root = MAPPER.createObjectNode();
    final ObjectNode bool =
        root.putObject("query").putObject("bool").putArray("must").addObject().putObject("bool");
    final ArrayNode should = bool.putArray("should");
    should.addObject().putObject("term").put("domains.fullyQualifiedName", domainFqn);
    should.addObject().putObject("prefix").put("domains.fullyQualifiedName", domainFqn + ".");
    bool.put("minimum_should_match", 1);
    return root.toString();
  }

  /** {@code getLineageSearchQuery}: a case-insensitive contains-match on FQN or display name. */
  static String searchQuery(final String text, final String graphFilter) {
    final StringBuilder pattern = new StringBuilder("*");
    for (final char c : text.toLowerCase(Locale.ROOT).toCharArray()) {
      if (c == '\\' || c == '*' || c == '?') {
        pattern.append('\\');
      }
      pattern.append(c);
    }
    pattern.append('*');
    final ObjectNode root = MAPPER.createObjectNode();
    final ArrayNode must = root.putObject("query").putObject("bool").putArray("must");
    final ObjectNode nameMatch = must.addObject().putObject("bool");
    final ArrayNode should = nameMatch.putArray("should");
    for (final String field : new String[] {"fullyQualifiedName", "displayName.keyword"}) {
      should
          .addObject()
          .putObject("wildcard")
          .putObject(field)
          .put("value", pattern.toString())
          .put("case_insensitive", true);
    }
    nameMatch.put("minimum_should_match", 1);
    if (graphFilter != null) {
      must.add(read(graphFilter).path("query"));
    }
    return root.toString();
  }

  /** {@code getQueryFilterWithFqn}: the graph's filter plus an exact FQN, which a reveal sends. */
  static String revealFilter(final String graphFilter, final String fqn) {
    final ObjectNode root = MAPPER.createObjectNode();
    final ArrayNode must = root.putObject("query").putObject("bool").putArray("must");
    if (graphFilter != null) {
      read(graphFilter).path("query").path("bool").path("must").forEach(must::add);
    }
    must.addObject().putObject("term").put("fullyQualifiedName", fqn);
    return root.toString();
  }

  /** {@code getLineageDataByFQN}. {@code direction} non-null is a Load more of one side. */
  static Request graph(
      final String fqn,
      final String type,
      final int up,
      final int down,
      final int size,
      final String queryFilter) {
    return page(fqn, type, up, down, size, queryFilter, null, null, null);
  }

  static Request page(
      final String fqn,
      final String type,
      final int up,
      final int down,
      final int size,
      final String queryFilter,
      final Integer from,
      final String parentFqn,
      final String direction) {
    final Map<String, String> query = new LinkedHashMap<>();
    query.put("fqn", fqn);
    query.put("type", type);
    query.put("upstreamDepth", String.valueOf(up));
    query.put("downstreamDepth", String.valueOf(down));
    query.put("includeDeleted", "false");
    query.put("size", String.valueOf(size));
    putIfSet(query, "query_filter", queryFilter);
    putIfSet(query, "from", from == null ? null : String.valueOf(from));
    putIfSet(query, "parent_fqn", parentFqn);
    final String path =
        direction == null ? "/v1/lineage/getLineage" : "/v1/lineage/getLineage/" + direction;
    return new Request("GET", path, query, null);
  }

  /** A filter dropdown's options: {@code postLineageAggregateFieldOptions}, value wrapped in .*. */
  static Request options(
      final String fqn,
      final String type,
      final int up,
      final int down,
      final String field,
      final String typed,
      final String queryFilter) {
    final ObjectNode aggregation =
        MAPPER
            .createObjectNode()
            .put("index", "all")
            .put("fieldName", field)
            .put("fieldValue", typed == null || typed.isEmpty() ? ".*" : ".*" + typed + ".*")
            .put("query", queryFilter == null ? "" : queryFilter)
            .put("size", OPTIONS_SIZE);
    return aggregate(fqn, type, up, down, aggregation);
  }

  /** {@code searchLineageNodes}. */
  static Request search(
      final String fqn,
      final String type,
      final int up,
      final int down,
      final String text,
      final String graphFilter) {
    final ObjectNode aggregation =
        MAPPER
            .createObjectNode()
            .put("index", "all")
            .put("fieldName", "fullyQualifiedName")
            .put("fieldValue", ".*")
            .put("query", searchQuery(text, graphFilter))
            .put("size", SEARCH_SIZE);
    final ArrayNode sourceFields = aggregation.putArray("sourceFields");
    for (final String field :
        new String[] {
          "id", "name", "displayName", "fullyQualifiedName", "entityType", "serviceType"
        }) {
      sourceFields.add(field);
    }
    aggregation.putObject("topHits").put("size", 1);
    return aggregate(fqn, type, up, down, aggregation);
  }

  /** {@code getLineageByEntityCount}: Impact Analysis, downstream. */
  static Request impact(
      final String fqn,
      final String type,
      final int depth,
      final int from,
      final int size,
      final String queryFilter) {
    final Map<String, String> query = new LinkedHashMap<>();
    query.put("fqn", fqn);
    query.put("entityType", type);
    query.put("direction", "Downstream");
    query.put("nodeDepth", String.valueOf(depth));
    query.put("maxDepth", String.valueOf(depth));
    query.put("upstreamDepth", "0");
    query.put("downstreamDepth", String.valueOf(depth));
    query.put("from", String.valueOf(from));
    query.put("size", String.valueOf(size));
    query.put("include_pagination_info", "true");
    putIfSet(query, "query_filter", queryFilter);
    return new Request("GET", "/v1/lineage/getLineageByEntityCount", query, null);
  }

  private static Request aggregate(
      final String fqn,
      final String type,
      final int up,
      final int down,
      final ObjectNode aggregation) {
    final ObjectNode body =
        MAPPER
            .createObjectNode()
            .put("fqn", fqn)
            .put("type", type)
            .put("upstreamDepth", up)
            .put("downstreamDepth", down);
    body.set("aggregation", aggregation);
    return new Request("POST", "/v1/lineage/aggregate", Map.of(), body.toString());
  }

  private static void putIfSet(
      final Map<String, String> query, final String key, final String value) {
    if (value != null) {
      query.put(key, value);
    }
  }

  private static JsonNode read(final String json) {
    try {
      return MAPPER.readTree(json);
    } catch (final JsonProcessingException e) {
      throw new IllegalArgumentException("Not a JSON query: " + json, e);
    }
  }
}
