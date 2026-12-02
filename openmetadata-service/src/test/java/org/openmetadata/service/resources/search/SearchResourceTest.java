package org.openmetadata.service.resources.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.Hit;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.transport.ElasticsearchTransport;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.PreviewSearchRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.ScopedSearchClient;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchSearchManager;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class SearchResourceTest {

  @Test
  void previewSearchRequiresAdminBeforeSearching() {
    SearchRepository searchRepository = mock(SearchRepository.class);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      Authorizer authorizer = mock(Authorizer.class);
      doThrow(new AuthorizationException("not admin"))
          .when(authorizer)
          .authorizeAdmin(any(SecurityContext.class));
      SearchResource resource = new SearchResource(authorizer);
      PreviewSearchRequest request =
          new PreviewSearchRequest().withQuery("*").withIndex("table").withFrom(0).withSize(10);

      assertThrows(
          AuthorizationException.class,
          () -> resource.previewSearch(mock(SecurityContext.class), request));
      verifyNoInteractions(searchRepository);
    }
  }

  @ParameterizedTest
  @CsvSource({"-25, 25, from", "0, -1, size", ", -1, size"})
  void previewSearchRejectsNegativePaginationWithoutSearching(
      Integer from, Integer size, String rejectedField) {
    SearchRepository searchRepository = mock(SearchRepository.class);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      SearchResource resource = new SearchResource(mock(Authorizer.class));
      PreviewSearchRequest request =
          new PreviewSearchRequest()
              .withQuery("*")
              .withIndex("table")
              .withFrom(from)
              .withSize(size);

      BadRequestException error =
          assertThrows(
              BadRequestException.class,
              () -> resource.previewSearch(mock(SecurityContext.class), request));

      assertEquals(rejectedField + " must be greater than or equal to 0", error.getMessage());
      verifyNoInteractions(searchRepository);
    }
  }

  @ParameterizedTest
  @CsvSource({"-25, 25, from", "0, -1, size", ", -1, size"})
  void searchPostRejectsNegativePaginationWithoutSearching(
      final Integer from, final Integer size, final String rejectedField) {
    final SearchRepository searchRepository = mock(SearchRepository.class);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      final SearchResource resource = new SearchResource(mock(Authorizer.class));
      final SearchRequest request =
          new SearchRequest().withQuery("*").withIndex("table").withFrom(from).withSize(size);

      final BadRequestException error =
          assertThrows(
              BadRequestException.class,
              () -> resource.searchPost(mock(SecurityContext.class), request));

      assertEquals(rejectedField + " must be greater than or equal to 0", error.getMessage());
      verifyNoInteractions(searchRepository);
    }
  }

  @Test
  void searchByFieldRoutesThroughAccessScopeInjectsPolicyAndOmitsDeniedAssets() throws Exception {
    UUID allowedOwnerId = UUID.randomUUID();
    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(allowedOwnerId).withName("alice").withIsAdmin(false), null);

    JacksonJsonpMapper mapper = new JacksonJsonpMapper();
    ElasticsearchTransport transport = mock(ElasticsearchTransport.class);
    when(transport.jsonpMapper()).thenReturn(mapper);
    ElasticsearchClient esClient = mock(ElasticsearchClient.class);
    when(esClient._transport()).thenReturn(transport);

    AtomicReference<es.co.elastic.clients.elasticsearch.core.SearchRequest> captured =
        new AtomicReference<>();
    when(esClient.search(
            any(es.co.elastic.clients.elasticsearch.core.SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            inv -> {
              es.co.elastic.clients.elasticsearch.core.SearchRequest req = inv.getArgument(0);
              captured.set(req);
              StringWriter sw = new StringWriter();
              try (var gen = mapper.jsonProvider().createGenerator(sw)) {
                req.serialize(gen, mapper);
              }
              JsonNode requestJson = JsonUtils.readTree(sw.toString());
              boolean policyPresent =
                  requestJson.findValues("owners.id").stream()
                      .anyMatch(
                          node -> allowedOwnerId.toString().equals(node.path("value").asText()));
              List<Hit<JsonData>> hits =
                  policyPresent
                      ? List.of(
                          Hit.<JsonData>of(
                              h ->
                                  h.index("table_search_index")
                                      .id("allowed-table")
                                      .source(
                                          JsonData.of(
                                              Map.of(
                                                  "id",
                                                  "allowed-table",
                                                  "name",
                                                  "orders",
                                                  "entityType",
                                                  Entity.TABLE)))))
                      : List.of(
                          Hit.<JsonData>of(
                              h ->
                                  h.index("table_search_index")
                                      .id("allowed-table")
                                      .source(
                                          JsonData.of(
                                              Map.of(
                                                  "id",
                                                  "allowed-table",
                                                  "name",
                                                  "orders",
                                                  "entityType",
                                                  Entity.TABLE)))),
                          Hit.<JsonData>of(
                              h ->
                                  h.index("table_search_index")
                                      .id("denied-payroll")
                                      .source(
                                          JsonData.of(
                                              Map.of(
                                                  "id",
                                                  "denied-payroll",
                                                  "name",
                                                  "payroll",
                                                  "entityType",
                                                  Entity.TABLE)))));
              return SearchResponse.<JsonData>of(
                  r ->
                      r.took(1)
                          .timedOut(false)
                          .shards(s -> s.total(1).successful(1).failed(0))
                          .hits(h -> h.hits(hits)));
            });

    ElasticQueryBuilder policy = mock(ElasticQueryBuilder.class);
    when(policy.buildV2())
        .thenReturn(
            Query.of(q -> q.term(t -> t.field("owners.id").value(allowedOwnerId.toString()))));
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.evaluateConditions(nonAdmin)).thenReturn(policy);
    ElasticSearchSearchManager manager =
        new ElasticSearchSearchManager(esClient, evaluator, "", null);

    SearchClient searchClient = mock(SearchClient.class);
    when(searchClient.searchByField(
            eq("name"),
            eq("*"),
            eq(Entity.TABLE),
            eq(false),
            eq(0),
            eq(10),
            eq(AccessScope.forUser(nonAdmin))))
        .thenAnswer(
            inv ->
                manager.searchByField(
                    inv.getArgument(0),
                    inv.getArgument(1),
                    inv.getArgument(2),
                    inv.getArgument(3),
                    inv.getArgument(4),
                    inv.getArgument(5),
                    inv.getArgument(6)));

    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getIndexOrAliasName(Entity.TABLE)).thenReturn("table_search_index");
    when(searchRepository.forScope(any(AccessScope.class)))
        .thenAnswer(inv -> new ScopedSearchClient(searchClient, inv.getArgument(0)));

    SecurityContext securityContext = mock(SecurityContext.class);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> auth = mockStatic(DefaultAuthorizer.class);
        MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      auth.when(() -> DefaultAuthorizer.getSubjectContext(securityContext)).thenReturn(nonAdmin);
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(
              new SearchSettings()
                  .withGlobalSettings(new GlobalSettings().withEnableAccessControl(true)));

      SearchResource resource = new SearchResource(mock(Authorizer.class));
      Response response =
          resource.searchByField(null, securityContext, "name", "*", Entity.TABLE, false, 0, 10);

      assertEquals(200, response.getStatus());
      assertNotNull(captured.get(), "Search request must reach Elasticsearch");
      StringWriter serialized = new StringWriter();
      try (var gen = mapper.jsonProvider().createGenerator(serialized)) {
        captured.get().serialize(gen, mapper);
      }
      JsonNode sentJson = JsonUtils.readTree(serialized.toString());
      assertTrue(
          sentJson.findValues("owners.id").stream()
              .anyMatch(node -> allowedOwnerId.toString().equals(node.path("value").asText())),
          "Expected owners.id RBAC policy clause in serialized request: " + sentJson);
      String body = String.valueOf(response.getEntity());
      assertTrue(body.contains("allowed-table"), body);
      assertFalse(body.contains("denied-payroll"), "Denied asset must be absent: " + body);
    }
  }
}
