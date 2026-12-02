package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.transport.ElasticsearchTransport;
import java.io.StringWriter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class ElasticSearchFieldQueryTest {
  private final AtomicReference<SearchRequest> request = new AtomicReference<>();
  private final JacksonJsonpMapper mapper = new JacksonJsonpMapper();
  private MockedStatic<Entity> entity;
  private ElasticSearchSearchManager manager;
  private ElasticsearchClient client;

  @BeforeEach
  void setUp() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(Entity.TABLE)).thenReturn("table_search_index");
    entity = mockStatic(Entity.class);
    entity.when(Entity::getSearchRepository).thenReturn(repository);
    ElasticsearchTransport transport = mock(ElasticsearchTransport.class);
    when(transport.jsonpMapper()).thenReturn(mapper);
    client = mock(ElasticsearchClient.class);
    when(client._transport()).thenReturn(transport);
    when(client.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            invocation -> {
              request.set(invocation.getArgument(0));
              return SearchResponse.of(
                  response ->
                      response
                          .took(1)
                          .timedOut(false)
                          .shards(shards -> shards.total(1).successful(1).failed(0))
                          .hits(hits -> hits.hits(List.of())));
            });
    manager = new ElasticSearchSearchManager(client, null, "", null);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void legacyFieldQueriesKeepEngineDefaultsAndCaseSensitiveMatching() throws Exception {
    manager
        .searchByField(
            "name", "Orders*", Entity.TABLE, false, 10, 5, AccessScope.system("test-field-lookup"))
        .close();

    assertEquals(List.of("table_search_index"), request.get().index());
    assertEquals(10, request.get().from());
    assertEquals(5, request.get().size());
    assertNull(request.get().trackTotalHits());
    assertTrue(request.get().sort().isEmpty());
    assertNull(requestJson().findValue("case_insensitive"));
    assertTrue(requestJson().toString().contains(Entity.CONTEXT_MEMORY));
  }

  @Test
  void sceneFieldQueriesApplyProjectionExistsAndDisabledHitCounting() throws Exception {
    manager
        .searchByFieldWithOptions(
            "name",
            "Orders*",
            Entity.TABLE,
            false,
            0,
            5,
            List.of("id"),
            "lineage",
            false,
            AccessScope.system("unit-test"))
        .close();

    assertFalse(request.get().trackTotalHits().enabled());
    assertEquals(List.of("id"), request.get().source().filter().includes());
    // The visibility filter carries an exists clause of its own, so the projection's is found
    // by its field rather than by position.
    assertTrue(
        requestJson().findValues("exists").stream()
            .anyMatch(node -> "lineage".equals(node.path("field").asText())));
    assertTrue(requestJson().findValue("case_insensitive").asBoolean());
    assertEquals(1, request.get().sort().size());
    assertTrue(requestJson().toString().contains(Entity.CONTEXT_MEMORY));
    assertTrue(requestJson().toString().contains("\"Entity\""));
  }

  @Test
  void sceneTermQueriesPreserveLiteralValuesAndCanCountHits() throws Exception {
    manager
        .searchByTerms(
            "id",
            List.of("literal*", "literal?"),
            Entity.TABLE,
            true,
            0,
            5,
            List.of(),
            true,
            AccessScope.system("unit-test"))
        .close();

    assertTrue(request.get().trackTotalHits().enabled());
    assertNull(request.get().source());
    assertTrue(requestJson().toString().contains(Entity.CONTEXT_MEMORY));
    assertTrue(requestJson().toString().contains("\"Entity\""));
    // The visibility filter also uses a terms clause, so the caller's is found by its field.
    JsonNode idTerms =
        requestJson().findValues("terms").stream()
            .filter(node -> node.has("id"))
            .findFirst()
            .orElseThrow();
    assertEquals(
        List.of("literal*", "literal?"), JsonUtils.convertValue(idTerms.path("id"), List.class));
  }

  /**
   * The field query is built outside the request builder, so it has to add the caller's search
   * access policies itself; without them a denied caller reads documents the listing hides.
   */
  @Test
  void offsetPageWithUnresolvedPolicyMatchesNothing() throws Exception {
    SubjectContext reader = mock(SubjectContext.class);
    ElasticSearchSearchManager restricted =
        new ElasticSearchSearchManager(client, mock(RBACConditionEvaluator.class), "", null);
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(
              new SearchSettings()
                  .withGlobalSettings(new GlobalSettings().withEnableAccessControl(true)));
      restricted.listWithOffset(
          null,
          10,
          0,
          Entity.TABLE,
          new SearchSortFilter(null, null, null, null),
          null,
          null,
          AccessScope.forUser(reader),
          List.of());
      assertTrue(requestJson().path("query").findValue("match_none") != null);
    }
  }

  @Test
  void fieldQueriesCarryTheCallersAccessPolicies() throws Exception {
    SubjectContext caller = mock(SubjectContext.class);
    ElasticQueryBuilder policies = mock(ElasticQueryBuilder.class);
    when(policies.buildV2())
        .thenReturn(Query.of(q -> q.term(t -> t.field("owners.id").value("caller-policy"))));
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.evaluateConditions(caller)).thenReturn(policies);
    ElasticSearchSearchManager policyAware =
        new ElasticSearchSearchManager(client, evaluator, "", null);

    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(
              new SearchSettings()
                  .withGlobalSettings(new GlobalSettings().withEnableAccessControl(true)));
      policyAware
          .searchByField("name", "Orders*", Entity.TABLE, false, 0, 5, AccessScope.forUser(caller))
          .close();
    }

    assertTrue(requestJson().toString().contains("caller-policy"));
  }

  @Test
  void scopedSceneFieldAndTermsQueriesEnforceRbacPrivateFieldsMemoryAndAuditReportVisibility()
      throws Exception {
    SearchRepository repository = Entity.getSearchRepository();
    when(repository.getIndexOrAliasName(Entity.USER)).thenReturn("user_search_index");
    when(repository.getIndexOrAliasName("user_search_index")).thenReturn("user_search_index");
    when(repository.getIndexMapping(Entity.USER))
        .thenReturn(IndexMapping.builder().indexName("user_search_index").alias("user").build());

    UUID callerId = UUID.randomUUID();
    SubjectContext nonAdmin =
        new SubjectContext(new User().withId(callerId).withName("alice").withIsAdmin(false), null);
    SubjectContext admin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);

    ElasticQueryBuilder policies = mock(ElasticQueryBuilder.class);
    when(policies.buildV2())
        .thenReturn(Query.of(q -> q.term(t -> t.field("owners.id").value("scoped-policy"))));
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.evaluateConditions(nonAdmin)).thenReturn(policies);
    ElasticSearchSearchManager policyAware =
        new ElasticSearchSearchManager(client, evaluator, "", null);

    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(
              new SearchSettings()
                  .withGlobalSettings(new GlobalSettings().withEnableAccessControl(true)));

      // 1. Null scope fails closed
      assertThrows(
          NullPointerException.class,
          () ->
              policyAware.searchByFieldWithOptions(
                  "name", "alice*", Entity.USER, false, 0, 5, List.of("id"), null, true, null));
      assertThrows(
          NullPointerException.class,
          () ->
              policyAware.searchByTerms(
                  "id", List.of("u1"), Entity.USER, false, 0, 5, List.of(), true, null));

      // 1b. Direct manager calls with non-admin AccessScope refuse private field references
      // before querying Elasticsearch (even when bypassing ScopedSearchClient)
      request.set(null);
      assertThrows(
          SearchException.class,
          () ->
              policyAware.searchByFieldWithOptions(
                  "email",
                  "a*",
                  Entity.USER,
                  false,
                  0,
                  5,
                  List.of("id"),
                  null,
                  true,
                  AccessScope.forUser(nonAdmin)));
      assertThrows(
          SearchException.class,
          () ->
              policyAware.searchByFieldWithOptions(
                  "name",
                  "a*",
                  Entity.USER,
                  false,
                  0,
                  5,
                  List.of("id"),
                  "email",
                  true,
                  AccessScope.forUser(nonAdmin)));
      assertThrows(
          SearchException.class,
          () ->
              policyAware.searchByTerms(
                  "email",
                  List.of("a@b.com"),
                  Entity.USER,
                  false,
                  0,
                  5,
                  List.of(),
                  true,
                  AccessScope.forUser(nonAdmin)));
      assertNull(
          request.get(), "Private field rejection must happen before querying Elasticsearch");

      // 2. Non-admin searchByFieldWithOptions: policy injected, email excluded, requester
      // audit-report visibility preserved (not overwritten by anonymous exclusion)
      policyAware
          .searchByFieldWithOptions(
              "name",
              "alice*",
              Entity.USER,
              false,
              0,
              5,
              List.of("id"),
              null,
              true,
              AccessScope.forUser(nonAdmin))
          .close();
      String nonAdminFieldJson = requestJson().toString();
      assertTrue(nonAdminFieldJson.contains("scoped-policy"));
      assertTrue(nonAdminFieldJson.contains(Entity.CONTEXT_MEMORY));
      assertTrue(nonAdminFieldJson.contains(callerId.toString()));
      assertEquals(List.of("email"), request.get().source().filter().excludes());

      // 3. Non-admin searchByTerms: policy injected and email excluded
      policyAware
          .searchByTerms(
              "id",
              List.of("u1"),
              Entity.USER,
              false,
              0,
              5,
              List.of(),
              true,
              AccessScope.forUser(nonAdmin))
          .close();
      String nonAdminTermsJson = requestJson().toString();
      assertTrue(nonAdminTermsJson.contains("scoped-policy"));
      assertTrue(nonAdminTermsJson.contains(callerId.toString()));
      assertEquals(List.of("email"), request.get().source().filter().excludes());

      // 4. Admin searchByTerms: no policy clause, no email exclusion, audit reports NOT hidden
      policyAware
          .searchByTerms(
              "id",
              List.of("r1"),
              Entity.TABLE,
              false,
              0,
              5,
              List.of(),
              true,
              AccessScope.forUser(admin))
          .close();
      String adminJson = requestJson().toString();
      assertFalse(adminJson.contains("scoped-policy"));
      assertFalse(
          adminJson.contains(Entity.AUDIT_REPORT),
          "Admin scoped lookup must not inherit anonymous audit-report exclusion: " + adminJson);

      // 5. System scope omits user RBAC policy clause
      policyAware
          .searchByTerms(
              "id",
              List.of("t1"),
              Entity.TABLE,
              false,
              0,
              5,
              List.of(),
              true,
              AccessScope.system("unit-test"))
          .close();
      assertFalse(requestJson().toString().contains("scoped-policy"));

      // 6. When enableAccessControl=false, RBAC policy clause is skipped per setting, while
      // private-field refusal, _source email exclusion, audit-report and memory visibility still
      // enforce for non-admin AccessScope.User
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(
              new SearchSettings()
                  .withGlobalSettings(new GlobalSettings().withEnableAccessControl(false)));
      assertThrows(
          SearchException.class,
          () ->
              policyAware.searchByTerms(
                  "email",
                  List.of("a@b.com"),
                  Entity.USER,
                  false,
                  0,
                  5,
                  List.of(),
                  true,
                  AccessScope.forUser(nonAdmin)));
      policyAware
          .searchByTerms(
              "id",
              List.of("u1"),
              Entity.USER,
              false,
              0,
              5,
              List.of(),
              true,
              AccessScope.forUser(nonAdmin))
          .close();
      String aclOffJson = requestJson().toString();
      assertFalse(aclOffJson.contains("scoped-policy"));
      assertTrue(aclOffJson.contains(callerId.toString()));
      assertEquals(List.of("email"), request.get().source().filter().excludes());
    }
  }

  private JsonNode requestJson() throws Exception {
    StringWriter writer = new StringWriter();
    try (var generator = mapper.jsonProvider().createGenerator(writer)) {
      request.get().serialize(generator, mapper);
    }
    return JsonUtils.readTree(writer.toString());
  }
}
