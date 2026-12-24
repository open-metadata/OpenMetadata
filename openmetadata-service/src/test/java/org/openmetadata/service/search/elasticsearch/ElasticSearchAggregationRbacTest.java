package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.TotalHitsRelation;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.transport.ElasticsearchTransport;
import jakarta.ws.rs.core.Response;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.search.security.RBACConditionEvaluator.CompiledPredicate;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;

/**
 * Verifies that {@code ElasticSearchAggregationManager.aggregate(AggregationRequest,
 * SubjectContext)} applies the caller's RBAC policy conditions so the aggregation buckets are
 * computed only over documents the caller is permitted to see — mirroring the listing path. A
 * non-admin subject with access control enabled must receive a filter referencing its own domain;
 * an admin, a {@code null} subject, or a subject with access control disabled must not.
 */
class ElasticSearchAggregationRbacTest {

  private static final String TABLE_INDEX = "table_search_index";
  private static final UUID DOMAIN_ID = UUID.randomUUID();
  private static SearchSettings aclOffSettings;
  private static SearchSettings aclOnSettings;

  private final List<SearchRequest> sent = new ArrayList<>();
  private MockedStatic<Entity> entity;
  private MockedStatic<SettingsCache> settings;
  private ElasticsearchClient client;
  private RBACConditionEvaluator evaluator;
  private static final JacksonJsonpMapper MAPPER = new JacksonJsonpMapper();

  @BeforeAll
  static void loadShippedSearchSettings() throws Exception {
    List<String> files =
        EntityUtil.getJsonDataResources(".*json/data/settings/searchSettings.json$");
    String json =
        CommonUtil.getResourceAsStream(EntityRepository.class.getClassLoader(), files.getFirst());
    aclOffSettings = JsonUtils.readValue(json, SearchSettings.class);
    aclOnSettings = JsonUtils.readValue(json, SearchSettings.class);
  }

  @BeforeEach
  void setUp() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(i -> i.getArgument(0));
    when(repository.getIndexNameWithoutAlias(anyString())).thenAnswer(i -> i.getArgument(0));
    entity = mockStatic(Entity.class);
    entity.when(Entity::getSearchRepository).thenReturn(repository);
    settings = mockStatic(SettingsCache.class);
    settings
        .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
        .thenReturn(aclOnSettings);
    PolicyEnforcementStubs.enforceSearch(settings, true);
    ElasticsearchTransport transport = mock(ElasticsearchTransport.class);
    when(transport.jsonpMapper()).thenReturn(MAPPER);
    client = mock(ElasticsearchClient.class);
    when(client._transport()).thenReturn(transport);
    when(client.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            invocation -> {
              sent.add(invocation.getArgument(0));
              return SearchResponse.of(
                  response ->
                      response
                          .took(1)
                          .timedOut(false)
                          .shards(shards -> shards.total(1).successful(1).failed(0))
                          .hits(
                              hits ->
                                  hits.total(t -> t.value(0).relation(TotalHitsRelation.Eq))
                                      .hits(List.of())));
            });
    evaluator = new RBACConditionEvaluator(new ElasticQueryBuilderFactory());
  }

  @AfterEach
  void tearDown() {
    settings.close();
    entity.close();
  }

  @Test
  void nonAdminSubjectWithAccessControlOnAppliesRbacFilter() throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    aggregate(manager, evaluator, domainScopedSubject(false));
    JsonNode json = json(sent.getFirst());
    assertTrue(
        json.toString().contains("domains.id"),
        "non-admin aggregation must be RBAC-filtered by domain: " + json);
    assertTrue(
        json.toString().contains(DOMAIN_ID.toString()),
        "the subject's own domain id must reach the query: " + json);
  }

  /**
   * The quick filters of the Documents page read their options here, so a Private file's owners
   * and tags must not reach a bucket for a caller who cannot see the file.
   */
  @Test
  void nonAdminAggregationAppliesTheCallersFileVisibility() throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    SubjectContext subject = domainScopedSubject(false);
    aggregate(manager, evaluator, subject);
    String query = json(sent.getFirst()).path("query").toString();
    assertTrue(
        query.contains(Entity.CONTEXT_FILE),
        "files must be scoped by their own visibility clause: " + query);
    assertTrue(
        query.contains(subject.user().getId().toString()),
        "the clause must admit the caller's own files by their id: " + query);
  }

  @Test
  void adminSubjectIsNotRbacFiltered() throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    aggregate(manager, evaluator, domainScopedSubject(true));
    JsonNode json = json(sent.getFirst());
    assertFalse(
        json.toString().contains("domains.id"),
        "admin aggregation must not be RBAC-filtered: " + json);
  }

  @Test
  void systemScopeIsNotRbacFiltered() throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    manager
        .executeAggregate(new ReadOperation.Aggregate(baseRequest()), ReadPolicy.UNRESTRICTED)
        .close();
    JsonNode json = json(sent.getFirst());
    assertFalse(
        json.toString().contains("domains.id"),
        "system aggregation must not be RBAC-filtered: " + json);
  }

  @Test
  void accessControlOffLeavesQueryUnfilteredByRbac() throws Exception {
    settings
        .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
        .thenReturn(aclOffSettings);
    PolicyEnforcementStubs.enforceSearch(settings, false);
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    aggregate(manager, evaluator, domainScopedSubject(false));
    JsonNode json = json(sent.getFirst());
    assertFalse(
        json.toString().contains("domains.id"),
        "access-control-off aggregation must not be RBAC-filtered: " + json);
  }

  @Test
  void nonAdminSubjectWhosePoliciesYieldNoQueryMatchesNothing() throws Exception {
    RBACConditionEvaluator noQueryEvaluator = mock(RBACConditionEvaluator.class);
    when(noQueryEvaluator.compileCachedPredicate(any(SubjectContext.class)))
        .thenReturn(new CompiledPredicate(RowPredicate.FALSE, true));
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, noQueryEvaluator);
    aggregate(manager, noQueryEvaluator, domainScopedSubject(false));
    JsonNode json = json(sent.getFirst());
    assertTrue(
        json.toString().contains("must_not"),
        "a non-admin whose policies produce no query must fail closed: " + json);
  }

  @ParameterizedTest
  @ValueSource(strings = {Entity.PAGE, "knowledge_page_search_index"})
  void pageAggregationUsesConfiguredSearchFields(String index) throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    AggregationRequest request =
        baseRequest().withIndex(index).withQuery("vacation options").withFieldName("pageType");
    try (Response response =
        manager.executeAggregate(new ReadOperation.Aggregate(request), ReadPolicy.UNRESTRICTED)) {
      assertEquals(200, response.getStatus());
    }
    JsonNode query = json(sent.getFirst()).path("query");
    assertTrue(
        query.findValues("multi_match").stream()
            .flatMap(match -> match.path("fields").valueStream())
            .map(field -> field.asText().split("\\^", 2)[0])
            .anyMatch("description"::equals),
        () -> "Page aggregation must search the configured description field: " + query);
    assertTrue(
        query.findValues("query_string").stream().allMatch(clause -> clause.hasNonNull("fields")),
        () -> "Page aggregation must avoid unscoped query_string clauses: " + query);
  }

  @ParameterizedTest
  @ValueSource(strings = {".*", ""})
  void termsAggregationOmitsMatchAllAndEmptyIncludeRegex(String fieldValue) throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    AggregationRequest request = baseRequest().withFieldValue(fieldValue);
    ReadPolicy policy =
        ReadPolicyFactory.withDefaultVisibility(evaluator)
            .forRead(AccessScope.forUser(domainScopedSubject(true)), TABLE_INDEX);
    try (Response response =
        manager.executeAggregate(new ReadOperation.Aggregate(request), policy)) {
      assertEquals(200, response.getStatus());
    }

    JsonNode terms = json(sent.getFirst()).path("aggregations").path("entityType").path("terms");
    assertEquals("entityType", terms.path("field").asText());
    assertFalse(
        terms.has("include"),
        () -> "Match-all/empty fieldValue should not emit a terms.include regex: " + terms);
  }

  @Test
  void termsAggregationKeepsSelectiveIncludeRegex() throws Exception {
    ElasticSearchAggregationManager manager =
        new ElasticSearchAggregationManager(client, evaluator);
    AggregationRequest request = baseRequest().withFieldValue("tab");
    ReadPolicy policy =
        ReadPolicyFactory.withDefaultVisibility(evaluator)
            .forRead(AccessScope.forUser(domainScopedSubject(true)), TABLE_INDEX);
    try (Response response =
        manager.executeAggregate(new ReadOperation.Aggregate(request), policy)) {
      assertEquals(200, response.getStatus());
    }

    JsonNode terms =
        json(sent.getFirst())
            .path("aggregations")
            .path(SearchUtils.exactAggKey("entityType"))
            .path("terms");
    assertEquals("tab", terms.path("include").asText());
  }

  private AggregationRequest baseRequest() {
    return new AggregationRequest()
        .withIndex(TABLE_INDEX)
        .withQuery("*")
        .withFieldName("entityType")
        .withFieldValue("")
        .withSize(10);
  }

  private void aggregate(
      ElasticSearchAggregationManager manager,
      RBACConditionEvaluator evaluatorUnderTest,
      SubjectContext subjectContext)
      throws Exception {
    ReadPolicy policy =
        ReadPolicyFactory.withDefaultVisibility(evaluatorUnderTest)
            .forRead(AccessScope.forUser(subjectContext), TABLE_INDEX);
    try (Response response =
        manager.executeAggregate(new ReadOperation.Aggregate(baseRequest()), policy)) {
      assertEquals(200, response.getStatus());
    }
  }

  private SubjectContext domainScopedSubject(boolean isAdmin) {
    User user = mock(User.class);
    EntityReference userReference = mock(EntityReference.class);
    when(userReference.getId()).thenReturn(UUID.randomUUID());
    when(user.getEntityReference()).thenReturn(userReference);
    when(user.getId()).thenReturn(UUID.randomUUID());
    when(user.getName()).thenReturn("analyst");
    EntityReference domainRef = new EntityReference().withId(DOMAIN_ID).withType(Entity.DOMAIN);
    when(user.getDomains()).thenReturn(List.of(domainRef));

    SubjectContext.PolicyContext policyContext = mock(SubjectContext.PolicyContext.class);
    when(policyContext.getPolicyName()).thenReturn("DomainAccessPolicy");
    CompiledRule deny = denyRule(List.of("All"), "!hasDomain()");
    CompiledRule allow = allowRule(List.of("All"), "hasDomain()");
    when(policyContext.getRules()).thenReturn(List.of(deny, allow));

    SubjectContext subjectContext = mock(SubjectContext.class);
    when(subjectContext.isAdmin()).thenReturn(isAdmin);
    when(subjectContext.isBot()).thenReturn(false);
    when(subjectContext.user()).thenReturn(user);
    when(subjectContext.getPolicies(any())).thenReturn(List.of(policyContext).iterator());
    return subjectContext;
  }

  private static CompiledRule allowRule(List<String> resources, String condition) {
    return rule(resources, condition, CompiledRule.Effect.ALLOW);
  }

  private static CompiledRule denyRule(List<String> resources, String condition) {
    return rule(resources, condition, CompiledRule.Effect.DENY);
  }

  private static CompiledRule rule(
      List<String> resources, String condition, CompiledRule.Effect effect) {
    CompiledRule compiledRule = mock(CompiledRule.class);
    when(compiledRule.getResources()).thenReturn(resources);
    when(compiledRule.getOperations()).thenReturn(List.of(MetadataOperation.VIEW_ALL));
    when(compiledRule.getCondition()).thenReturn(condition);
    when(compiledRule.getEffect()).thenReturn(effect);
    return compiledRule;
  }

  private static JsonNode json(SearchRequest request) throws Exception {
    StringWriter writer = new StringWriter();
    try (var generator = MAPPER.jsonProvider().createGenerator(writer)) {
      request.serialize(generator, MAPPER);
    }
    return JsonUtils.readTree(writer.toString());
  }
}
