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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;

/**
 * Waits for, and checks, the owners and domains of entries in the search indices, for the
 * nearest-inherited-value integration tests ({@code NearestInherited*ValuePropagationIT}).
 */
final class NearestInheritedSearchAssertions {
  static final String OWNERS = "owners";
  static final String DOMAINS = "domains";
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration UNCHANGED_FOR = Duration.ofSeconds(3);

  private NearestInheritedSearchAssertions() {}

  static void awaitEntry(
      final String entityType, final UUID id, final String field, final List<String> expected) {
    Awaitility.await("%s %s of %s in search".formatted(entityType, field, id))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(expected, entryIds(entityType, id, field)));
  }

  // The change has reached this entry's siblings by now; it must not reach this one.
  static void assertEntryStays(
      final String entityType, final UUID id, final String field, final List<String> expected) {
    Awaitility.await("%s %s of %s stays in search".formatted(entityType, field, id))
        .during(UNCHANGED_FOR)
        .atMost(UNCHANGED_FOR.plusSeconds(5))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(() -> assertEquals(expected, entryIds(entityType, id, field)));
  }

  static List<String> entryIds(final String entityType, final UUID id, final String field)
      throws Exception {
    final SearchRepository repository = Entity.getSearchRepository();
    final String index =
        repository.getIndexMapping(entityType).getIndexName(repository.getClusterAlias());
    final JsonNode doc = MAPPER.readTree(search("GET", "/%s/_doc/%s".formatted(index, id)));
    return StreamSupport.stream(doc.path("_source").path(field).spliterator(), false)
        .map(ref -> ref.path("id").asText())
        .toList();
  }

  static Map<String, List<String>> entryOwnersMatching(
      final String entityType, final String field, final UUID value) throws Exception {
    return entryReferencesMatching(entityType, field, value, OWNERS);
  }

  // The ids of the references in {@code referenceField} of each entry whose {@code field} is
  // {@code value}.
  static Map<String, List<String>> entryReferencesMatching(
      final String entityType, final String field, final UUID value, final String referenceField)
      throws Exception {
    final JsonNode hits =
        MAPPER
            .readTree(
                search(
                    "POST",
                    "/%s/_search".formatted(indexOf(entityType)),
                    """
                    {"size": 1000, "_source": ["id", "%s"],
                     "query": {"term": {"%s": "%s"}}}
                    """
                        .formatted(referenceField, field, value)))
            .path("hits")
            .path("hits");
    final Map<String, List<String>> owners = new LinkedHashMap<>();
    for (final JsonNode hit : hits) {
      owners.put(
          hit.path("_id").asText(),
          StreamSupport.stream(hit.path("_source").path(referenceField).spliterator(), false)
              .map(ref -> ref.path("id").asText())
              .toList());
    }
    return owners;
  }

  static void awaitColumnOwners(final UUID tableId, final List<String> expected) {
    awaitColumnReferences(tableId, OWNERS, expected);
  }

  static void awaitColumnDomains(final UUID tableId, final List<String> expected) {
    awaitColumnReferences(tableId, DOMAINS, expected);
  }

  private static void awaitColumnReferences(
      final UUID tableId, final String referenceField, final List<String> expected) {
    Awaitility.await("column %s of table %s in search".formatted(referenceField, tableId))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              final Map<String, List<String>> columns =
                  entryReferencesMatching(Entity.TABLE_COLUMN, "table.id", tableId, referenceField);
              assertEquals(1, columns.size());
              columns.values().forEach(owners -> assertEquals(expected, owners));
            });
  }

  static String indexOf(final String entityType) {
    final SearchRepository repository = Entity.getSearchRepository();
    return repository.getIndexMapping(entityType).getIndexName(repository.getClusterAlias());
  }

  static String search(final String method, final String path) throws Exception {
    return search(method, path, null);
  }

  static String search(final String method, final String path, final String body) throws Exception {
    final Request request = new Request(method, path);
    if (body != null) {
      request.setJsonEntity(body);
    }
    try (Rest5Client client = TestSuiteBootstrap.createSearchClient()) {
      return new String(
          client.performRequest(request).getEntity().getContent().readAllBytes(),
          StandardCharsets.UTF_8);
    }
  }
}
