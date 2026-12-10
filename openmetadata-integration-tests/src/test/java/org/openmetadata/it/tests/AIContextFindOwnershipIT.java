/*
 *  Copyright 2026 Collate.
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;

/**
 * {@code find_context} and {@code GET /v1/ai/context/find} answer a caller whose view of knowledge
 * comes from an ownership rule with the metrics and assets they own and nothing else, while a
 * caller with no view of knowledge is still refused. The vector index is replaced by one that
 * returns both metrics for any question, ranking the one the caller may not view first, so the
 * authorization, entity reads and candidate routing under test run as they do in production.
 *
 * <p>The owner-only caller is a bot whose one role allows ViewAll when {@code isOwner()}: a user
 * also holds the organization's unconditional ViewAll through their team, a bot only its own roles.
 * A user narrowed by a deny on what they do not own is the same caller written as a deny.
 */
@Isolated("Temporarily wraps the shared search repository with a fixed vector index")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AIContextFindOwnershipIT extends McpTestBase {
  private static final String FIND = "/api/v1/ai/context/find";
  private static final String ATTACHED_KNOWLEDGE = "/api/v1/ai/context/attachedKnowledge";
  private static final String IMPERSONATE_HEADER = "X-Impersonate-User";
  private static final int FORBIDDEN = 403;
  private static final List<String> OWNED_TYPES =
      List.of(Entity.GLOSSARY_TERM, Entity.METRIC, Entity.PAGE, Entity.TABLE);

  private final TestNamespace namespace = new TestNamespace("AIContextFindOwnershipIT");

  private Table ownedTable;
  private Table otherTable;
  private Table ownedViaOtherTable;
  private Metric ownedMetric;
  private Metric otherMetric;
  private OwnershipRuleCallers callers;

  @BeforeAll
  void setUp() throws Exception {
    initAuth();
    callers = OwnershipRuleCallers.create(namespace, OWNED_TYPES, List.of(Entity.METRIC));
    List<EntityReference> owners = callers.owners();
    DatabaseSchema schema = schema();
    ownedTable = table(schema, "owned", owners);
    otherTable = table(schema, "other", List.of());
    ownedViaOtherTable = table(schema, "owned_via_other", owners);
    otherMetric = metric("other", null, List.of());
    ownedMetric = metric("owned", otherMetric.getFullyQualifiedName(), owners);
    metric("hidden_variant", ownedMetric.getFullyQualifiedName(), List.of());
    applyTo(ownedMetric, ownedTable, otherTable);
    applyTo(otherMetric, ownedViaOtherTable);
  }

  @AfterAll
  void tearDown() {
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  void anOwnerRuleCallerFindsOnlyTheMetricAndAssetsTheyOwn() throws Exception {
    withFixedVectorIndex(
        () -> {
          assertOwnedOnly(restFind(callers.ownerBotToken(), null, 10));
          assertOwnedOnly(mcpFind(callers.ownerBotToken(), null, 10));
        });
  }

  @Test
  void aCallerDeniedWhatTheyDoNotOwnFindsOnlyWhatTheyOwn() throws Exception {
    withFixedVectorIndex(
        () -> {
          assertOwnedOnly(restFind(callers.ownerUserToken(), null, 10));
          assertOwnedOnly(mcpFind(callers.ownerUserToken(), null, 10));
        });
  }

  @Test
  void aBotImpersonatingAnOwnerFindsOnlyWhatThatOwnerMayView() throws Exception {
    withFixedVectorIndex(
        () -> {
          assertOwnedOnly(restFind(callers.impersonatorToken(), callers.ownerUserName(), 10));
          assertOwnedOnly(mcpFind(callers.impersonatorToken(), callers.ownerUserName(), 10));
        });
  }

  @Test
  void aMetricTheCallerMayNotViewTakesNoPlaceInTheRequestedSize() throws Exception {
    withFixedVectorIndex(
        () -> {
          assertEquals(
              Set.of(ownedMetric.getFullyQualifiedName()),
              itemFqns(restFind(callers.ownerBotToken(), null, 1)));
          assertEquals(
              Set.of(otherMetric.getFullyQualifiedName()), itemFqns(restFind(authToken, null, 1)));
        });
  }

  @Test
  void aMetricsParentAndVariantsAnswerToTheCallersView() throws Exception {
    withFixedVectorIndex(
        () -> {
          JsonNode asOwner = metricItem(mcpFind(callers.ownerBotToken(), null, 10), ownedMetric);
          assertTrue(asOwner.path("parent").isMissingNode(), asOwner::toString);
          assertEquals(0, asOwner.path("childrenCount").asInt(), asOwner::toString);

          JsonNode asAdmin = metricItem(mcpFind(authToken, null, 10), ownedMetric);
          assertEquals(
              otherMetric.getFullyQualifiedName(),
              asAdmin.path("parent").path("fullyQualifiedName").asText(),
              asAdmin::toString);
          assertEquals(1, asAdmin.path("childrenCount").asInt(), asAdmin::toString);
        });
  }

  @Test
  void anAdminAndAUserWithNoRoleStillFindEverything() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (String token : List.of(authToken, callers.plainUserToken())) {
            assertEverything(restFind(token, null, 10));
            assertEverything(mcpFind(token, null, 10));
          }
        });
  }

  @Test
  void aCallerWithNoViewOfKnowledgeIsStillRefused() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (String token : List.of(callers.noViewBotToken(), callers.deniedUserToken())) {
            assertEquals(FORBIDDEN, restFindResponse(token, null, 10).statusCode());
            assertMcpForbidden(mcpCall(token, null, 10));
          }
          assertEquals(
              FORBIDDEN,
              attachedKnowledgeResponse(callers.noViewBotToken(), ownedTable).statusCode());
        });
  }

  @Test
  void anOwnerRuleCallerReadsTheKnowledgeAttachedToTheAssetsTheyOwn() throws Exception {
    assertEquals(
        Set.of(ownedMetric.getFullyQualifiedName()),
        attachedKnowledge(callers.ownerBotToken(), ownedTable));
    assertEquals(Set.of(), attachedKnowledge(callers.ownerBotToken(), ownedViaOtherTable));
    assertEquals(
        Set.of(otherMetric.getFullyQualifiedName()),
        attachedKnowledge(authToken, ownedViaOtherTable));
  }

  private void assertOwnedOnly(JsonNode found) {
    assertEquals(Set.of(ownedMetric.getFullyQualifiedName()), itemFqns(found), found::toString);
    assertEquals(Set.of(ownedTable.getFullyQualifiedName()), candidateFqns(found), found::toString);
  }

  private void assertEverything(JsonNode found) {
    assertEquals(
        Set.of(ownedMetric.getFullyQualifiedName(), otherMetric.getFullyQualifiedName()),
        itemFqns(found),
        found::toString);
    assertEquals(
        Set.of(
            ownedTable.getFullyQualifiedName(),
            otherTable.getFullyQualifiedName(),
            ownedViaOtherTable.getFullyQualifiedName()),
        candidateFqns(found),
        found::toString);
  }

  private static void assertMcpForbidden(JsonNode response) {
    JsonNode result = response.path("result");
    assertTrue(result.path("isError").asBoolean(), response::toString);
    assertEquals(
        FORBIDDEN, result.path("structuredContent").path("statusCode").asInt(), response::toString);
  }

  private static JsonNode metricItem(JsonNode found, Metric metric) {
    JsonNode match = null;
    for (JsonNode item : found.path("items")) {
      if (metric.getFullyQualifiedName().equals(item.path("fullyQualifiedName").asText())) {
        match = item;
      }
    }
    assertTrue(match != null, found::toString);
    return match;
  }

  private static Set<String> itemFqns(JsonNode found) {
    return fqns(found.path("items"));
  }

  private static Set<String> candidateFqns(JsonNode found) {
    return fqns(found.path("candidateAssets"));
  }

  private static Set<String> fqns(JsonNode array) {
    Set<String> fqns = new TreeSet<>();
    array.forEach(node -> fqns.add(node.path("fullyQualifiedName").asText()));
    return fqns;
  }

  private JsonNode restFind(String token, String impersonate, int size) throws Exception {
    HttpResponse<String> response = restFindResponse(token, impersonate, size);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(response.body());
  }

  private HttpResponse<String> restFindResponse(String token, String impersonate, int size)
      throws Exception {
    String query = URLEncoder.encode("monthly revenue", StandardCharsets.UTF_8);
    return send(request(FIND + "?q=" + query + "&size=" + size, token, impersonate).GET().build());
  }

  private JsonNode mcpFind(String token, String impersonate, int size) throws Exception {
    JsonNode response = mcpCall(token, impersonate, size);
    JsonNode result = response.path("result");
    assertFalse(result.path("isError").asBoolean(), response::toString);
    return OBJECT_MAPPER.readTree(result.path("content").path(0).path("text").asText());
  }

  private JsonNode mcpCall(String token, String impersonate, int size) throws Exception {
    Map<String, Object> call =
        McpTestUtils.createToolCallRequest(
            "find_context", Map.of("query", "monthly revenue", "format", "json", "size", size));
    HttpResponse<String> response =
        send(
            request("/mcp", token, impersonate)
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(call)))
                .build());
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(extractJsonFromResponse(response.body()));
  }

  private Set<String> attachedKnowledge(String token, Table table) throws Exception {
    HttpResponse<String> response = attachedKnowledgeResponse(token, table);
    assertEquals(200, response.statusCode(), response.body());
    JsonNode assets = OBJECT_MAPPER.readTree(response.body());
    Set<String> fqns = new TreeSet<>();
    assets.forEach(asset -> fqns.addAll(fqns(asset.path("items"))));
    return fqns;
  }

  private HttpResponse<String> attachedKnowledgeResponse(String token, Table table)
      throws Exception {
    String body =
        OBJECT_MAPPER.writeValueAsString(
            List.of(
                Map.of(
                    "fullyQualifiedName",
                    table.getFullyQualifiedName(),
                    "entityType",
                    Entity.TABLE)));
    return send(
        request(ATTACHED_KNOWLEDGE, token, null)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private static HttpRequest.Builder request(String path, String token, String impersonate) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + path))
            .header("Authorization", token)
            .timeout(Duration.ofSeconds(30));
    if (impersonate != null) {
      request.header(IMPERSONATE_HEADER, impersonate);
    }
    return request;
  }

  private static HttpResponse<String> send(HttpRequest request) throws Exception {
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private interface Check {
    void run() throws Exception;
  }

  /** Both metrics come back for any question, the one the owner may not view ranked first. */
  private void withFixedVectorIndex(Check check) throws Exception {
    SearchRepository repository = Entity.getSearchRepository();
    VectorIndexService vectors = mock(VectorIndexService.class);
    when(vectors.search(anyString(), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble()))
        .thenReturn(new VectorSearchResponse(1, List.of(hit(otherMetric), hit(ownedMetric))));
    SearchRepository withVectors = mock(SearchRepository.class, delegatesTo(repository));
    when(withVectors.getVectorIndexService()).thenReturn(vectors);
    when(withVectors.isVectorEmbeddingEnabled()).thenReturn(true);
    Entity.setSearchRepository(withVectors);
    try {
      check.run();
    } finally {
      Entity.setSearchRepository(repository);
    }
  }

  private static Map<String, Object> hit(Metric metric) {
    return Map.of(
        "id",
        metric.getId().toString(),
        "entityType",
        Entity.METRIC,
        "name",
        metric.getName(),
        "fullyQualifiedName",
        metric.getFullyQualifiedName(),
        "entityStatus",
        "Approved",
        "description",
        "Monthly revenue");
  }

  private DatabaseSchema schema() {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(namespace);
    namespace.trackRoot(Entity.DATABASE_SERVICE, service.getId());
    return DatabaseSchemaTestFactory.createSimple(namespace, service);
  }

  private Table table(DatabaseSchema schema, String name, List<EntityReference> owners) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(namespace.prefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withOwners(owners)
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  private Metric metric(String name, String parent, List<EntityReference> owners) {
    return namespace.trackRoot(
        Entity.METRIC,
        SdkClients.adminClient()
            .metrics()
            .create(
                new CreateMetric()
                    .withName(namespace.prefix(name))
                    .withDescription("Monthly revenue")
                    .withParent(parent)
                    .withOwners(owners)));
  }

  private static void applyTo(Metric metric, Table... tables) throws Exception {
    BulkAssets assets =
        new BulkAssets()
            .withAssets(
                Arrays.stream(tables)
                    .map(
                        table -> new EntityReference().withId(table.getId()).withType(Entity.TABLE))
                    .toList());
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/metrics/" + metric.getName() + "/assets/add",
            OBJECT_MAPPER.writeValueAsString(assets),
            RequestOptions.builder().build());
  }
}
