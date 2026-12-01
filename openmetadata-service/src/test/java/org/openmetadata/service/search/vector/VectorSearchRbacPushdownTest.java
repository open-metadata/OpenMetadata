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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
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
    assertEquals(2, osFilters.size(), "Memory visibility at [0] and RBAC AST at [1]");
    assertTrue(osFilters.get(0).toString().contains(Entity.CONTEXT_MEMORY));
    assertTrue(osFilters.get(1).toString().contains(domainId.toString()));

    JsonNode osClause =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildQueryClause(vector, params, Set.of(), osFilter));
    assertEquals(
        2,
        osClause.path("knn").path("embedding").path("filter").path("bool").path("filter").size());

    JsonNode esBody =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildNativeESQuery(vector, params, 2, Set.of(), esFilter));
    JsonNode esFilters = esBody.path("knn").path("filter").path("bool").path("filter");
    assertEquals(2, esFilters.size(), "Memory visibility at [0] and RBAC AST at [1]");
    assertTrue(esFilters.get(1).toString().contains(domainId.toString()));

    JsonNode esClause =
        MAPPER.readTree(
            VectorSearchQueryBuilder.buildNativeESQueryClause(
                vector, params, 2, Set.of(), esFilter));
    assertEquals(2, esClause.path("knn").path("filter").path("bool").path("filter").size());
  }

  @Test
  void vectorSearchShortCircuitsMatchNoneWithoutCallingEmbeddingOrOpenSearch() throws Exception {
    User user = new User().withId(UUID.randomUUID()).withName("no-access").withIsAdmin(false);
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
    assertEquals(2, filters.size());
    assertTrue(filters.get(1).has("match_none"), filters.toString());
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
    assertEquals(2, filters.size());
    assertTrue(filters.get(1).toString().contains(domainId.toString()), filters.toString());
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
