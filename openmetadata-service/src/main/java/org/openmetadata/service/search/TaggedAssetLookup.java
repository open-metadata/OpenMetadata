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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchConstants.ENTITY_TYPE;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.Lists;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Finds the assets behind the FQN hashes {@code tag_usage} holds for a tag: by the tag, except the
 * columns, which are found by hash.
 * ADR:2026-12-24-glossary-tag-validation-finds-assets-by-tag-and-columns-by-hash
 */
public final class TaggedAssetLookup {
  static final int PAGE_SIZE = 500;
  private static final String FIELD_ID = "id";
  private static final String FIELD_TAGS = "tags";
  private static final String SORT_BY_ID = "id.keyword";

  private final SearchGateway gateway;
  private final String index;
  private final String testCaseIndex;
  private final AccessScope scope;

  public TaggedAssetLookup(
      SearchGateway gateway, String index, String testCaseIndex, AccessScope scope) {
    this.gateway = gateway;
    this.index = index;
    this.testCaseIndex = testCaseIndex;
    this.scope = scope;
  }

  /** Adds to {@code found}, keyed by FQN hash, the assets of {@code fqnHashes} it does not hold. */
  public void addAssets(
      String tagFqn, Set<String> fqnHashes, boolean deleted, Map<String, EntityReference> found)
      throws IOException {
    addAssetsByQuery(request(index, taggedWith(tagFqn), deleted), fqnHashes, found);
    addColumnsByHash(fqnHashes, deleted, found);
    addAssetsByQuery(request(testCaseIndex, testCaseTaggedWith(tagFqn), deleted), fqnHashes, found);
  }

  private void addAssetsByQuery(
      SearchRequest request, Set<String> fqnHashes, Map<String, EntityReference> found)
      throws IOException {
    request.withSize(PAGE_SIZE).withSortFieldParam(SORT_BY_ID).withSortOrder("asc");
    List<Object> cursor = List.of();
    boolean hasMore = !found.keySet().containsAll(fqnHashes);
    while (hasMore) {
      JsonNode hits = search(request.withSearchAfter(cursor));
      addHits(hits, fqnHashes, found);
      List<Object> next = cursorAfter(hits);
      hasMore =
          hits.size() == PAGE_SIZE
              && !next.equals(cursor)
              && !found.keySet().containsAll(fqnHashes);
      cursor = next;
    }
  }

  private void addColumnsByHash(
      Set<String> fqnHashes, boolean deleted, Map<String, EntityReference> found)
      throws IOException {
    List<String> missing =
        fqnHashes.stream().filter(fqnHash -> !found.containsKey(fqnHash)).toList();
    for (List<String> batch : Lists.partition(missing, PAGE_SIZE)) {
      SearchRequest request = request(index, columnsHashedAs(batch), deleted);
      addHits(search(request.withSize(batch.size())), fqnHashes, found);
    }
  }

  private static SearchRequest request(
      String index, Map<String, Object> boolQuery, boolean deleted) {
    return new SearchRequest()
        .withQuery("*")
        .withQueryFilter(JsonUtils.pojoToJson(Map.of("query", Map.of("bool", boolQuery))))
        .withIndex(index)
        .withFrom(0)
        .withDeleted(deleted)
        .withFetchSource(true)
        .withIncludeSourceFields(List.of(FIELD_ID, FIELD_FULLY_QUALIFIED_NAME, ENTITY_TYPE))
        .withIncludeAggregations(false)
        .withIncludeHighlights(false);
  }

  /** Leaves columns out: a column's document also carries the terms of its table. */
  private static Map<String, Object> taggedWith(String tagFqn) {
    return Map.of(
        "filter", List.of(term(TAGS_FQN, tagFqn)),
        "must_not", List.of(term(ENTITY_TYPE, Entity.TABLE_COLUMN)));
  }

  /** Test cases are the one index whose {@code tags} are nested. */
  private static Map<String, Object> testCaseTaggedWith(String tagFqn) {
    return Map.of(
        "filter",
        List.of(Map.of("nested", Map.of("path", FIELD_TAGS, "query", term(TAGS_FQN, tagFqn)))));
  }

  private static Map<String, Object> columnsHashedAs(List<String> fqnHashes) {
    return Map.of(
        "filter",
        List.of(
            Map.of("terms", Map.of(FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, fqnHashes)),
            term(ENTITY_TYPE, Entity.TABLE_COLUMN)));
  }

  private static Map<String, Object> term(String field, String value) {
    return Map.of("term", Map.of(field, value));
  }

  private JsonNode search(SearchRequest request) throws IOException {
    try (Response response = gateway.search(request, scope)) {
      return JsonUtils.readTree((String) response.getEntity()).path("hits").path("hits");
    }
  }

  /** The hash comes from the document's FQN: a rename rewrites the FQN but not {@code fqnHash}. */
  private static void addHits(
      JsonNode hits, Set<String> fqnHashes, Map<String, EntityReference> found) {
    for (JsonNode hit : hits) {
      JsonNode source = hit.path("_source");
      String fqn = source.path(FIELD_FULLY_QUALIFIED_NAME).asText();
      String type = source.path(ENTITY_TYPE).asText();
      if (!nullOrEmpty(fqn) && !nullOrEmpty(type)) {
        String fqnHash = FullyQualifiedName.buildHash(fqn);
        if (fqnHashes.contains(fqnHash)) {
          found.putIfAbsent(
              fqnHash,
              new EntityReference()
                  .withId(UUID.fromString(source.path(FIELD_ID).asText()))
                  .withFullyQualifiedName(fqn)
                  .withType(type));
        }
      }
    }
  }

  private static List<Object> cursorAfter(JsonNode hits) {
    List<Object> cursor = new ArrayList<>();
    if (!hits.isEmpty()) {
      hits.get(hits.size() - 1).path("sort").forEach(value -> cursor.add(value.asText()));
    }
    return cursor;
  }
}
