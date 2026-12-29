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

package org.openmetadata.it.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Verifies {@code POST /v1/search/query} ({@code doSearch} / {@code buildSearchRequestBuilder})
 * preserves {@code null} slots in {@code search_after} cursors as {@code FieldValue.NULL} rather
 * than stringifying them to {@code "null"}, which would otherwise repeat missing-value documents
 * across pages on Elasticsearch and OpenSearch (#40988).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class SearchAfterNullSortIT {
  private static final Logger LOG = LoggerFactory.getLogger(SearchAfterNullSortIT.class);
  private static final Duration INDEXED = Duration.ofSeconds(60);
  private static final Duration POLL = Duration.ofMillis(500);
  private static final Map<String, String> RECURSIVE_HARD_DELETE =
      Map.of("hardDelete", "true", "recursive", "true");
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SEARCH_QUERY_PATH = "/v1/search/query";

  private OpenMetadataClient admin;
  private TestNamespace namespace;
  private DatabaseService service;
  private Table firstTable;
  private Table secondTable;
  private String serviceFilter;

  @BeforeAll
  void setUp() {
    admin = SdkClients.adminClient();
    namespace = new TestNamespace("SearchAfterNullSortIT");
    service = DatabaseServiceTestFactory.createPostgres(namespace);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(namespace, service);
    firstTable = createUnownedTable(schema, "alpha");
    secondTable = createUnownedTable(schema, "beta");
    serviceFilter =
        String.format(
            "{\"query\":{\"term\":{\"service.fullyQualifiedName.keyword\":\"%s\"}}}",
            service.getFullyQualifiedName());
    awaitBothTablesIndexed();
  }

  @AfterAll
  void tearDown() {
    if (service != null) {
      try {
        admin.databaseServices().delete(service.getId().toString(), RECURSIVE_HARD_DELETE);
      } catch (RuntimeException error) {
        LOG.warn("Failed to clean up service in SearchAfterNullSortIT: {}", error.getMessage());
      }
    }
  }

  @Test
  void searchAfterCursorWithNullSortSlotAdvancesAcrossUnownedTables() throws Exception {
    JsonNode page1 = queryPage(1, null);
    JsonNode page1Hits = page1.path("hits").path("hits");
    assertEquals(1, page1Hits.size(), "Page 1 must return one table");
    List<Object> page1Sort = extractSortValues(page1Hits.get(0).path("sort"));
    assertTrue(page1Sort.size() >= 2, "Expected primary sort + deterministic tiebreak");
    assertNull(page1Sort.getFirst(), "Unowned table ownerName sort slot must be null");
    String firstFqn = page1Hits.get(0).path("_source").path("fullyQualifiedName").asText();

    JsonNode page2 = queryPage(1, page1Sort);
    JsonNode page2Hits = page2.path("hits").path("hits");
    assertEquals(1, page2Hits.size(), "Page 2 must advance to the second table");
    String secondFqn = page2Hits.get(0).path("_source").path("fullyQualifiedName").asText();
    assertEquals(
        Set.of(firstTable.getFullyQualifiedName(), secondTable.getFullyQualifiedName()),
        Set.of(firstFqn, secondFqn),
        "Pages 1 and 2 must return both distinct tables without repeating page 1");

    List<Object> page2Sort = extractSortValues(page2Hits.get(0).path("sort"));
    JsonNode page3 = queryPage(1, page2Sort);
    assertEquals(0, page3.path("hits").path("hits").size(), "Page 3 must be empty");
  }

  private Table createUnownedTable(DatabaseSchema schema, String suffix) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(namespace.prefix(suffix))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(ColumnBuilder.of("id", "BIGINT").build())));
  }

  private void awaitBothTablesIndexed() {
    Awaitility.await("two unowned tables indexed for " + service.getFullyQualifiedName())
        .atMost(INDEXED)
        .pollDelay(Duration.ZERO)
        .pollInterval(POLL)
        .ignoreException(IOException.class)
        .until(() -> queryPage(10, null).path("hits").path("hits").size() == 2);
  }

  private JsonNode queryPage(int size, List<Object> searchAfter) throws IOException {
    SearchRequest request =
        new SearchRequest()
            .withQuery("*")
            .withIndex("table")
            .withFrom(0)
            .withSize(size)
            .withSortFieldParam("ownerName")
            .withSortOrder("asc")
            .withQueryFilter(serviceFilter)
            .withFetchSource(true)
            .withIncludeSourceFields(List.of("id", "name", "fullyQualifiedName"))
            .withIncludeAggregations(false)
            .withDeleted(false)
            .withSearchAfter(searchAfter);
    String body =
        admin.getHttpClient().executeForString(HttpMethod.POST, SEARCH_QUERY_PATH, request);
    return MAPPER.readTree(body);
  }

  private static List<Object> extractSortValues(JsonNode sortNode) {
    return MAPPER.convertValue(sortNode, new TypeReference<List<Object>>() {});
  }
}
