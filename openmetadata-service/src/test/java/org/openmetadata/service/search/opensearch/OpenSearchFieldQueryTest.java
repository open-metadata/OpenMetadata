package org.openmetadata.service.search.opensearch;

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
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import os.org.opensearch.client.json.JsonData;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.opensearch._types.FieldValue;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;
import os.org.opensearch.client.opensearch.core.SearchRequest;
import os.org.opensearch.client.opensearch.core.SearchResponse;

class OpenSearchFieldQueryTest {
  private final AtomicReference<SearchRequest> request = new AtomicReference<>();
  private MockedStatic<Entity> entity;
  private OpenSearchSearchManager manager;
  private OpenSearchClient client;

  @BeforeEach
  void setUp() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(Entity.TABLE)).thenReturn("table_search_index");
    entity = mockStatic(Entity.class);
    entity.when(Entity::getSearchRepository).thenReturn(repository);
    client = mock(OpenSearchClient.class);
    when(client.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            invocation -> {
              request.set(invocation.getArgument(0));
              return new SearchResponse.Builder<JsonData>()
                  .took(1)
                  .timedOut(false)
                  .shards(shards -> shards.total(1).successful(1).failed(0))
                  .hits(hits -> hits.hits(List.of()))
                  .build();
            });
    manager = new OpenSearchSearchManager(client, null, "", null);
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
    OpenSearchSearchManager restricted =
        new OpenSearchSearchManager(client, mock(RBACConditionEvaluator.class), "", null);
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
    OpenSearchQueryBuilder policies = mock(OpenSearchQueryBuilder.class);
    when(policies.buildV2())
        .thenReturn(
            Query.of(q -> q.term(t -> t.field("owners.id").value(FieldValue.of("caller-policy")))));
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.evaluateConditions(caller)).thenReturn(policies);
    OpenSearchSearchManager policyAware = new OpenSearchSearchManager(client, evaluator, "", null);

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

    OpenSearchQueryBuilder policies = mock(OpenSearchQueryBuilder.class);
    when(policies.buildV2())
        .thenReturn(
            Query.of(q -> q.term(t -> t.field("owners.id").value(FieldValue.of("scoped-policy")))));
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.evaluateConditions(nonAdmin)).thenReturn(policies);
    OpenSearchSearchManager policyAware = new OpenSearchSearchManager(client, evaluator, "", null);

    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(
              new SearchSettings()
                  .withGlobalSettings(new GlobalSettings().withEnableAccessControl(true)));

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
      assertNull(request.get(), "Private field rejection must happen before querying OpenSearch");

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
    return JsonUtils.readTree(request.get().toJsonString());
  }
}
