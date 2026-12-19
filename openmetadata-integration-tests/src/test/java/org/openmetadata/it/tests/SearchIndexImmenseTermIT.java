/*
 *  Copyright 2024 Collate.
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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * Regression guard for the two failures that drove the recursive {@code children} mapping change,
 * exercised together in one worst-case fixture: a struct sub-column nested 25 levels deep (past the
 * default {@code index.mapping.depth.limit} of 20) whose leaf description exceeds Lucene's per-term
 * limit (32,766 bytes) — e.g. a ~50 KB Looker/DAX expression.
 *
 * <ul>
 *   <li><b>Indexing never fails:</b> mapping the recursive {@code children} as {@code object}/{@code
 *       "enabled": false} makes it a terminal mapping node — the subtree is stored in {@code _source}
 *       but never parsed — so arbitrary document depth adds zero mapping depth and the oversized leaf
 *       is never indexed as a keyword term. The container always indexes on both engines.
 *   <li><b>Column-name searchability is bounded by the configured depth:</b> the analyzed {@code
 *       columnNamesFuzzy} field is built from the flattened column hierarchy, capped at the depth
 *       limit, so a 25-level leaf name is dropped under the default limit of 20. The assertion is on
 *       the indexed {@code columnNamesFuzzy} value (deterministic given the depth), not on a fuzzy
 *       query match (whose relevance/refresh timing is unrelated to the depth being exercised here).
 * </ul>
 */
@Slf4j
@ExtendWith(TestNamespaceExtension.class)
public class SearchIndexImmenseTermIT {

  private static final String CONTAINER_ASSET_TYPE = "container";
  private static final String TABLE_ASSET_TYPE = "table";
  private static final int LUCENE_MAX_TERM_BYTES = 32766;
  private static final int NESTING_DEPTH = 25;
  private static final int TOKEN_LENGTH = 10;
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  private record NestedContainer(
      String containerId, String leafColumnName, String descriptionToken) {}

  @Test
  void immenseTermDeepContainerIndexesAndColumnDepthIsBounded(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    StorageService service = StorageServiceTestFactory.createS3(ns);

    // Default depth limit (20): the container indexes despite the >32 KB leaf, but the
    // 25-level-deep column name is dropped from the flattened columnNamesFuzzy.
    NestedContainer withDefault = createDeeplyNestedContainer(ns, client, service, "depthdefault");
    awaitContainerSearchable(withDefault.descriptionToken(), withDefault.containerId());
    assertFalse(
        indexedColumnNamesFuzzy(withDefault).contains(withDefault.leafColumnName()),
        "With the default depth limit the 25-level-deep column name must be dropped");
  }

  /**
   * The same worst case on a table: it still indexes, and a column within the depth limit still
   * finds the table through {@code columnNamesFuzzy}, which replaced the dropped flattened {@code
   * columns.children.name} search field.
   */
  @Test
  void immenseTermDeepTableIndexesAndInLimitColumnNameFindsIt(TestNamespace ns) throws Exception {
    String token = lettersToken();
    String descriptionToken = "deeptable" + token;
    String searchableColumnName = "findablecol" + token;
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    CreateTable request = new CreateTable();
    request.setName(ns.prefix("deep-table") + token);
    // The namespaced name shares its run/class prefix with every table here, so it can rank
    // below the top 10; a unique letters-only description term finds this table alone.
    request.setDescription(descriptionToken);
    request.setDatabaseSchema(schema.getFullyQualifiedName());
    request.setColumns(
        List.of(
            buildDeeplyNestedColumn(token, "deepleaf" + token, buildOversizedExpression()),
            new Column()
                .withName(searchableColumnName)
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(64)));
    Table table = SdkClients.adminClient().tables().create(request);

    awaitSearchable(TABLE_ASSET_TYPE, descriptionToken, table.getId().toString());
    awaitFoundByName(TABLE_ASSET_TYPE, request.getName(), table.getId().toString());
    awaitSearchable(TABLE_ASSET_TYPE, searchableColumnName, table.getId().toString());
  }

  /** Ten random letters from a-f, drawn from UUIDs until there are enough of them. */
  private static String lettersToken() {
    StringBuilder letters = new StringBuilder();
    while (letters.length() < TOKEN_LENGTH) {
      letters.append(UUID.randomUUID().toString().replaceAll("[^a-f]", ""));
    }
    return letters.substring(0, TOKEN_LENGTH);
  }

  private NestedContainer createDeeplyNestedContainer(
      TestNamespace ns, OpenMetadataClient client, StorageService service, String label)
      throws Exception {
    // Short, letters-only token: keeps the leaf name a single exactly-matchable term and keeps
    // columnNamesFuzzy small enough to index and refresh promptly.
    String token = "imm" + lettersToken();
    String descriptionToken = label + token;
    String leafColumnName = "deepleaf" + token;
    String oversizedLeaf = buildOversizedExpression();
    assertTrue(
        oversizedLeaf.getBytes(StandardCharsets.UTF_8).length > LUCENE_MAX_TERM_BYTES,
        "Fixture must exceed the Lucene term limit to exercise the original failure");

    Column topLevelColumn = buildDeeplyNestedColumn(token, leafColumnName, oversizedLeaf);
    ContainerDataModel dataModel = new ContainerDataModel().withColumns(List.of(topLevelColumn));
    CreateContainer request = new CreateContainer();
    request.setName(ns.prefix(label + "-container"));
    request.setService(service.getFullyQualifiedName());
    request.setDescription(descriptionToken);
    request.setDataModel(dataModel);
    Container container = client.containers().create(request);
    log.info(
        "Created container {} nested {} levels deep with a {}-byte leaf",
        container.getId(),
        NESTING_DEPTH,
        oversizedLeaf.getBytes(StandardCharsets.UTF_8).length);
    return new NestedContainer(container.getId().toString(), leafColumnName, descriptionToken);
  }

  private Column buildDeeplyNestedColumn(
      String token, String leafColumnName, String oversizedLeaf) {
    Column nested =
        new Column()
            .withName(leafColumnName)
            .withDataType(ColumnDataType.VARCHAR)
            .withDataLength(256)
            .withDescription(oversizedLeaf);
    for (int level = NESTING_DEPTH; level >= 1; level--) {
      nested =
          new Column()
              .withName("lvl" + level + "_" + token)
              .withDataType(ColumnDataType.STRUCT)
              .withChildren(List.of(nested));
    }
    return nested;
  }

  private static String buildOversizedExpression() {
    String unit = "Expression : SUM(CASE WHEN revenue > 0 THEN revenue END) 収益 / ";
    int unitBytes = unit.getBytes(StandardCharsets.UTF_8).length;
    int targetBytes = LUCENE_MAX_TERM_BYTES + 20_000;
    StringBuilder builder = new StringBuilder();
    for (int bytes = 0; bytes < targetBytes; bytes += unitBytes) {
      builder.append(unit);
    }
    return builder.toString();
  }

  private void awaitContainerSearchable(String token, String containerId) {
    awaitSearchable(CONTAINER_ASSET_TYPE, token, containerId);
  }

  private void awaitSearchable(String index, String query, String entityId) {
    QueuedSearchWrites.await();
    Awaitility.await(index + " found in search by " + query)
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(2, TimeUnit.SECONDS)
        .ignoreExceptions()
        .untilAsserted(() -> assertTrue(search(index, query).body().contains(entityId)));
  }

  /** The indexed {@code columnNamesFuzzy} of the container, located by its unique description. */
  private String indexedColumnNamesFuzzy(NestedContainer c) throws Exception {
    JsonNode root = MAPPER.readTree(searchContainers(c.descriptionToken()).body());
    String result = "";
    for (JsonNode hit : root.path("hits").path("hits")) {
      if (c.containerId().equals(hit.path("_source").path("id").asText())) {
        result = hit.path("_source").path("columnNamesFuzzy").asText();
      }
    }
    return result;
  }

  /** Finds the entity by an exact {@code name.keyword} filter, which ranking cannot push out. */
  private void awaitFoundByName(String index, String name, String entityId) {
    String filter = MAPPER.createObjectNode().set("query", nameTerm(name)).toString();
    Awaitility.await(index + " found by its exact name " + name)
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(2, TimeUnit.SECONDS)
        .ignoreExceptions()
        .untilAsserted(() -> assertTrue(search(index, "*", filter).body().contains(entityId)));
  }

  private static JsonNode nameTerm(String name) {
    return MAPPER
        .createObjectNode()
        .set("term", MAPPER.createObjectNode().put("name.keyword", name));
  }

  private HttpResponse<String> searchContainers(String token) throws Exception {
    return search(CONTAINER_ASSET_TYPE, token);
  }

  private HttpResponse<String> search(String index, String query) throws Exception {
    return adminRequest(searchPath(index, query));
  }

  private HttpResponse<String> search(String index, String query, String queryFilter)
      throws Exception {
    return adminRequest(
        searchPath(index, query)
            + "&query_filter="
            + URLEncoder.encode(queryFilter, StandardCharsets.UTF_8));
  }

  private static String searchPath(String index, String query) {
    return "/v1/search/query?q="
        + URLEncoder.encode(query, StandardCharsets.UTF_8)
        + "&index="
        + index
        + "&from=0&size=10&deleted=false";
  }

  private HttpResponse<String> adminRequest(String path) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
