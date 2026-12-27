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
import java.net.http.HttpClient;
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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.GlossaryTerm;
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
// Serial: temporarily wraps the shared search repository with a fixed vector index.
@Tag(TestLane.SERIAL)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AIContextFindOwnershipIT extends McpTestBase {
  private static final String FIND = "/api/v1/ai/context/find";
  private static final String ATTACHED_KNOWLEDGE = "/api/v1/ai/context/attachedKnowledge";
  private static final String IMPERSONATE_HEADER = "X-Impersonate-User";
  private static final int UNAUTHORIZED = 401;
  private static final int FORBIDDEN = 403;
  private static final List<String> OWNED_TYPES =
      List.of(Entity.GLOSSARY_TERM, Entity.METRIC, Entity.PAGE, Entity.TABLE);

  private final TestNamespace namespace = new TestNamespace("AIContextFindOwnershipIT");

  private Table ownedTable;
  private Table otherTable;
  private Table ownedViaOtherTable;
  private Metric ownedMetric;
  private Metric otherMetric;
  private GlossaryTerm ownedTerm;
  private GlossaryTerm otherTerm;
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
    String glossary = glossary();
    ownedTerm = term(glossary, "owned_term", owners);
    otherTerm = term(glossary, "other_term", List.of());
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
            assertEquals(
                FORBIDDEN, attachedKnowledgeResponse(token, null, ownedTable).statusCode());
          }
        });
  }

  @Test
  void knowledgeReadsRequireAuthentication() throws Exception {
    assertEquals(UNAUTHORIZED, restFindResponse(null, null, 10).statusCode());
    assertEquals(UNAUTHORIZED, attachedKnowledgeResponse(null, null, ownedTable).statusCode());
    assertEquals(UNAUTHORIZED, mcpResponse(null, null, 10).statusCode());
  }

  @Test
  void anOwnerRuleCallerReadsTheKnowledgeAttachedToTheAssetsTheyOwn() throws Exception {
    for (Asker caller : ownerCallers()) {
      assertEquals(
          Set.of(ownedMetric.getFullyQualifiedName()),
          attachedKnowledge(caller.token(), caller.impersonate(), ownedTable));
      assertEquals(
          Set.of(), attachedKnowledge(caller.token(), caller.impersonate(), ownedViaOtherTable));
    }
    assertEquals(
        Set.of(otherMetric.getFullyQualifiedName()),
        attachedKnowledge(authToken, null, ownedViaOtherTable));
  }

  @Test
  void anOwnerRuleCallerFindsOnlyTheGlossaryTermsTheyOwn() throws Exception {
    withFixedVectorIndex(
        List.of(hit(otherTerm, Entity.GLOSSARY_TERM), hit(ownedTerm, Entity.GLOSSARY_TERM)),
        () -> {
          for (Asker caller : ownerCallers()) {
            assertEquals(
                Set.of(ownedTerm.getFullyQualifiedName()),
                itemFqns(restFind(caller.token(), caller.impersonate(), 10)));
            assertEquals(
                Set.of(ownedTerm.getFullyQualifiedName()),
                itemFqns(mcpFind(caller.token(), caller.impersonate(), 10)));
          }
          assertEquals(
              Set.of(ownedTerm.getFullyQualifiedName(), otherTerm.getFullyQualifiedName()),
              itemFqns(restFind(authToken, null, 10)));
        });
  }

  /**
   * A deny whose condition reads only the caller is left to the items, as the entry check cannot
   * tell it from one that reads the item: the caller gets an empty answer rather than a 403.
   */
  @Test
  void aCallerDeniedByACallerOnlyConditionFindsNothing() throws Exception {
    withFixedVectorIndex(
        () -> {
          JsonNode rest = restFind(callers.teamDeniedUserToken(), null, 10);
          assertEquals(Set.of(), itemFqns(rest), rest::toString);
          assertEquals(Set.of(), candidateFqns(rest), rest::toString);
          assertEquals(Set.of(), itemFqns(mcpFind(callers.teamDeniedUserToken(), null, 10)));
        });
  }

  @Test
  void aFalseCallerOnlyAllowLeavesResultsToViewBasic() throws Exception {
    String teamName =
        namespace
            .trackRoot(
                Entity.TEAM,
                SdkClients.adminClient()
                    .teams()
                    .create(
                        new CreateTeam()
                            .withName(namespace.prefix("other_team"))
                            .withTeamType(CreateTeam.TeamType.GROUP)))
            .getFullyQualifiedName();
    String conditionalOnly =
        OwnershipRuleCallers.callerWithFalseTeamAllow(namespace, teamName, OWNED_TYPES, false);
    String alsoViewBasic =
        OwnershipRuleCallers.callerWithFalseTeamAllow(namespace, teamName, OWNED_TYPES, true);
    withFixedVectorIndex(
        () -> {
          assertEquals(Set.of(), itemFqns(restFind(conditionalOnly, null, 10)));
          assertEquals(Set.of(), itemFqns(mcpFind(conditionalOnly, null, 10)));
          assertEquals(Set.of(), attachedKnowledge(conditionalOnly, null, ownedTable));
          assertEverything(restFind(alsoViewBasic, null, 10));
          assertEverything(mcpFind(alsoViewBasic, null, 10));
          assertEquals(
              Set.of(ownedMetric.getFullyQualifiedName()),
              attachedKnowledge(alsoViewBasic, null, ownedTable));
        });
  }

  /** A caller's token and the user it impersonates, if any. */
  private record Asker(String token, String impersonate) {}

  private List<Asker> ownerCallers() {
    return List.of(
        new Asker(callers.ownerBotToken(), null),
        new Asker(callers.ownerUserToken(), null),
        new Asker(callers.impersonatorToken(), callers.ownerUserName()));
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
    HttpResponse<String> response = mcpResponse(token, impersonate, size);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(extractJsonFromResponse(response.body()));
  }

  private HttpResponse<String> mcpResponse(String token, String impersonate, int size)
      throws Exception {
    Map<String, Object> call =
        McpTestUtils.createToolCallRequest(
            "find_context", Map.of("query", "monthly revenue", "format", "json", "size", size));
    return send(
        request("/mcp", token, impersonate)
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(call)))
            .build());
  }

  private Set<String> attachedKnowledge(String token, String impersonate, Table table)
      throws Exception {
    HttpResponse<String> response = attachedKnowledgeResponse(token, impersonate, table);
    assertEquals(200, response.statusCode(), response.body());
    JsonNode assets = OBJECT_MAPPER.readTree(response.body());
    Set<String> fqns = new TreeSet<>();
    assets.forEach(asset -> fqns.addAll(fqns(asset.path("items"))));
    return fqns;
  }

  private HttpResponse<String> attachedKnowledgeResponse(
      String token, String impersonate, Table table) throws Exception {
    String body =
        OBJECT_MAPPER.writeValueAsString(
            List.of(
                Map.of(
                    "fullyQualifiedName",
                    table.getFullyQualifiedName(),
                    "entityType",
                    Entity.TABLE)));
    return send(
        request(ATTACHED_KNOWLEDGE, token, impersonate)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private static HttpRequest.Builder request(String path, String token, String impersonate) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + path))
            .timeout(Duration.ofSeconds(30));
    if (token != null) {
      request.header("Authorization", token);
    }
    if (impersonate != null) {
      request.header(IMPERSONATE_HEADER, impersonate);
    }
    return request;
  }

  // The server can answer 401 before it reads the body and then drops the connection unannounced,
  // so
  // a request without a token does not leave a connection for the next one to reuse.
  private static HttpResponse<String> send(HttpRequest request) throws Exception {
    HttpResponse<String> response;
    if (request.headers().firstValue("Authorization").isPresent()) {
      response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    } else {
      try (HttpClient client = HttpClient.newHttpClient()) {
        response = client.send(request, HttpResponse.BodyHandlers.ofString());
      }
    }
    return response;
  }

  private interface Check {
    void run() throws Exception;
  }

  /** Both metrics come back for any question, the one the owner may not view ranked first. */
  private void withFixedVectorIndex(Check check) throws Exception {
    withFixedVectorIndex(
        List.of(hit(otherMetric, Entity.METRIC), hit(ownedMetric, Entity.METRIC)), check);
  }

  private void withFixedVectorIndex(List<Map<String, Object>> hits, Check check) throws Exception {
    SearchRepository repository = Entity.getSearchRepository();
    VectorIndexService vectors = mock(VectorIndexService.class);
    when(vectors.search(anyString(), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble()))
        .thenReturn(new VectorSearchResponse(1, hits));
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

  private static Map<String, Object> hit(EntityInterface entity, String entityType) {
    return Map.of(
        "id",
        entity.getId().toString(),
        "entityType",
        entityType,
        "name",
        entity.getName(),
        "fullyQualifiedName",
        entity.getFullyQualifiedName(),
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

  private String glossary() {
    return namespace
        .trackRoot(
            Entity.GLOSSARY,
            SdkClients.adminClient()
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(namespace.prefix("glossary"))
                        .withDescription("Ownership rule test glossary")))
        .getFullyQualifiedName();
  }

  private GlossaryTerm term(String glossary, String name, List<EntityReference> owners) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(namespace.prefix(name))
                .withGlossary(glossary)
                .withDescription("Monthly revenue")
                .withOwners(owners));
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
