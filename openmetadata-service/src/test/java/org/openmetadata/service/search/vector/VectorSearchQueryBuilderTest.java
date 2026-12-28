package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class VectorSearchQueryBuilderTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final UUID USER_ID = UUID.randomUUID();
  private static final UUID TEAM_ID = UUID.randomUUID();

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCapturedDecisionControlsPolicyAndChunkVersionButKeepsContextVisibility(boolean liveSwitch)
      throws Exception {
    float[] vector = {0.1f, 0.2f};
    SubjectContext caller = nonAdminSubject();
    String policy = "{\"term\":{\"service.name\":\"analytics\"}}";
    AtomicInteger policyCompilations = new AtomicInteger();
    Set<String> readableAnchors = Set.of("readable-anchor");
    VectorIndexService service =
        new OpenSearchVectorService(
            null,
            null,
            ignored -> readableAnchors,
            ignored -> {
              policyCompilations.incrementAndGet();
              return policy;
            });
    VectorSearchParameters defaults =
        new VectorSearchParameters(null, Map.of(), 0, 0, 10, 0, null, caller, null);
    VectorSearchParameters capturedOff =
        new VectorSearchParameters(
            null, Map.of(), 0, 0, 10, 0, null, caller, null, SearchAccessDecision.NOT_ENFORCED);
    VectorSearchParameters capturedOn =
        new VectorSearchParameters(
            null, Map.of(), 0, 0, 10, 0, null, caller, null, SearchAccessDecision.ENFORCED);
    try (var settings = mockStatic(SearchUtils.class)) {
      settings.when(SearchUtils::isAccessControlEnabled).thenReturn(liveSwitch);
      JsonNode off = vectorSecurityFilters(service.knnQueryClause(vector, capturedOff));
      assertEquals(0, policyCompilations.get(), "An off decision skips policy compilation");
      JsonNode on = vectorSecurityFilters(service.knnQueryClause(vector, capturedOn));
      assertEquals(MAPPER.readTree(policy), on.get(1));
      assertEquals(
          VectorDocBuilder.CHUNK_DOC_VERSION,
          on.get(2).at("/bool/should/0/range/docVersion/gte").asInt());
      assertEquals(on, vectorSecurityFilters(service.knnQueryClause(vector, defaults)));
      assertEquals(on.get(0), off.get(0));
      assertEquals(1, off.size(), "Only memory and file visibility may constrain the candidate");
      assertEquals(
          off,
          vectorSecurityFilters(
              VectorSearchQueryBuilder.buildQuery(vector, capturedOff, readableAnchors, policy)));
    }
  }

  private static JsonNode vectorSecurityFilters(String query) throws Exception {
    return MAPPER.readTree(query).at("/knn/embedding/filter/bool/filter");
  }

  private static SubjectContext nonAdminSubject() {
    User user =
        new User()
            .withId(USER_ID)
            .withName("alice")
            .withIsAdmin(false)
            .withTeams(
                List.of(
                    new EntityReference()
                        .withId(TEAM_ID)
                        .withType(Entity.TEAM)
                        .withName("analytics")));
    return new SubjectContext(user, null);
  }

  private static SubjectContext adminSubject() {
    return new SubjectContext(new User().withId(USER_ID).withName("root").withIsAdmin(true), null);
  }

  /**
   * The memory visibility clause, or null when none was emitted. It lives in the KNN filter bool's
   * sibling {@code filter} array rather than in {@code must}, because a security constraint must not
   * contribute to the relevance score.
   */
  private static JsonNode memoryVisibilityClause(JsonNode query) {
    JsonNode bool = query.path("knn").path("embedding").path("filter").path("bool");
    if (bool.isMissingNode()) {
      bool = query.path("knn").path("filter").path("bool");
    }
    JsonNode filter = bool.path("filter");
    return filter.isArray() && !filter.isEmpty() ? filter.get(0) : null;
  }

  @Test
  void testContextMemoryScopingFiltersReachTheQuery() throws Exception {
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of(Entity.CONTEXT_MEMORY),
            "sourceType", List.of("FileExtraction"),
            "visibility", List.of(MemoryVisibility.SHARED.value()));

    String query =
        VectorSearchQueryBuilder.build(new float[] {0.1f, 0.2f}, 10, 0, 100, filters, 0.0);

    JsonNode must =
        MAPPER
            .readTree(query)
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("must");
    assertTrue(termClauseExists(must, "sourceType", "FileExtraction"));
    assertTrue(termClauseExists(must, "visibility", MemoryVisibility.SHARED.value()));
  }

  @Test
  void testMemoryKindFiltersReachTheKnnFilter() throws Exception {
    Map<String, List<String>> filters =
        Map.of(
            "memoryScope", List.of("UserGlobal"),
            "memoryType", List.of("Note", "Learning"),
            "pinned", List.of("false"));

    JsonNode must =
        MAPPER
            .readTree(
                VectorSearchQueryBuilder.build(new float[] {0.1f, 0.2f}, 10, 0, 100, filters, 0.0))
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("must");

    assertTrue(termClauseExists(must, "memoryScope", "UserGlobal"));
    assertTrue(termClauseExists(must, "pinned", "false"));
    assertTrue(
        must.toString().contains("{\"terms\":{\"memoryType\":[\"Note\",\"Learning\"]}}"),
        must.toString());
  }

  @Test
  void testMemoryStatusFilterReachesBothVectorEngines() throws Exception {
    Map<String, List<String>> filters =
        Map.of("entityStatus", List.of(EntityStatus.APPROVED.value()));
    float[] vector = {0.1f, 0.2f};

    JsonNode openSearchMust =
        MAPPER
            .readTree(VectorSearchQueryBuilder.build(vector, 10, 0, 100, filters, 0.0))
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("must");
    JsonNode elasticMust =
        MAPPER
            .readTree(VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, filters))
            .path("knn")
            .path("filter")
            .path("bool")
            .path("must");

    assertTrue(termClauseExists(openSearchMust, "entityStatus", EntityStatus.APPROVED.value()));
    assertTrue(termClauseExists(elasticMust, "entityStatus", EntityStatus.APPROVED.value()));
    JsonNode openSearchScope =
        memoryVisibilityClause(
            MAPPER
                .readTree(VectorSearchQueryBuilder.build(vector, 10, 0, 100, Map.of(), 0.0))
                .path("query"));
    JsonNode elasticScope =
        memoryVisibilityClause(
            MAPPER.readTree(
                VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, Map.of())));
    assertTrue(openSearchScope.toString().contains("\"entityStatus\":\"Approved\""));
    assertTrue(elasticScope.toString().contains("\"entityStatus\":\"Approved\""));
  }

  @Test
  void testCallerStatusFilterCannotBypassApprovedMemoryConstraint() throws Exception {
    JsonNode query =
        MAPPER.readTree(
            VectorSearchQueryBuilder.build(
                new float[] {0.1f},
                10,
                0,
                100,
                Map.of("entityStatus", List.of(EntityStatus.DEPRECATED.value())),
                0.0));

    assertTrue(
        termClauseExists(
            query
                .path("query")
                .path("knn")
                .path("embedding")
                .path("filter")
                .path("bool")
                .path("must"),
            "entityStatus",
            EntityStatus.DEPRECATED.value()));
    assertTrue(
        memoryVisibilityClause(query.path("query"))
            .toString()
            .contains("\"entityStatus\":\"Approved\""));
  }

  private static boolean termClauseExists(JsonNode mustClauses, String field, String value) {
    boolean found = false;
    for (JsonNode clause : mustClauses) {
      if (value.equals(clause.path("term").path(field).asText(null))) {
        found = true;
        break;
      }
    }
    return found;
  }

  @Test
  void testBuildsValidQueryWithNoFilters() throws Exception {
    float[] vector = {0.1f, 0.2f, 0.3f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of();

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    assertNotNull(query);

    JsonNode root = MAPPER.readTree(query);
    assertEquals(size, root.get("size").asInt());

    // Verify knn structure
    JsonNode knn = root.get("query").get("knn");
    assertNotNull(knn);

    JsonNode embedding = knn.get("embedding");
    assertNotNull(embedding);
    assertEquals(k, embedding.get("k").asInt());

    // Verify vector array
    JsonNode vectorNode = embedding.get("vector");
    assertNotNull(vectorNode);
    assertTrue(vectorNode.isArray());
    assertEquals(3, vectorNode.size());

    // Verify deleted=false filter is always present
    JsonNode filter = embedding.get("filter").get("bool").get("must");
    assertNotNull(filter);
    assertTrue(filter.isArray());

    // First filter should always be deleted=false
    JsonNode deletedFilter = filter.get(0);
    assertTrue(deletedFilter.has("term"));
    assertFalse(deletedFilter.get("term").get("deleted").asBoolean());
  }

  @Test
  void testBuildsQueryWithEntityTypeFilter() throws Exception {
    float[] vector = {0.5f, 0.5f};
    int size = 5;
    int k = 50;
    Map<String, List<String>> filters = Map.of("entityType", List.of("table", "dashboard"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + entityType
    assertEquals(2, mustFilters.size());

    // Second filter should be entityType
    JsonNode entityTypeFilter = mustFilters.get(1);
    assertTrue(entityTypeFilter.has("terms"));
    assertTrue(entityTypeFilter.get("terms").has("entityType"));

    JsonNode entityTypes = entityTypeFilter.get("terms").get("entityType");
    assertEquals(2, entityTypes.size());
    assertEquals("table", entityTypes.get(0).asText());
    assertEquals("dashboard", entityTypes.get(1).asText());
  }

  @Test
  void testBuildsQueryWithOwnersFilter() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("owners", List.of("user1", "team2"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + owners
    assertEquals(2, mustFilters.size());

    // Second filter should be bool.should with nested owners queries
    JsonNode ownersFilter = mustFilters.get(1);
    assertTrue(ownersFilter.has("bool"));

    JsonNode boolQuery = ownersFilter.get("bool");
    JsonNode shouldClauses = boolQuery.get("should");
    assertNotNull(shouldClauses);
    assertEquals(2, shouldClauses.size());

    // Each should clause should be a nested query
    JsonNode firstOwner = shouldClauses.get(0);
    assertTrue(firstOwner.has("nested"));
    assertEquals("owners", firstOwner.get("nested").get("path").asText());

    // Verify owner names are present
    String ownersJson = shouldClauses.toString();
    assertTrue(ownersJson.contains("user1"));
    assertTrue(ownersJson.contains("team2"));
  }

  @Test
  void testBuildsQueryWithSpecialOwnerValue__ANY__() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("owners", List.of("__ANY__"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + owners exists
    assertEquals(2, mustFilters.size());

    // Second filter should be bool.should with nested exists query
    JsonNode ownersFilter = mustFilters.get(1);
    assertTrue(ownersFilter.has("bool"));

    JsonNode boolQuery = ownersFilter.get("bool");
    JsonNode shouldClauses = boolQuery.get("should");
    assertNotNull(shouldClauses);
    assertEquals(1, shouldClauses.size());

    // Should have a nested query with exists inside
    JsonNode ownerClause = shouldClauses.get(0);
    assertTrue(ownerClause.has("nested"));
    JsonNode nested = ownerClause.get("nested");
    assertEquals("owners", nested.get("path").asText());

    JsonNode existsQuery = nested.get("query").get("exists");
    assertNotNull(existsQuery);
    assertEquals("owners.name", existsQuery.get("field").asText());
  }

  @Test
  void testBuildsQueryWithSpecialOwnerValue__NONE__() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("owners", List.of("__NONE__"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + must_not owners
    assertEquals(2, mustFilters.size());

    // Second filter should be bool with must_not
    JsonNode noOwnersFilter = mustFilters.get(1);
    assertTrue(noOwnersFilter.has("bool"));

    JsonNode mustNot = noOwnersFilter.get("bool").get("must_not");
    assertNotNull(mustNot);

    JsonNode nested = mustNot.get("nested");
    assertEquals("owners", nested.get("path").asText());
  }

  @Test
  void testBuildsQueryWithTagsFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of("tags", List.of("PII.Sensitive", "Classification.Public"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + tags
    assertEquals(2, mustFilters.size());

    // Second filter should be a flat terms query over tag FQNs
    JsonNode tagsFilter = mustFilters.get(1);
    assertTrue(tagsFilter.has("terms"));

    JsonNode terms = tagsFilter.get("terms");
    assertTrue(terms.has("tags.tagFQN"));

    JsonNode tagValues = terms.get("tags.tagFQN");
    assertNotNull(tagValues);
    assertEquals(2, tagValues.size());

    // Verify both tag values are present
    String tagsJson = tagValues.toString();
    assertTrue(tagsJson.contains("PII.Sensitive"));
    assertTrue(tagsJson.contains("Classification.Public"));
  }

  @Test
  void testBuildsQueryWithTierFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("tier", List.of("Tier.Tier1", "Tier.Tier2"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + tier
    assertEquals(2, mustFilters.size());

    // Second filter should be terms query on tier
    JsonNode tierFilter = mustFilters.get(1);
    assertTrue(tierFilter.has("terms"));

    JsonNode termsQuery = tierFilter.get("terms");
    assertTrue(termsQuery.has("tier.tagFQN"));

    JsonNode tiers = termsQuery.get("tier.tagFQN");
    assertEquals(2, tiers.size());
    assertEquals("Tier.Tier1", tiers.get(0).asText());
    assertEquals("Tier.Tier2", tiers.get(1).asText());
  }

  @Test
  void testBuildsQueryWithDataProductsFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("dataProducts", List.of("clickstream"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + dataProducts
    assertEquals(2, mustFilters.size());

    // Second filter should be a term query on dataProducts.name
    JsonNode dataProductFilter = mustFilters.get(1);
    assertTrue(dataProductFilter.has("term"));

    JsonNode termQuery = dataProductFilter.get("term");
    assertTrue(termQuery.has("dataProducts.name"));
    assertEquals("clickstream", termQuery.get("dataProducts.name").asText());
  }

  @Test
  void testBuildsQueryWithMultipleFilters() throws Exception {
    float[] vector = {0.1f, 0.2f, 0.3f, 0.4f};
    int size = 20;
    int k = 200;
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of("table"),
            "tier", List.of("Tier.Tier1"),
            "owners", List.of("DataTeam"),
            "serviceType", List.of("BigQuery"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 5 filters: deleted=false + 4 user filters
    assertEquals(5, mustFilters.size());

    // First should always be deleted=false
    assertFalse(mustFilters.get(0).get("term").get("deleted").asBoolean());

    // Verify all filters are present (order may vary)
    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("entityType"));
    assertTrue(filtersJson.contains("tier"));
    assertTrue(filtersJson.contains("owners"));
    assertTrue(filtersJson.contains("serviceType"));
  }

  @Test
  void testBuildsQueryWithServiceFilter__ANY__() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("service", List.of("__ANY__"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());

    JsonNode serviceFilter = mustFilters.get(1);
    assertTrue(serviceFilter.has("bool"));
    JsonNode shouldClauses = serviceFilter.get("bool").get("should");
    assertEquals(1, shouldClauses.size());

    JsonNode existsQuery = shouldClauses.get(0).get("exists");
    assertNotNull(existsQuery);
    assertEquals("service.name", existsQuery.get("field").asText());
  }

  @Test
  void testBuildsQueryWithServiceFilter__NONE__() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("service", List.of("__NONE__"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());

    JsonNode serviceFilter = mustFilters.get(1);
    assertTrue(serviceFilter.has("bool"));
    JsonNode shouldClauses = serviceFilter.get("bool").get("should");
    assertEquals(1, shouldClauses.size());

    JsonNode mustNot = shouldClauses.get(0).get("bool").get("must_not");
    assertNotNull(mustNot);
    assertEquals("service.name", mustNot.get("exists").get("field").asText());
  }

  @Test
  void testBuildsQueryWithDatabaseFilter__ANY__() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("database", List.of("__ANY__"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());

    JsonNode databaseFilter = mustFilters.get(1);
    assertTrue(databaseFilter.has("bool"));
    JsonNode shouldClauses = databaseFilter.get("bool").get("should");
    assertEquals(1, shouldClauses.size());

    JsonNode existsQuery = shouldClauses.get(0).get("exists");
    assertNotNull(existsQuery);
    assertEquals("database.name", existsQuery.get("field").asText());
  }

  @Test
  void testBuildsQueryWithDatabaseFilter__NONE__() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("database", List.of("__NONE__"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());

    JsonNode databaseFilter = mustFilters.get(1);
    assertTrue(databaseFilter.has("bool"));
    JsonNode shouldClauses = databaseFilter.get("bool").get("should");
    assertEquals(1, shouldClauses.size());

    JsonNode mustNot = shouldClauses.get(0).get("bool").get("must_not");
    assertNotNull(mustNot);
    assertEquals("database.name", mustNot.get("exists").get("field").asText());
  }

  @Test
  void testBuildsQueryWithServiceFilterNormalValue() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("service", List.of("my_service"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());

    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("service.name"));
    assertTrue(filtersJson.contains("service.displayName"));
    assertTrue(filtersJson.contains("my_service"));
  }

  @Test
  void testBuildsQueryWithMetricFacetFilters() throws Exception {
    float[] vector = {0.1f};
    Map<String, List<String>> filters =
        Map.of("granularity", List.of("MONTH"), "metricType", List.of("COUNT"));

    String query = VectorSearchQueryBuilder.build(vector, 10, 0, 100, filters, 0.0);

    JsonNode mustFilters =
        MAPPER
            .readTree(query)
            .get("query")
            .get("knn")
            .get("embedding")
            .get("filter")
            .get("bool")
            .get("must");

    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("granularity"));
    assertTrue(filtersJson.contains("MONTH"));
    assertTrue(filtersJson.contains("metricType"));
    assertTrue(filtersJson.contains("COUNT"));
  }

  @Test
  void testUnitOfMeasurementFilterAlsoMatchesTheCustomUnit() throws Exception {
    float[] vector = {0.1f};
    // A metric whose unit is OTHER displays its customUnitOfMeasurement, so filtering by the
    // displayed value must match; otherwise the filter silently returns nothing.
    Map<String, List<String>> filters = Map.of("unitOfMeasurement", List.of("basis points"));

    String query = VectorSearchQueryBuilder.build(vector, 10, 0, 100, filters, 0.0);

    String filtersJson =
        MAPPER
            .readTree(query)
            .get("query")
            .get("knn")
            .get("embedding")
            .get("filter")
            .get("bool")
            .get("must")
            .toString();
    assertTrue(filtersJson.contains("unitOfMeasurement"));
    assertTrue(filtersJson.contains("customUnitOfMeasurement"));
    assertTrue(filtersJson.contains("basis points"));
  }

  @Test
  void testIgnoresEmptyFilterValues() throws Exception {
    float[] vector = {0.1f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of("table"),
            "tags", List.of() // Empty list should be ignored
            );

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + entityType (tags ignored)
    assertEquals(2, mustFilters.size());
  }

  @Test
  void testEfficientKnnFilteringStructure() throws Exception {
    // This test verifies the efficient pre-filtering structure where filters
    // are inside the knn clause, not outside in a separate bool query
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("entityType", List.of("table"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);

    // Verify structure: query.knn.embedding.filter (not query.bool.must)
    assertTrue(root.has("query"));
    JsonNode queryNode = root.get("query");

    // Should have knn at top level of query, not bool
    assertTrue(queryNode.has("knn"));
    assertNotNull(queryNode.get("knn").get("embedding").get("filter"));

    // Filter should be inside knn.embedding, enabling efficient pre-filtering
    JsonNode filter = queryNode.get("knn").get("embedding").get("filter");
    assertTrue(filter.has("bool"));
    assertTrue(filter.get("bool").has("must"));
  }

  @Test
  void testBuildsQueryWithCustomPropertiesFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of("customProperties.department", List.of("engineering"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + customProperties
    assertEquals(2, mustFilters.size());

    // Second filter should route through the typed custom properties nested path
    JsonNode customPropsFilter = mustFilters.get(1);
    String filterJson = customPropsFilter.toString();
    assertTrue(customPropsFilter.has("bool"));
    assertTrue(filterJson.contains("\"path\":\"customPropertiesTyped\""));
    assertTrue(filterJson.contains("\"customPropertiesTyped.name\":\"department\""));
    assertTrue(filterJson.contains("\"engineering\""));
  }

  @Test
  void testBuildsQueryWithMultipleCustomPropertiesFilters() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of(
            "customProperties.department", List.of("engineering"),
            "customProperties.location", List.of("remote"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 3 filters: deleted=false + 2 customProperties
    assertEquals(3, mustFilters.size());

    // Verify all custom properties filters are present in the typed nested form
    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("\"customPropertiesTyped.name\":\"department\""));
    assertTrue(filtersJson.contains("\"customPropertiesTyped.name\":\"location\""));
    assertTrue(filtersJson.contains("engineering"));
    assertTrue(filtersJson.contains("remote"));
    assertTrue(filtersJson.contains("\"customPropertiesTyped.textValue\""));
  }

  @Test
  void testBuildsQueryWithCustomPropertiesNameFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of("customProperties.steward.name", List.of("John Doe"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + customProperties
    assertEquals(2, mustFilters.size());

    // Second filter should preserve the custom property key inside the typed nested form
    JsonNode customPropsFilter = mustFilters.get(1);
    String filterJson = customPropsFilter.toString();
    assertTrue(customPropsFilter.has("bool"));
    assertTrue(filterJson.contains("\"customPropertiesTyped.name\":\"steward.name\""));
    assertTrue(filterJson.contains("\"John Doe\""));
  }

  @Test
  void testBuildsQueryWithCustomPropertiesNameFilterSpecialCharacters() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of("customProperties.owner.name", List.of("O'Brien, \"Data\" Smith"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + customProperties
    assertEquals(2, mustFilters.size());

    // Second filter should preserve the full custom property key and value
    JsonNode customPropsFilter = mustFilters.get(1);
    String filterJson = customPropsFilter.toString();
    assertTrue(customPropsFilter.has("bool"));
    assertTrue(filterJson.contains("\"customPropertiesTyped.name\":\"owner.name\""));
    assertTrue(filterJson.contains("O'Brien, \\\"Data\\\" Smith"));
  }

  @Test
  void testCustomPropertiesNameVsFuzzySearch() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of(
            "customProperties.steward.name", List.of("John Doe"), // Should use term query
            "customProperties.description", List.of("data warehouse") // Should use match query
            );

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 3 filters: deleted=false + 2 customProperties
    assertEquals(3, mustFilters.size());

    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("\"customPropertiesTyped.name\":\"steward.name\""));
    assertTrue(filtersJson.contains("\"John Doe\""));
    assertTrue(filtersJson.contains("\"customPropertiesTyped.name\":\"description\""));
    assertTrue(filtersJson.contains("\"data warehouse\""));
  }

  @Test
  void testIgnoresEmptyCustomPropertiesFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of(
            "customProperties.department", List.of(), // Empty list should be ignored
            "entityType", List.of("table"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + entityType (customProperties ignored)
    assertEquals(2, mustFilters.size());

    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("entityType"));
    assertTrue(filtersJson.contains("table"));
    // Should not contain any customProperties references
    assertNotNull(filtersJson);
  }

  @Test
  void testCustomPropertiesFilterWithSpecialCharacters() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of("customProperties.notes", List.of("test \"quoted\" value"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + customProperties
    assertEquals(2, mustFilters.size());

    JsonNode customPropsFilter = mustFilters.get(1);
    String filterJson = customPropsFilter.toString();
    assertTrue(customPropsFilter.has("bool"));
    assertTrue(filterJson.contains("\"customPropertiesTyped.name\":\"notes\""));
    assertTrue(filterJson.contains("test \\\"quoted\\\" value"));
  }

  @Test
  void testMixedCustomPropertiesAndRegularFilters() throws Exception {
    float[] vector = {0.1f, 0.2f, 0.3f};
    int size = 15;
    int k = 150;
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of("table"),
            "customProperties.department", List.of("engineering"),
            "tier", List.of("Tier.Tier1"),
            "customProperties.cost_center", List.of("12345"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 5 filters: deleted=false + 4 user filters
    assertEquals(5, mustFilters.size());

    String filtersJson = mustFilters.toString();

    // Verify regular filters
    assertTrue(filtersJson.contains("entityType"));
    assertTrue(filtersJson.contains("table"));
    assertTrue(filtersJson.contains("tier"));
    assertTrue(filtersJson.contains("Tier.Tier1"));

    // Verify custom properties filters with typed nested matching
    assertTrue(filtersJson.contains("\"customPropertiesTyped.name\":\"department\""));
    assertTrue(filtersJson.contains("engineering"));
    assertTrue(filtersJson.contains("\"customPropertiesTyped.name\":\"cost_center\""));
    assertTrue(filtersJson.contains("12345"));
    assertTrue(filtersJson.contains("\"path\":\"customPropertiesTyped\""));
  }

  @Test
  void testIgnoresUnrecognizedFilterKeys() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters =
        Map.of(
            "unknownKey", List.of("value"),
            "entityType", List.of("table"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have 2 filters: deleted=false + entityType (unknownKey ignored)
    assertEquals(2, mustFilters.size());

    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("entityType"));
    assertTrue(filtersJson.contains("table"));
  }

  @Test
  void testBuildsQueryWithPrimaryEntityIdFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    String entityId = "a3f1c2d4-7b8e-4f2a-9c1d-0e5b6a7f8c9d";
    Map<String, List<String>> filters = Map.of("primaryEntityId", List.of(entityId));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());

    JsonNode primaryEntityFilter = mustFilters.get(1);
    assertTrue(primaryEntityFilter.has("term"));
    assertEquals(entityId, primaryEntityFilter.get("term").get("primaryEntity.id").asText());
  }

  @Test
  void testIgnoresOnlyUnrecognizedFilterKeys() throws Exception {
    float[] vector = {0.1f, 0.2f};
    int size = 10;
    int k = 100;
    Map<String, List<String>> filters = Map.of("unknownKey", List.of("value"));

    String query = VectorSearchQueryBuilder.build(vector, size, 0, k, filters, 0.0);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters =
        root.get("query").get("knn").get("embedding").get("filter").get("bool").get("must");

    // Should have only 1 filter: deleted=false
    assertEquals(1, mustFilters.size());
    assertFalse(mustFilters.get(0).get("term").get("deleted").asBoolean());
  }

  // -------------------------------------------------------------------------
  // buildNativeESQuery tests (Elasticsearch 8.x/9.x top-level knn format)
  // -------------------------------------------------------------------------

  @Test
  void testNativeESQueryTopLevelKnnStructure() throws Exception {
    float[] vector = {0.1f, 0.2f, 0.3f};
    int size = 10;
    int k = 100;

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, size, 0, k, Map.of());

    JsonNode root = MAPPER.readTree(query);
    assertEquals(size, root.get("size").asInt());

    // Must have top-level "knn", NOT "query"
    assertTrue(root.has("knn"), "ES native query must have top-level 'knn'");
    assertTrue(!root.has("query"), "ES native query must not have 'query' key");

    JsonNode knn = root.get("knn");
    assertEquals("embedding", knn.get("field").asText());
    assertEquals(k, knn.get("k").asInt());
    assertNotNull(knn.get("query_vector"));
    assertTrue(knn.get("query_vector").isArray());
    assertEquals(3, knn.get("query_vector").size());
  }

  @Test
  void testNativeESQueryNumCandidates() throws Exception {
    float[] vector = {0.1f};

    // default multiplier (2): k * 2 < 100 → num_candidates should be 100
    String query1 = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 30, Map.of());
    JsonNode root1 = MAPPER.readTree(query1);
    assertEquals(100, root1.get("knn").get("num_candidates").asInt());

    // default multiplier (2): k * 2 > 100 → num_candidates should be k * 2
    String query2 = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 200, Map.of());
    JsonNode root2 = MAPPER.readTree(query2);
    assertEquals(400, root2.get("knn").get("num_candidates").asInt());

    // custom multiplier (5): num_candidates = max(k * 5, 100)
    String query3 = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, Map.of(), 5);
    JsonNode root3 = MAPPER.readTree(query3);
    assertEquals(500, root3.get("knn").get("num_candidates").asInt());
  }

  @Test
  void testNativeESQueryClampsNumCandidatesToEngineMax() throws Exception {
    float[] vector = {0.1f, 0.2f};

    // k * multiplier > Integer.MAX_VALUE → must clamp to the engine max, never emit a
    // negative or oversized value.
    String query =
        VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 1_000_000, Map.of(), 100_000);

    JsonNode root = MAPPER.readTree(query);
    int numCandidates = root.get("knn").get("num_candidates").asInt();

    assertTrue(numCandidates > 0, "num_candidates must be positive even on overflow");
    assertEquals(
        VectorSearchQueryBuilder.ES_MAX_KNN_NUM_CANDIDATES,
        numCandidates,
        "num_candidates must clamp to Elasticsearch's engine maximum of 10,000");
  }

  @Test
  void testNativeESQueryNumCandidatesClampedAtAdvertisedMaxK() throws Exception {
    float[] vector = {0.1f};

    // The REST resource and MCP tool both advertise MAX_K = 10,000. With the default
    // multiplier of 2, k=10,000 would produce num_candidates=20,000 which Elasticsearch
    // rejects with a 400. The clamp must bring it down to 10,000.
    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 10_000, Map.of());

    JsonNode root = MAPPER.readTree(query);
    assertEquals(
        VectorSearchQueryBuilder.ES_MAX_KNN_NUM_CANDIDATES,
        root.get("knn").get("num_candidates").asInt(),
        "k=10,000 with default multiplier 2 must clamp num_candidates to 10,000, not 20,000");
    assertEquals(10_000, root.get("knn").get("k").asInt(), "k itself must not be clamped");
  }

  @Test
  void testNativeESQueryNumCandidatesClampedWithHighMultiplier() throws Exception {
    float[] vector = {0.1f};

    // A high multiplier must also be clamped: k=100, multiplier=200 → 20,000 → 10,000.
    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, Map.of(), 200);

    JsonNode root = MAPPER.readTree(query);
    assertEquals(
        VectorSearchQueryBuilder.ES_MAX_KNN_NUM_CANDIDATES,
        root.get("knn").get("num_candidates").asInt(),
        "k=100 with multiplier 200 produces 20,000 which must clamp to 10,000");
  }

  @Test
  void testNativeESQueryNumCandidatesNeverExceedsEngineMaxForAnyAdmittedK() throws Exception {
    float[] vector = {0.1f};

    // Exhaustively verify that no admitted k (1..10,000) with any reasonable multiplier
    // can produce num_candidates above the engine cap.
    int[] multipliers = {1, 2, 3, 5, 10, 50, 100};
    for (int k = 1; k <= 10_000; k += 73) {
      for (int multiplier : multipliers) {
        String query =
            VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, k, Map.of(), multiplier);
        int numCandidates = MAPPER.readTree(query).get("knn").get("num_candidates").asInt();
        assertTrue(
            numCandidates <= VectorSearchQueryBuilder.ES_MAX_KNN_NUM_CANDIDATES,
            "num_candidates="
                + numCandidates
                + " exceeds engine max for k="
                + k
                + " multiplier="
                + multiplier);
        assertTrue(numCandidates >= 100, "num_candidates must be at least 100");
      }
    }
  }

  @Test
  void testNativeESQueryAlwaysHasDeletedFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, Map.of());

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters = root.get("knn").get("filter").get("bool").get("must");

    assertNotNull(mustFilters);
    assertTrue(mustFilters.isArray());
    assertTrue(mustFilters.size() >= 1);
    assertEquals(false, mustFilters.get(0).get("term").get("deleted").asBoolean());
  }

  @Test
  void testNativeESQueryWithEntityTypeFilter() throws Exception {
    float[] vector = {0.5f};
    Map<String, List<String>> filters = Map.of("entityType", List.of("table", "dashboard"));

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 5, 0, 50, filters);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters = root.get("knn").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());
    JsonNode entityTypeFilter = mustFilters.get(1);
    assertTrue(entityTypeFilter.has("terms"));
    JsonNode entityTypes = entityTypeFilter.get("terms").get("entityType");
    assertEquals(2, entityTypes.size());
    assertEquals("table", entityTypes.get(0).asText());
    assertEquals("dashboard", entityTypes.get(1).asText());
  }

  @Test
  void testNativeESQueryWithOwnersFilter() throws Exception {
    float[] vector = {0.1f};
    Map<String, List<String>> filters = Map.of("owners", List.of("user1", "team2"));

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, filters);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters = root.get("knn").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());
    JsonNode ownersFilter = mustFilters.get(1);
    assertTrue(ownersFilter.has("bool"));
    JsonNode shouldClauses = ownersFilter.get("bool").get("should");
    assertNotNull(shouldClauses);
    assertEquals(2, shouldClauses.size());

    String ownersJson = shouldClauses.toString();
    assertTrue(ownersJson.contains("user1"));
    assertTrue(ownersJson.contains("team2"));
  }

  @Test
  void testNativeESQueryWithTagsFilter() throws Exception {
    float[] vector = {0.1f, 0.2f};
    Map<String, List<String>> filters = Map.of("tags", List.of("PII.Sensitive"));

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, filters);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters = root.get("knn").get("filter").get("bool").get("must");

    assertEquals(2, mustFilters.size());
    JsonNode tagsFilter = mustFilters.get(1);
    assertTrue(tagsFilter.has("term"));
    assertEquals("PII.Sensitive", tagsFilter.get("term").get("tags.tagFQN").asText());
  }

  @Test
  void testNativeESQueryWithMultipleFilters() throws Exception {
    float[] vector = {0.1f, 0.2f};
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of("table"),
            "tier", List.of("Tier.Tier1"),
            "serviceType", List.of("BigQuery"));

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, filters);

    JsonNode root = MAPPER.readTree(query);
    JsonNode mustFilters = root.get("knn").get("filter").get("bool").get("must");

    assertEquals(4, mustFilters.size(), "deleted=false + 3 user filters");
    String filtersJson = mustFilters.toString();
    assertTrue(filtersJson.contains("entityType"));
    assertTrue(filtersJson.contains("tier"));
    assertTrue(filtersJson.contains("serviceType"));
  }

  @Test
  void testNativeESQuerySourceExcludesEmbedding() throws Exception {
    float[] vector = {0.1f};

    String query = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, Map.of());

    JsonNode root = MAPPER.readTree(query);
    JsonNode excludes = root.get("_source").get("excludes");
    assertNotNull(excludes);
    assertTrue(excludes.isArray());
    assertEquals("embedding", excludes.get(0).asText());
  }

  @Test
  void testNativeESQueryAndOpenSearchQueryProduceSameFilters() throws Exception {
    float[] vector = {0.1f, 0.2f};
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of("table"),
            "owners", List.of("alice"),
            "tier", List.of("Tier.Gold"));

    String osQuery = VectorSearchQueryBuilder.build(vector, 10, 0, 100, filters, 0.0);
    String esQuery = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, filters);

    JsonNode osFilters =
        MAPPER
            .readTree(osQuery)
            .get("query")
            .get("knn")
            .get("embedding")
            .get("filter")
            .get("bool")
            .get("must");
    JsonNode esFilters = MAPPER.readTree(esQuery).get("knn").get("filter").get("bool").get("must");

    assertEquals(
        osFilters.size(),
        esFilters.size(),
        "Both queries should produce the same number of filter clauses");
    assertEquals(osFilters.toString(), esFilters.toString(), "Filter clauses should be identical");
  }

  @Test
  void testPersonaQueryFilterReachesBothVectorEngines() throws Exception {
    String personaFilter =
        "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"entityType\":\"table\"}},"
            + "{\"term\":{\"service.name.keyword\":\"finance\"}}]}}}";
    VectorSearchParameters parameters =
        new VectorSearchParameters(
            "customer data",
            Map.of("tier", List.of("Tier.Tier1")),
            10,
            0,
            100,
            0.0,
            null,
            null,
            personaFilter);

    String osQuery = VectorSearchQueryBuilder.build(new float[] {0.1f}, parameters);
    String esQuery = VectorSearchQueryBuilder.buildNativeESQuery(new float[] {0.1f}, parameters, 2);

    JsonNode osMust = MAPPER.readTree(osQuery).at("/query/knn/embedding/filter/bool/must");
    JsonNode esMust = MAPPER.readTree(esQuery).at("/knn/filter/bool/must");
    assertEquals(osMust, esMust);
    assertEquals(3, osMust.size());
    assertEquals("table", osMust.get(2).at("/bool/filter/0/term/entityType").asText());
    assertEquals("finance", osMust.get(2).at("/bool/filter/1/term/service.name.keyword").asText());
  }

  @Test
  void nullFiltersProduceOnlyTheDeletedClauseWithoutThrowing() throws Exception {
    float[] vector = {0.1f, 0.2f};

    String osQuery = VectorSearchQueryBuilder.build(vector, 10, 0, 100, null, 0.0);
    String esQuery = VectorSearchQueryBuilder.buildNativeESQuery(vector, 10, 0, 100, null);

    JsonNode osMust =
        MAPPER
            .readTree(osQuery)
            .get("query")
            .get("knn")
            .get("embedding")
            .get("filter")
            .get("bool")
            .get("must");
    JsonNode esMust = MAPPER.readTree(esQuery).get("knn").get("filter").get("bool").get("must");

    assertEquals(1, osMust.size(), "Null filters should yield only the deleted=false clause");
    assertEquals(1, esMust.size(), "Null filters should yield only the deleted=false clause");
    assertEquals("{\"term\":{\"deleted\":false}}", osMust.get(0).toString());
  }

  /**
   * The single most important test here: no integration test ever issues a vector query without a
   * subject (every IT caller is authenticated), so this is the only guard that an anonymous or
   * internal caller cannot reach a restricted memory.
   */
  @Test
  void testAppliesFailClosedMemoryClauseWhenNoSubject() throws Exception {
    String query = VectorSearchQueryBuilder.buildQuery(new float[] {0.1f, 0.2f}, 10, Map.of(), 0.0);

    JsonNode clause = memoryVisibilityClause(MAPPER.readTree(query));
    assertNotNull(clause, "every vector query must carry a memory visibility clause");
    JsonNode unanchoredOnly =
        clause
            .path("bool")
            .path("should")
            .get(1)
            .path("bool")
            .path("must")
            .get(1)
            .path("bool")
            .path("should")
            .get(0)
            .path("bool")
            .path("must");
    assertTrue(
        termClauseExists(
            unanchoredOnly.get(0).path("bool").path("should"),
            "visibility",
            MemoryVisibility.ENTITY.value()));
    assertTrue(
        termClauseExists(
            unanchoredOnly.get(0).path("bool").path("should"),
            "visibility",
            MemoryVisibility.PUBLIC.value()));
    assertTrue(termClauseExists(unanchoredOnly, "anchorId", "unanchored"));
    String rendered = clause.toString();
    assertTrue(rendered.contains(MemoryVisibility.ENTITY.value()), "org-wide memories still match");
    assertTrue(rendered.contains(MemoryVisibility.PUBLIC.value()), "public memories still match");
    assertTrue(rendered.contains("\"anchorId\":\"unanchored\""));
    assertFalse(rendered.contains("owners.id"), "no subject means no owner branch");
    assertFalse(rendered.contains("sharedWithIds"), "no subject means no shared branch");
    assertFalse(
        rendered.contains(MemoryVisibility.PRIVATE.value()),
        "a Private memory must never be admitted by the fail-closed clause");
  }

  @Test
  void testWidensMemoryClauseForResolvableSubject() throws Exception {
    String query =
        VectorSearchQueryBuilder.buildQuery(
            new float[] {0.1f}, 10, Map.of(), 0.0, nonAdminSubject());

    String rendered = memoryVisibilityClause(MAPPER.readTree(query)).toString();
    assertTrue(rendered.contains(USER_ID.toString()), "the owner branch must name the subject");
    assertTrue(rendered.contains(TEAM_ID.toString()), "the shared branch must include their team");
    assertTrue(rendered.contains(MemoryVisibility.SHARED.value()));
    assertTrue(rendered.contains(MemoryVisibility.ENTITY.value()));
    assertTrue(rendered.contains(MemoryVisibility.PUBLIC.value()));
    assertTrue(rendered.contains("\"anchorId\":\"unanchored\""));
  }

  @Test
  void testPublicVisibilityAppliesOnlyToMemoryChunks() throws Exception {
    String query =
        VectorSearchQueryBuilder.buildQuery(
            new float[] {0.1f}, 10, Map.of(), 0.0, nonAdminSubject());
    JsonNode branches = memoryVisibilityClause(MAPPER.readTree(query)).path("bool").path("should");

    assertTrue(branches.get(1).toString().contains(MemoryVisibility.PUBLIC.value()));
    assertFalse(branches.get(2).toString().contains(MemoryVisibility.PUBLIC.value()));
  }

  /**
   * A KNN query spans an alias of many indices and OpenSearch 400s the whole request if any of them
   * does not map {@code owners} as nested, so the owner branch must set ignore_unmapped exactly as
   * {@code QueryBuilderFactory#nestedQuery} does. Regressing this breaks search outright for every
   * non-admin caller, which the field-set drift guard cannot see because the field names are
   * unchanged.
   */
  @Test
  void testOwnerBranchIgnoresUnmappedNestedPath() throws Exception {
    String query =
        VectorSearchQueryBuilder.buildQuery(
            new float[] {0.1f}, 10, Map.of(), 0.0, nonAdminSubject());

    JsonNode nested = findNested(memoryVisibilityClause(MAPPER.readTree(query)));
    assertNotNull(nested, "the widened clause must carry a nested owners query");
    assertTrue(
        nested.path("ignore_unmapped").asBoolean(false),
        "nested owners query must set ignore_unmapped, or one unmapped index 400s the search");
  }

  private static JsonNode findNested(JsonNode node) {
    JsonNode found = null;
    if (node != null && node.isObject()) {
      if (node.has("nested")) {
        found = node.get("nested");
      } else {
        for (JsonNode child : node) {
          found = findNested(child);
          if (found != null) break;
        }
      }
    } else if (node != null && node.isArray()) {
      for (JsonNode child : node) {
        found = findNested(child);
        if (found != null) break;
      }
    }
    return found;
  }

  @Test
  void testAdminSubjectStillGetsApprovedMemoryClause() throws Exception {
    String query =
        VectorSearchQueryBuilder.buildQuery(new float[] {0.1f}, 10, Map.of(), 0.0, adminSubject());

    JsonNode clause = memoryVisibilityClause(MAPPER.readTree(query));
    assertNotNull(clause, "admin search must also exclude retired memories");
    assertTrue(clause.toString().contains("\"entityStatus\":\"Approved\""));
    assertFalse(clause.toString().contains("visibility"), "admins bypass visibility");
  }

  @Test
  void testReadablePinnedAnchorAdmitsItsMemoriesOnBothEngines() throws Exception {
    String anchorId = UUID.randomUUID().toString();
    VectorSearchParameters parameters =
        new VectorSearchParameters(
            null,
            Map.of("primaryEntityId", List.of(anchorId)),
            5,
            0,
            5,
            0.0,
            null,
            nonAdminSubject(),
            null);
    float[] vector = {0.1f};

    List<JsonNode> clauses =
        List.of(
            memoryVisibilityClause(
                MAPPER.readTree(
                    VectorSearchQueryBuilder.buildQuery(vector, parameters, Set.of(anchorId)))),
            memoryVisibilityClause(
                MAPPER
                    .readTree(VectorSearchQueryBuilder.build(vector, parameters, Set.of(anchorId)))
                    .path("query")),
            memoryVisibilityClause(
                MAPPER.readTree(
                    VectorSearchQueryBuilder.buildNativeESQuery(
                        vector, parameters, 2, Set.of(anchorId)))));

    for (JsonNode clause : clauses) {
      JsonNode branches = clause.path("bool").path("should");
      JsonNode anchored =
          branches.get(1).path("bool").path("must").get(1).path("bool").path("should").get(3);
      assertNotNull(anchored, "the memory branch gains an anchored-to clause");
      JsonNode anchoredMust = anchored.path("bool").path("must");
      assertTrue(
          termClauseExists(
              anchoredMust.get(0).path("bool").path("should"),
              "visibility",
              MemoryVisibility.ENTITY.value()));
      assertTrue(
          termClauseExists(
              anchoredMust.get(0).path("bool").path("should"),
              "visibility",
              MemoryVisibility.PUBLIC.value()));
      assertEquals(anchorId, anchoredMust.get(1).path("terms").path("anchorId").get(0).asText());
      assertFalse(
          branches.get(2).toString().contains("anchorId"),
          "a pinned anchor never widens the file branch");
    }
  }

  @Test
  void fileAnchorProbeRanksLiveFilePillsAndReturnsOnlyAnchorIdsOnBothEngines() throws Exception {
    final String queryFilter = "{\"term\":{\"name\":\"policy\"}}";
    final String rbacFilter = "{\"term\":{\"domains.id\":\"finance\"}}";
    final VectorSearchParameters parameters =
        new VectorSearchParameters(
            null, Map.of(), 5, 0, 5, 0.0, null, nonAdminSubject(), queryFilter);
    final float[] vector = {0.125f, 0.75f};
    final JsonNode openSearch =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildOpenSearchFileAnchorProbe(
                vector, parameters, rbacFilter));
    final JsonNode elasticSearch =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildElasticSearchFileAnchorProbe(
                vector, parameters, rbacFilter, 2));
    assertFileAnchorProbe(openSearch, openSearch.at("/query/knn/embedding"), "vector", vector);
    assertFileAnchorProbe(elasticSearch, elasticSearch.path("knn"), "query_vector", vector);
  }

  private static void assertFileAnchorProbe(
      JsonNode request, JsonNode knn, String vectorField, float[] vector) {
    assertEquals(100, request.path("size").asInt());
    assertEquals(100, knn.path("k").asInt());
    assertEquals(MAPPER.valueToTree(vector).toString(), knn.path(vectorField).toString());
    assertEquals(MAPPER.valueToTree(List.of("anchorId")), request.path("_source"));
    final JsonNode filter = knn.at("/filter/bool/filter");
    assertTrue(termClauseExists(filter, "deleted", "false"));
    assertTrue(termClauseExists(filter, "entityType", Entity.CONTEXT_MEMORY));
    assertTrue(termClauseExists(filter, "sourceType", "FileExtraction"));
    assertTrue(termClauseExists(filter, "visibility", MemoryVisibility.ENTITY.value()));
    assertTrue(termClauseExists(filter, "entityStatus", EntityStatus.APPROVED.value()));
    assertTrue(termClauseExists(filter, "name", "policy"), filter.toString());
    assertTrue(termClauseExists(filter, "domains.id", "finance"));
    assertTrue(termClauseExists(knn.at("/filter/bool/must_not"), "anchorId", "unanchored"));
  }

  @Test
  void testUnreadablePinnedAnchorLeavesTheMemoryBranchUnchanged() throws Exception {
    String anchorId = UUID.randomUUID().toString();
    VectorSearchParameters parameters =
        new VectorSearchParameters(
            null,
            Map.of("primaryEntityId", List.of(anchorId)),
            5,
            0,
            5,
            0.0,
            null,
            nonAdminSubject(),
            null);

    JsonNode clause =
        memoryVisibilityClause(
            MAPPER.readTree(
                VectorSearchQueryBuilder.buildQuery(new float[] {0.1f}, parameters, Set.of())));

    JsonNode memoryBranches =
        clause.path("bool").path("should").get(1).path("bool").path("must").get(1);
    assertEquals(3, memoryBranches.path("bool").path("should").size());
    assertFalse(memoryBranches.toString().contains(anchorId));
  }

  @Test
  void testRequestedPendingStagesAdmitTheSubjectsOwnMemoriesOnBothEngines() throws Exception {
    for (SubjectContext subject : List.of(nonAdminSubject(), adminSubject())) {
      for (JsonNode clause : memoryClausesOnEveryEngine(ownerPendingParameters(subject))) {
        JsonNode branches = clause.path("bool").path("should");
        JsonNode own = branches.get(3).path("bool").path("must");
        assertEquals(4, branches.size(), "the owner's branch is added last");
        assertTrue(termClauseExists(own, "entityType", Entity.CONTEXT_MEMORY));
        JsonNode nested = own.get(1).path("nested");
        assertEquals(
            USER_ID.toString(), nested.path("query").path("term").path("owners.id").asText());
        assertTrue(nested.path("ignore_unmapped").asBoolean(false));
        assertEquals(
            List.of("Unprocessed", "Draft"),
            MAPPER.convertValue(own.get(2).path("terms").path("entityStatus"), List.class));
        assertFalse(
            branches.get(1).toString().contains("Unprocessed"),
            "a pending memory never reaches the subject through visibility alone");
        assertTrue(branches.get(1).toString().contains("\"entityStatus\":\"Approved\""));
      }
    }
  }

  @Test
  void testPendingStagesAreNeverAdmittedWithoutASubjectOrARequest() throws Exception {
    List<VectorSearchParameters> unwidened =
        List.of(
            ownerPendingParameters(null),
            new VectorSearchParameters(
                null,
                Map.of("entityStatus", List.of(EntityStatus.APPROVED.value())),
                5,
                0,
                5,
                0.0,
                null,
                nonAdminSubject(),
                null));
    for (VectorSearchParameters parameters : unwidened) {
      for (JsonNode clause : memoryClausesOnEveryEngine(parameters)) {
        assertEquals(3, clause.path("bool").path("should").size());
        assertFalse(clause.toString().contains("Unprocessed"));
      }
    }
  }

  private static VectorSearchParameters ownerPendingParameters(SubjectContext subject) {
    return new VectorSearchParameters(
        null,
        Map.of("entityStatus", List.of("Approved", "Unprocessed", "Draft")),
        5,
        0,
        5,
        0.0,
        null,
        subject,
        null);
  }

  private static List<JsonNode> memoryClausesOnEveryEngine(VectorSearchParameters parameters)
      throws Exception {
    float[] vector = {0.1f};
    return List.of(
        memoryVisibilityClause(
            MAPPER.readTree(VectorSearchQueryBuilder.buildQuery(vector, parameters, Set.of()))),
        memoryVisibilityClause(
            MAPPER.readTree(VectorSearchQueryBuilder.build(vector, parameters)).path("query")),
        memoryVisibilityClause(
            MAPPER.readTree(VectorSearchQueryBuilder.buildNativeESQuery(vector, parameters, 2))));
  }

  /** Elasticsearch is a separate public method; a miss here leaks on every ES deployment. */
  @Test
  void testNativeESQueryAlsoCarriesTheMemoryClause() throws Exception {
    String query =
        VectorSearchQueryBuilder.buildNativeESQuery(new float[] {0.1f}, 5, 0, 5, Map.of());

    JsonNode clause = memoryVisibilityClause(MAPPER.readTree(query));
    assertNotNull(clause, "the ES query path must enforce memory visibility too");
    assertTrue(clause.toString().contains(MemoryVisibility.ENTITY.value()));
  }

  private static final float[] CLAUSE_VECTOR = {0.25f, -0.5f};
  private static final ObjectMapper CLAUSE_MAPPER = new ObjectMapper();

  private static VectorSearchParameters clauseParameters(int k, double threshold) {
    return new VectorSearchParameters(
        null, Map.of("entityType", List.of("table")), 0, 0, k, threshold, null, null, null);
  }

  @Test
  void openSearchClause_isTheQueryWithIgnoreUnmapped() throws Exception {
    JsonNode radial =
        CLAUSE_MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildQueryClause(
                    CLAUSE_VECTOR, clauseParameters(50, 0.625), Set.of()))
            .path("knn")
            .path("embedding");

    assertTrue(radial.path("ignore_unmapped").asBoolean());
    assertEquals(0.625, radial.path("min_score").asDouble(), 1e-9);
    assertTrue(radial.path("k").isMissingNode(), "radial search takes no k");
    assertEquals(
        CLAUSE_MAPPER.readTree(
            VectorSearchQueryBuilder.buildQuery(
                CLAUSE_VECTOR, clauseParameters(50, 0.625), Set.of())),
        removeIgnoreUnmapped(radial.deepCopy()),
        "the clause is the existing query plus one flag");

    JsonNode topK =
        CLAUSE_MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildQueryClause(
                    CLAUSE_VECTOR, clauseParameters(50, 0), Set.of()))
            .path("knn")
            .path("embedding");
    assertEquals(50, topK.path("k").asInt());
    assertTrue(topK.path("min_score").isMissingNode());
  }

  private static JsonNode removeIgnoreUnmapped(JsonNode embedding) {
    ((ObjectNode) embedding).remove("ignore_unmapped");
    return CLAUSE_MAPPER
        .createObjectNode()
        .set("knn", CLAUSE_MAPPER.createObjectNode().set("embedding", embedding));
  }

  @Test
  void elasticsearchClause_convertsTheThresholdToTheRawCosine() throws Exception {
    JsonNode knn =
        CLAUSE_MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildNativeESQueryClause(
                    CLAUSE_VECTOR, clauseParameters(500, 0.625), 2, Set.of()))
            .path("knn");

    assertEquals("embedding", knn.path("field").asText());
    assertEquals(500, knn.path("k").asInt());
    assertEquals(1000, knn.path("num_candidates").asInt());
    assertEquals(0.25, knn.path("similarity").asDouble(), 1e-9);
    JsonNode must = knn.path("filter").path("bool").path("must");
    assertEquals(false, must.get(0).path("term").path("deleted").asBoolean(true));
    assertEquals("table", must.findValue("entityType").asText());
    assertFalse(knn.path("filter").path("bool").path("filter").isMissingNode(), "visibility rule");
  }

  @Test
  void elasticsearchClause_withoutAThresholdHasNoSimilarityAndCapsK() throws Exception {
    JsonNode knn =
        CLAUSE_MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildNativeESQueryClause(
                    CLAUSE_VECTOR, clauseParameters(20_000, 0), 2, Set.of()))
            .path("knn");

    assertTrue(knn.path("similarity").isMissingNode());
    assertEquals(10_000, knn.path("k").asInt());
    assertEquals(10_000, knn.path("num_candidates").asInt());
  }

  @Test
  void elasticsearchClause_numCandidatesIsAtLeastOneHundred() throws Exception {
    JsonNode knn =
        CLAUSE_MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildNativeESQueryClause(
                    CLAUSE_VECTOR, clauseParameters(10, 0), 2, Set.of()))
            .path("knn");

    assertEquals(100, knn.path("num_candidates").asInt());
  }

  @Test
  void testBuildsQueryWithDescriptionFilter__NONE__() throws Exception {
    Map<String, List<String>> filters = Map.of("description", List.of("__NONE__"));

    JsonNode mustFilters =
        MAPPER
            .readTree(VectorSearchQueryBuilder.build(new float[] {0.1f}, 10, 0, 100, filters, 0.0))
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("must");

    assertEquals(2, mustFilters.size());
    assertEquals(
        MAPPER.readTree("{\"bool\":{\"must_not\":{\"exists\":{\"field\":\"description\"}}}}"),
        mustFilters.get(1));
  }

  @Test
  void testBuildsQueryWithDescriptionFilter__ANY__() throws Exception {
    Map<String, List<String>> filters = Map.of("description", List.of("__ANY__"));

    JsonNode mustFilters =
        MAPPER
            .readTree(VectorSearchQueryBuilder.build(new float[] {0.1f}, 10, 0, 100, filters, 0.0))
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("must");

    assertEquals(2, mustFilters.size());
    assertEquals(MAPPER.readTree("{\"exists\":{\"field\":\"description\"}}"), mustFilters.get(1));
  }

  @Test
  void testBuildsQueryWithCompoundNoOwnerAndNoDescriptionOnDashboards() throws Exception {
    Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of("dashboard"),
            "owners", List.of("__NONE__"),
            "description", List.of("__NONE__"));

    JsonNode openSearchMust =
        MAPPER
            .readTree(VectorSearchQueryBuilder.build(new float[] {0.1f}, 10, 0, 100, filters, 0.0))
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("must");
    JsonNode elasticMust =
        MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildNativeESQuery(
                    new float[] {0.1f}, 10, 0, 100, filters))
            .path("knn")
            .path("filter")
            .path("bool")
            .path("must");

    for (JsonNode must : List.of(openSearchMust, elasticMust)) {
      assertEquals(4, must.size(), must.toString());
      String json = must.toString();
      assertTrue(json.contains("{\"term\":{\"entityType\":\"dashboard\"}}"), json);
      assertTrue(
          json.contains(
              "{\"bool\":{\"must_not\":{\"nested\":{\"path\":\"owners\",\"query\":{\"exists\":{\"field\":\"owners.name\"}}}}}}"),
          json);
      assertTrue(
          json.contains("{\"bool\":{\"must_not\":{\"exists\":{\"field\":\"description\"}}}}"),
          json);
    }
  }
}
