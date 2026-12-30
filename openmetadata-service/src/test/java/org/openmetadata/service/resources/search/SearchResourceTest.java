package org.openmetadata.service.resources.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.UUID;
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
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CachedSearchLayer;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.SearchGateway;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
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
  void aCachedSearchPageStillAppliesTheMemoryEvidenceProjection() throws Exception {
    final SearchRepository repository = mock(SearchRepository.class);
    final CachedSearchLayer cache = mock(CachedSearchLayer.class);
    final SecurityContext securityContext = mock(SecurityContext.class);
    final SubjectContext caller =
        new SubjectContext(new User().withName("reader").withEmail("reader@example.test"), null);
    final String page =
        """
        {"hits":{"hits":[{"_source":{"entityType":"contextMemory",
          "relatedEntities":[{"type":"query","name":"projected reference"}]}}]}}
        """;
    when(cache.enabled()).thenReturn(true);
    when(cache.loadOrCompute(any(), eq("reader"), eq(CachedSearchLayer.Operation.QUERY), any()))
        .thenReturn(page);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<CacheBundle> caches = mockStatic(CacheBundle.class);
        MockedStatic<DefaultAuthorizer> auth = mockStatic(DefaultAuthorizer.class);
        MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(repository);
      caches.when(CacheBundle::getCachedSearchLayer).thenReturn(cache);
      auth.when(() -> DefaultAuthorizer.getSubjectContext(securityContext)).thenReturn(caller);
      PolicyEnforcementStubs.enforceSearch(settings, true);

      final Response response =
          new SearchResource(mock(Authorizer.class))
              .searchPost(
                  securityContext,
                  new SearchRequest().withIndex(Entity.CONTEXT_MEMORY).withFrom(0).withSize(1));

      assertEquals(200, response.getStatus());
      assertEquals(
          JsonUtils.readTree("{\"type\":\"query\"}"),
          JsonUtils.readTree(response.getEntity().toString())
              .at("/hits/hits/0/_source/relatedEntities/0"));
    }
  }

  @Test
  void searchByFieldRunsThroughTheGatewayUnderTheCallersScope() throws Exception {
    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);
    SearchGateway gateway = mock(SearchGateway.class);
    Response hits = Response.ok("{\"hits\":{\"hits\":[{\"_id\":\"allowed-table\"}]}}").build();
    when(gateway.searchByField(
            eq("name"),
            eq("*"),
            eq(Entity.TABLE),
            eq(false),
            eq(0),
            eq(10),
            eq(AccessScope.forUser(nonAdmin))))
        .thenReturn(hits);
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getSearchGateway()).thenReturn(gateway);

    SecurityContext securityContext = mock(SecurityContext.class);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> auth = mockStatic(DefaultAuthorizer.class);
        MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      auth.when(() -> DefaultAuthorizer.getSubjectContext(securityContext)).thenReturn(nonAdmin);
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(new SearchSettings().withGlobalSettings(new GlobalSettings()));
      PolicyEnforcementStubs.enforceSearch(settings, true);

      Response response =
          new SearchResource(mock(Authorizer.class))
              .searchByField(null, securityContext, "name", "*", Entity.TABLE, false, 0, 10);

      assertEquals(200, response.getStatus());
      assertTrue(String.valueOf(response.getEntity()).contains("allowed-table"));
    }
  }

  /**
   * A source URL lookup returns whole documents from every index, so what a hit names follows the
   * caller's access as on the query routes. No repository answers here, so the caller has no
   * decision on the upstream table, and its entry and the SQL it names are not returned.
   */
  @Test
  void searchBySourceUrlNamesOnlyTheLineageTheCallerCanView() throws Exception {
    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);
    String upstream = UUID.randomUUID().toString();
    String hit =
        """
        {"hits":{"hits":[{"_id":"t","_source":{"name":"t","sourceUrl":"http://x","upstreamLineage":[
          {"fromEntity":{"id":"%s","type":"table","fullyQualifiedName":"svc.db.s.hidden"},
           "sqlQueryKey":"1"}],
          "lineageSqlQueries":{"1":"select hidden_marker"}}}]}}"""
            .formatted(upstream);
    SearchGateway gateway = mock(SearchGateway.class);
    when(gateway.searchBySourceUrl(eq("http://x"), any())).thenReturn(Response.ok(hit).build());
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getSearchGateway()).thenReturn(gateway);

    SecurityContext securityContext = mock(SecurityContext.class);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> auth = mockStatic(DefaultAuthorizer.class);
        MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      auth.when(() -> DefaultAuthorizer.getSubjectContext(securityContext)).thenReturn(nonAdmin);
      PolicyEnforcementStubs.enforceSearch(settings, true);

      Response response =
          new SearchResource(mock(Authorizer.class))
              .searchBySourceUrl(null, securityContext, "http://x");

      String body = String.valueOf(response.getEntity());
      assertEquals(200, response.getStatus());
      assertTrue(body.contains("\"name\":\"t\""), body);
      assertFalse(body.contains(upstream), body);
      assertFalse(body.contains("hidden_marker"), body);
    }
  }
}
