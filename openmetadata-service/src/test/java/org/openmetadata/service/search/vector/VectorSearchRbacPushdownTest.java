package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.SearchIndex;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.MlFeatureSource;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.opensearch.generic.Body;
import os.org.opensearch.client.opensearch.generic.OpenSearchGenericClient;
import os.org.opensearch.client.opensearch.generic.Request;
import os.org.opensearch.client.opensearch.generic.Response;

class VectorSearchRbacPushdownTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final class StubEmbeddingClient extends EmbeddingClient {
    @Override
    protected float[] doEmbed(String text) {
      return new float[] {0.1f, 0.2f, 0.3f};
    }

    @Override
    public int getDimension() {
      return 3;
    }

    @Override
    public String getModelId() {
      return "stub";
    }
  }

  @BeforeAll
  static void resetEntityState() {
    SubjectCache.invalidateAll();
    Entity.cleanup();
  }

  @BeforeEach
  void setUp() {
    PolicyPushdownCache.invalidateAll();
  }

  @AfterEach
  void tearDown() {
    PolicyPushdownCache.invalidateAll();
  }

  @Test
  @SuppressWarnings("unchecked")
  void vectorDocBuilderStampsAllRbacFieldsOnEveryChunk() {
    UUID domainId = UUID.randomUUID();
    UUID ownerId = UUID.randomUUID();
    UUID reviewerId = UUID.randomUUID();
    UUID serviceId = UUID.randomUUID();

    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withDescription("revenue ".repeat(900))
            .withDomains(
                List.of(
                    new EntityReference()
                        .withId(domainId)
                        .withName("Finance")
                        .withFullyQualifiedName("Finance.Core")
                        .withType(Entity.DOMAIN)))
            .withOwners(
                List.of(
                    new EntityReference()
                        .withId(ownerId)
                        .withName("data-eng")
                        .withType(Entity.TEAM)))
            .withService(
                new EntityReference()
                    .withId(serviceId)
                    .withName("snowflake")
                    .withDisplayName("Snowflake")
                    .withType(Entity.DATABASE_SERVICE))
            .withTags(List.of(new TagLabel().withTagFQN("Tier.Tier1")))
            .withColumns(
                List.of(
                    new Column()
                        .withName("ssn")
                        .withDataType(ColumnDataType.STRING)
                        .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))));

    List<Map<String, Object>> docs = VectorDocBuilder.fromEntity(table, new StubEmbeddingClient());
    assertTrue(docs.size() > 1, "Long table description must emit multiple chunks");

    for (Map<String, Object> doc : docs) {
      assertEquals(VectorDocBuilder.CHUNK_DOC_VERSION, doc.get("docVersion"));

      List<Map<String, Object>> domains = (List<Map<String, Object>>) doc.get("domains");
      assertEquals(1, domains.size());
      assertEquals(domainId.toString(), domains.getFirst().get("id"));
      assertEquals("Finance", domains.getFirst().get("name"));
      assertEquals("Finance.Core", domains.getFirst().get("fullyQualifiedName"));

      List<Map<String, Object>> owners = (List<Map<String, Object>>) doc.get("owners");
      assertEquals(1, owners.size());
      assertEquals(ownerId.toString(), owners.getFirst().get("id"));
      assertEquals(Entity.TEAM, owners.getFirst().get("type"));

      Map<String, Object> service = (Map<String, Object>) doc.get("service");
      assertEquals(serviceId.toString(), service.get("id"));

      List<String> policyTags = (List<String>) doc.get("policyTags");
      assertTrue(policyTags.contains("Tier.Tier1"));
      assertTrue(policyTags.contains("PII.Sensitive"));
    }

    GlossaryTerm term =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withName("Revenue")
            .withFullyQualifiedName("Business.Revenue")
            .withDescription("Recognized revenue definition")
            .withReviewers(
                List.of(
                    new EntityReference()
                        .withId(reviewerId)
                        .withName("alice")
                        .withType(Entity.USER)));
    List<Map<String, Object>> termDocs =
        VectorDocBuilder.fromEntity(term, new StubEmbeddingClient());
    List<Map<String, Object>> reviewers =
        (List<Map<String, Object>>) termDocs.getFirst().get("reviewers");
    assertEquals(1, reviewers.size());
    assertEquals(reviewerId.toString(), reviewers.getFirst().get("id"));
  }

  @Test
  void vectorTargetPushesCompiledAstIntoBothOpenSearchAndElasticKnnFilters() throws Exception {
    UUID userId = UUID.randomUUID();
    UUID domainId = UUID.randomUUID();
    User user =
        new User()
            .withId(userId)
            .withName("alice")
            .withIsAdmin(false)
            .withDomains(
                List.of(
                    new EntityReference()
                        .withId(domainId)
                        .withName("Finance")
                        .withFullyQualifiedName("Finance")
                        .withType(Entity.DOMAIN)));

    Rule allowDomainOrReviewer =
        new Rule()
            .withName("allow-table-domain-or-reviewer")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition("hasDomain() || isReviewer()");
    Rule denyPii =
        new Rule()
            .withName("deny-pii")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition("matchAnyTag('PII.Sensitive')");

    SubjectContext subject = subjectWithRules(user, List.of(allowDomainOrReviewer, denyPii));
    VectorSearchParameters params =
        new VectorSearchParameters("orders", Map.of(), 10, 0, 50, 0.0, null, subject, null);

    String osFilter = VectorSearchRbacFilter.forOpenSearch(params);
    String esFilter = VectorSearchRbacFilter.forElastic(params);
    assertNotNull(osFilter);
    assertNotNull(esFilter);

    for (String filterJson : List.of(osFilter, esFilter)) {
      assertTrue(filterJson.contains("\"entityType\""), filterJson);
      assertFalse(filterJson.contains("\"_index\""), filterJson);
      assertTrue(filterJson.contains("\"domains.id\""), filterJson);
      assertTrue(filterJson.contains("\"domains.fullyQualifiedName\""), filterJson);
      assertTrue(filterJson.contains("\"parentId\""), filterJson);
      assertTrue(filterJson.contains("\"reviewers.id\""), filterJson);
      assertTrue(filterJson.contains("\"policyTags\""), filterJson);
      assertTrue(filterJson.contains("PII.Sensitive"), filterJson);
      assertTrue(filterJson.contains("must_not"), filterJson);
    }

    float[] vector = {0.1f, 0.2f, 0.3f};
    JsonNode osBody =
        MAPPER.readTree(VectorSearchQueryBuilder.build(vector, params, Set.of(), osFilter));
    JsonNode osFilters =
        osBody
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("filter");
    assertEquals(3, osFilters.size(), "Memory visibility [0], RBAC AST [1], docVersion guard [2]");
    assertTrue(osFilters.get(0).toString().contains(Entity.CONTEXT_MEMORY));
    assertTrue(osFilters.get(1).toString().contains(domainId.toString()));
    assertDocVersionGuard(osFilters.get(2));

    JsonNode osClause =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildQueryClause(vector, params, Set.of(), osFilter));
    assertEquals(
        3,
        osClause.path("knn").path("embedding").path("filter").path("bool").path("filter").size());

    JsonNode esBody =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildNativeESQuery(vector, params, 2, Set.of(), esFilter));
    JsonNode esFilters = esBody.path("knn").path("filter").path("bool").path("filter");
    assertEquals(3, esFilters.size(), "Memory visibility [0], RBAC AST [1], docVersion guard [2]");
    assertTrue(esFilters.get(1).toString().contains(domainId.toString()));
    assertDocVersionGuard(esFilters.get(2));

    JsonNode esClause =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildNativeESQueryClause(
                vector, params, 2, Set.of(), esFilter));
    assertEquals(3, esClause.path("knn").path("filter").path("bool").path("filter").size());
  }

  @Test
  void preV9ChunksFailClosedUnderDenyPolicyWhileV9ChunksAndLegacyEntityDocsPass() throws Exception {
    User user = new User().withId(UUID.randomUUID()).withName("analyst").withIsAdmin(false);
    Rule allowAll =
        new Rule()
            .withName("allow-all")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC));
    Rule denyPii =
        new Rule()
            .withName("deny-pii")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition("matchAnyTag('PII.Sensitive')");

    SubjectContext subject = subjectWithRules(user, List.of(allowAll, denyPii));
    VectorSearchParameters params =
        new VectorSearchParameters("ssn", Map.of(), 10, 0, 50, 0.0, null, subject, null);

    String osFilter = VectorSearchRbacFilter.forOpenSearch(params);
    String esFilter = VectorSearchRbacFilter.forElastic(params);
    assertNotNull(osFilter);
    assertNotNull(esFilter);

    JsonNode osFilters =
        MAPPER
            .readTree(
                VectorSearchQueryBuilder.build(
                    new float[] {0.1f, 0.2f}, params, Set.of(), osFilter))
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("filter");
    JsonNode esFilters =
        MAPPER
            .readTree(
                VectorSearchQueryBuilder.buildNativeESQuery(
                    new float[] {0.1f, 0.2f}, params, 2, Set.of(), esFilter))
            .path("knn")
            .path("filter")
            .path("bool")
            .path("filter");

    for (JsonNode filters : List.of(osFilters, esFilters)) {
      assertEquals(3, filters.size());
      JsonNode versionGuard = filters.get(2);
      assertDocVersionGuard(versionGuard);

      // Stored v8 chunk (docVersion=8, no policyTags, no id): excluded fail-closed until restamped
      assertFalse(
          matchesDocVersionGuard(versionGuard, Map.of("docVersion", 8, "parentId", "table-1")),
          "Pre-v9 chunk doc must be excluded under DENY policy");
      // Ultra-old pre-docVersion chunk (no docVersion, no id): excluded fail-closed
      assertFalse(
          matchesDocVersionGuard(versionGuard, Map.of("parentId", "table-1")),
          "Pre-docVersion chunk without id must be excluded under DENY policy");
      // Restamped v9 chunk: admitted by version guard (then filtered by RBAC must_not policyTags)
      assertTrue(
          matchesDocVersionGuard(
              versionGuard,
              Map.of("docVersion", VectorDocBuilder.CHUNK_DOC_VERSION, "parentId", "table-1")),
          "v9 chunk must pass version guard");
      // Legacy entity doc (no docVersion, has id.keyword): admitted by version guard
      assertTrue(
          matchesDocVersionGuard(versionGuard, Map.of("id.keyword", "table-1")),
          "Legacy entity doc must pass version guard");
    }
  }

  @Test
  void removingReviewerTriggersZeroEmbeddingRestampWithoutChangingTextFingerprint() {
    UUID reviewerId = UUID.randomUUID();
    GlossaryTerm term =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withName("Revenue")
            .withFullyQualifiedName("Business.Revenue")
            .withDescription("Recognized revenue definition")
            .withReviewers(
                List.of(
                    new EntityReference()
                        .withId(reviewerId)
                        .withName("alice")
                        .withType(Entity.USER)));

    String originalTextFp = VectorDocBuilder.computeFingerprintForEntity(term);
    String originalAccessFp = VectorDocBuilder.computeAccessFingerprint(term);
    ChunkSetStore.ChunkHeader v9Header =
        new ChunkSetStore.ChunkHeader(
            originalTextFp,
            1,
            VectorDocBuilder.CHUNK_DOC_VERSION,
            null,
            null,
            new ChunkSetStore.MemoryKind(null, null, false),
            originalAccessFp);

    assertEquals(
        AbstractVectorIndexService.ChunkRefresh.NONE,
        AbstractVectorIndexService.chunkRefresh(term, originalTextFp, v9Header));

    // Revoking reviewer does NOT alter embedded text fingerprint, so it must trigger RESTAMP
    // (reusing stored embeddings) rather than NONE (stale leak) or REEMBED (paid re-embed).
    term.setReviewers(List.of());
    String afterRevokeTextFp = VectorDocBuilder.computeFingerprintForEntity(term);
    String afterRevokeAccessFp = VectorDocBuilder.computeAccessFingerprint(term);
    assertEquals(originalTextFp, afterRevokeTextFp);
    assertFalse(originalAccessFp.equals(afterRevokeAccessFp));
    assertEquals(
        AbstractVectorIndexService.ChunkRefresh.RESTAMP,
        AbstractVectorIndexService.chunkRefresh(term, afterRevokeTextFp, v9Header));

    // A chunk written without accessFingerprint also triggers RESTAMP.
    ChunkSetStore.ChunkHeader missingAccessHeader =
        new ChunkSetStore.ChunkHeader(
            afterRevokeTextFp,
            1,
            VectorDocBuilder.CHUNK_DOC_VERSION,
            null,
            null,
            new ChunkSetStore.MemoryKind(null, null, false),
            null);
    assertEquals(
        AbstractVectorIndexService.ChunkRefresh.RESTAMP,
        AbstractVectorIndexService.chunkRefresh(term, afterRevokeTextFp, missingAccessHeader));
  }

  @Test
  @SuppressWarnings("unchecked")
  void vectorDocBuilderProjectsNestedChildOnlyPolicyTagsForAllSupportedEntityTypes() {
    TagLabel pii = new TagLabel().withTagFQN("PII.Sensitive");
    StubEmbeddingClient embeddings = new StubEmbeddingClient();

    Pipeline pipeline =
        new Pipeline()
            .withId(UUID.randomUUID())
            .withName("etl_orders")
            .withDescription("Orders ETL")
            .withTasks(List.of(new Task().withName("extract_ssn").withTags(List.of(pii))));

    Topic topic =
        new Topic()
            .withId(UUID.randomUUID())
            .withName("orders_events")
            .withDescription("Orders events")
            .withMessageSchema(
                new MessageSchema()
                    .withSchemaFields(
                        List.of(
                            new Field()
                                .withName("payload")
                                .withChildren(
                                    List.of(new Field().withName("ssn").withTags(List.of(pii)))))));

    Container container =
        new Container()
            .withId(UUID.randomUUID())
            .withName("raw_bucket")
            .withDescription("Raw bucket")
            .withDataModel(
                new ContainerDataModel()
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("ssn")
                                .withDataType(ColumnDataType.STRING)
                                .withTags(List.of(pii)))));

    DashboardDataModel dataModel =
        new DashboardDataModel()
            .withId(UUID.randomUUID())
            .withName("orders_model")
            .withDescription("Orders model")
            .withColumns(
                List.of(
                    new Column()
                        .withName("ssn")
                        .withDataType(ColumnDataType.STRING)
                        .withTags(List.of(pii))));

    MlModel mlModel =
        new MlModel()
            .withId(UUID.randomUUID())
            .withName("churn_model")
            .withDescription("Churn model")
            .withMlFeatures(
                List.of(
                    new MlFeature()
                        .withName("customer_feature")
                        .withFeatureSources(
                            List.of(
                                new MlFeatureSource().withName("src").withTags(List.of(pii))))));

    SearchIndex searchIndex =
        new SearchIndex()
            .withId(UUID.randomUUID())
            .withName("orders_index")
            .withDescription("Orders index")
            .withFields(
                List.of(
                    new SearchIndexField()
                        .withName("customer")
                        .withChildren(
                            List.of(
                                new SearchIndexField().withName("ssn").withTags(List.of(pii))))));

    APIEndpoint endpoint =
        new APIEndpoint()
            .withId(UUID.randomUUID())
            .withName("get_order")
            .withDescription("Get order")
            .withResponseSchema(
                new APISchema()
                    .withSchemaFields(List.of(new Field().withName("ssn").withTags(List.of(pii)))));

    for (var entity :
        List.of(pipeline, topic, container, dataModel, mlModel, searchIndex, endpoint)) {
      List<Map<String, Object>> docs = VectorDocBuilder.fromEntity(entity, embeddings);
      assertFalse(docs.isEmpty(), entity.getName());
      for (Map<String, Object> doc : docs) {
        List<String> policyTags = (List<String>) doc.get("policyTags");
        assertNotNull(policyTags, "policyTags must be populated for " + entity.getName());
        assertTrue(
            policyTags.contains("PII.Sensitive"),
            "Child-only PII.Sensitive tag missing from policyTags for " + entity.getName());
        assertNotNull(doc.get(VectorDocBuilder.ACCESS_FINGERPRINT_FIELD));
      }
    }

    // Removing the task-only tag changes accessFingerprint and triggers zero-embedding RESTAMP.
    String fpWithTag = VectorDocBuilder.computeAccessFingerprint(pipeline);
    pipeline.getTasks().getFirst().setTags(List.of());
    String fpWithoutTag = VectorDocBuilder.computeAccessFingerprint(pipeline);
    assertFalse(fpWithTag.equals(fpWithoutTag));
  }

  private static void assertDocVersionGuard(JsonNode versionGuard) {
    JsonNode should = versionGuard.path("bool").path("should");
    assertEquals(2, should.size(), versionGuard.toString());
    assertEquals(
        VectorDocBuilder.CHUNK_DOC_VERSION,
        should.get(0).path("range").path("docVersion").path("gte").asInt());
    assertEquals(
        "id.keyword",
        should.get(1).path("bool").path("must").get(0).path("exists").path("field").asText());
    assertEquals(
        "docVersion",
        should.get(1).path("bool").path("must_not").get(0).path("exists").path("field").asText());
  }

  private static boolean matchesDocVersionGuard(JsonNode versionGuard, Map<String, Object> doc) {
    JsonNode should = versionGuard.path("bool").path("should");
    int minVersion = should.get(0).path("range").path("docVersion").path("gte").asInt();
    Object docVersion = doc.get("docVersion");
    boolean branch1 = docVersion instanceof Number num && num.intValue() >= minVersion;
    boolean branch2 = doc.containsKey("id.keyword") && docVersion == null;
    return branch1 || branch2;
  }

  @Test
  void vectorRbacFilterAppliesDenyRulesToReviewersAndExcludesEditRightResources() throws Exception {
    UUID reviewerId = UUID.randomUUID();
    User user = new User().withId(reviewerId).withName("reviewer").withIsAdmin(false);
    Rule allowOwned =
        new Rule()
            .withName("allow-owned")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition("isOwner()");
    Rule denyPii =
        new Rule()
            .withName("deny-pii")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition("matchAnyTag('PII.Sensitive')");

    SubjectContext subject = subjectWithRules(user, List.of(allowOwned, denyPii));
    VectorSearchParameters params =
        new VectorSearchParameters("revenue", Map.of(), 10, 0, 50, 0.0, null, subject, null);

    for (String filterJson :
        List.of(
            VectorSearchRbacFilter.forOpenSearch(params),
            VectorSearchRbacFilter.forElastic(params))) {
      assertNotNull(filterJson);
      JsonNode must = MAPPER.readTree(filterJson).path("bool").path("must");
      // PolicyEvaluator runs Deny rules before skipping Allow rules for a reviewer, so the deny
      // must sit beside (reviewer OR allowed), not inside the policy branch of that OR.
      assertEquals(2, must.size(), "expected [not denied, reviewer or allowed]: " + filterJson);
      String denied = must.get(0).toString();
      assertTrue(denied.contains("\"must_not\"") && denied.contains("PII.Sensitive"), filterJson);
      assertFalse(denied.contains("\"reviewers.id\""), filterJson);
      String reviewerOrPolicy = must.get(1).toString();
      assertFalse(reviewerOrPolicy.contains("PII.Sensitive"), filterJson);
      assertTrue(reviewerOrPolicy.contains("\"reviewers.id\""), filterJson);
      assertTrue(reviewerOrPolicy.contains(reviewerId.toString()), filterJson);
      for (String editRightResource : DefaultAuthorizer.EDIT_RIGHT_REQUIRED_RESOURCES) {
        assertTrue(
            reviewerOrPolicy.contains("\"" + editRightResource + "\""),
            "Reviewer access must exclude edit-right resource "
                + editRightResource
                + ": "
                + filterJson);
      }
    }

    // Even a caller with zero ALLOW rules can still match persisted entities they review
    // (excluding EDIT_RIGHT_REQUIRED_RESOURCES), matching DefaultAuthorizer.authorizeSubject.
    SubjectContext zeroAllowReviewer =
        subjectWithRules(
            new User().withId(reviewerId).withName("reviewer-no-allow").withIsAdmin(false),
            List.of());
    String zeroAllowFilter =
        VectorSearchRbacFilter.forOpenSearch(
            new VectorSearchParameters(
                "revenue", Map.of(), 10, 0, 50, 0.0, null, zeroAllowReviewer, null));
    assertNotNull(zeroAllowFilter);
    assertFalse(zeroAllowFilter.contains("match_none"), zeroAllowFilter);
    assertTrue(zeroAllowFilter.contains(reviewerId.toString()), zeroAllowFilter);
    assertTrue(zeroAllowFilter.contains(Entity.ONTOLOGY_CONCEPT), zeroAllowFilter);
  }

  @Test
  void vectorSearchShortCircuitsMatchNoneWithoutCallingEmbeddingOrOpenSearch() throws Exception {
    // Caller with no user id (no reviewer identity) and zero ALLOW rules compiles to match_none.
    User user = new User().withName("no-access").withIsAdmin(false);
    SubjectContext noAccess = subjectWithRules(user, List.of());

    OpenSearchClient client = mock(OpenSearchClient.class);
    OpenSearchGenericClient generic = mock(OpenSearchGenericClient.class);
    when(client.generic()).thenReturn(generic);
    EmbeddingClient embeddings = mock(EmbeddingClient.class);

    OpenSearchVectorService service =
        new OpenSearchVectorService(
            client, embeddings, ignored -> Set.of(), VectorSearchRbacFilter::forOpenSearch);
    VectorSearchParameters params =
        new VectorSearchParameters("revenue", Map.of(), 10, 0, 50, 0.0, null, noAccess, null);

    VectorSearchResponse response = service.search(params);
    assertTrue(response.getHits().isEmpty());
    assertEquals(0L, response.getTotalHits());
    assertFalse(response.hasMore);
    verify(embeddings, never()).embedQuery(anyString());
    verify(generic, never()).execute(any(Request.class));

    // knnQueryClause still emits a valid kNN JSON clause with match_none inside knn.filter
    JsonNode clause = MAPPER.readTree(service.knnQueryClause(new float[] {0.1f, 0.2f}, params));
    JsonNode filters =
        clause.path("knn").path("embedding").path("filter").path("bool").path("filter");
    assertEquals(3, filters.size());
    assertTrue(filters.get(1).has("match_none"), filters.toString());
    assertDocVersionGuard(filters.get(2));
  }

  @Test
  void vectorSearchRbacFilterSkipsExtraFilterForAdminAndAllRowsAndCachesPerPolicyGeneration()
      throws Exception {
    User adminUser = new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true);
    SubjectContext admin = new SubjectContext(adminUser, null);
    assertNull(
        VectorSearchRbacFilter.forOpenSearch(
            new VectorSearchParameters("q", Map.of(), 10, 0, 10, 0.0, null, admin, null)));

    User allAccessUser = new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(false);
    Rule allowAll =
        new Rule()
            .withName("allow-all")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC));
    SubjectContext allAccess = subjectWithRules(allAccessUser, List.of(allowAll));
    VectorSearchParameters params =
        new VectorSearchParameters("q", Map.of(), 10, 0, 10, 0.0, null, allAccess, null);

    assertNull(VectorSearchRbacFilter.forOpenSearch(params));
    assertNull(VectorSearchRbacFilter.forOpenSearch(params));
    verify(allAccess, times(1)).getPolicies(any());

    SubjectCache.invalidateAll();
    assertNull(VectorSearchRbacFilter.forOpenSearch(params));
    verify(allAccess, times(2)).getPolicies(any());
  }

  @Test
  void openSearchVectorServiceSendsCompiledRbacFilterToCluster() throws Exception {
    UUID domainId = UUID.randomUUID();
    User user =
        new User()
            .withId(UUID.randomUUID())
            .withName("scoped-user")
            .withIsAdmin(false)
            .withDomains(
                List.of(
                    new EntityReference()
                        .withId(domainId)
                        .withName("Finance")
                        .withFullyQualifiedName("Finance")
                        .withType(Entity.DOMAIN)));
    Rule allowDomain =
        new Rule()
            .withName("allow-domain")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition("hasDomain()");
    SubjectContext subject = subjectWithRules(user, List.of(allowDomain));

    List<String> sentBodies = new ArrayList<>();
    OpenSearchClient client = mock(OpenSearchClient.class);
    OpenSearchGenericClient generic = mock(OpenSearchGenericClient.class);
    when(client.generic()).thenReturn(generic);
    when(generic.execute(any(Request.class)))
        .thenAnswer(
            invocation -> {
              Request request = invocation.getArgument(0);
              sentBodies.add(
                  new String(
                      request.getBody().orElseThrow().bodyAsBytes(), StandardCharsets.UTF_8));
              Response resp = mock(Response.class);
              when(resp.getStatus()).thenReturn(200);
              when(resp.getBody())
                  .thenReturn(
                      Optional.of(
                          Body.from(
                              "{\"hits\":{\"total\":{\"value\":0},\"hits\":[]}}"
                                  .getBytes(StandardCharsets.UTF_8),
                              "application/json")));
              return resp;
            });
    EmbeddingClient embeddings = mock(EmbeddingClient.class);
    when(embeddings.embedQuery("orders")).thenReturn(new float[] {0.1f, 0.2f});

    OpenSearchVectorService service =
        new OpenSearchVectorService(
            client, embeddings, ignored -> Set.of(), VectorSearchRbacFilter::forOpenSearch);
    service.search(
        new VectorSearchParameters("orders", Map.of(), 10, 0, 20, 0.0, null, subject, null));

    assertEquals(1, sentBodies.size());
    JsonNode filters =
        MAPPER
            .readTree(sentBodies.getFirst())
            .path("query")
            .path("knn")
            .path("embedding")
            .path("filter")
            .path("bool")
            .path("filter");
    assertEquals(3, filters.size());
    assertTrue(filters.get(1).toString().contains(domainId.toString()), filters.toString());
    assertDocVersionGuard(filters.get(2));
  }

  private static SubjectContext subjectWithRules(User user, List<Rule> rules) {
    List<CompiledRule> compiled = rules.stream().map(CompiledRule::new).toList();
    PolicyContext policyContext = mock(PolicyContext.class);
    when(policyContext.getEntityType()).thenReturn(Entity.USER);
    when(policyContext.getEntityName()).thenReturn(user.getName());
    when(policyContext.getRules()).thenReturn(compiled);
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(user);
    when(subject.isAdmin()).thenReturn(Boolean.TRUE.equals(user.getIsAdmin()));
    when(subject.isBot()).thenReturn(Boolean.TRUE.equals(user.getIsBot()));
    when(subject.getPolicies(any()))
        .thenAnswer(
            invocation ->
                compiled.isEmpty()
                    ? List.<PolicyContext>of().iterator()
                    : List.of(policyContext).iterator());
    return subject;
  }
}
