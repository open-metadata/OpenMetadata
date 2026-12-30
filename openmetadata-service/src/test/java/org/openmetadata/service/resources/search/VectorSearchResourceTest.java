package org.openmetadata.service.resources.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchRequest;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;

class VectorSearchResourceTest {

  private Authorizer mockAuthorizer;
  private SecurityContext mockSecurityContext;
  private SearchRepository mockSearchRepository;
  private VectorIndexService mockVectorService;
  private VectorSearchResource resource;

  @BeforeEach
  void setUp() {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("table", Entity.TABLE);
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("glossaryterm", Entity.GLOSSARY_TERM);
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("dataproduct", Entity.DATA_PRODUCT);
    mockAuthorizer = mock(Authorizer.class);
    mockSecurityContext = mock(SecurityContext.class);
    mockSearchRepository = mock(SearchRepository.class);
    mockVectorService = mock(VectorIndexService.class);
    resource = new VectorSearchResource(mockAuthorizer);
  }

  @Test
  void testGetFingerprintRequiresAdmin() {
    doThrow(new AuthorizationException("Forbidden"))
        .when(mockAuthorizer)
        .authorizeAdmin(mockSecurityContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);

      assertThrows(
          AuthorizationException.class,
          () -> resource.getFingerprint(mockSecurityContext, UUID.randomUUID().toString()));

      // Admin authorization is the gate: it must be invoked, and no vector work is done when it
      // fails (the search repository is never consulted for the vector service).
      verify(mockAuthorizer).authorizeAdmin(mockSecurityContext);
      verify(mockSearchRepository, never()).getVectorIndexService();
    }
  }

  @Test
  void testGetFingerprintReturnsFoundWhenFingerprintExists() {
    doNothing().when(mockAuthorizer).authorizeAdmin(mockSecurityContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.getIndexAlias()).thenReturn("table_search_index");

      String entityId = UUID.randomUUID().toString();
      when(mockVectorService.getExistingFingerprint("table_search_index", entityId))
          .thenReturn("abc123");

      Response response = resource.getFingerprint(mockSecurityContext, entityId);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    }
  }

  @Test
  void testGetFingerprintReturnsNotFoundWhenFingerprintMissing() {
    doNothing().when(mockAuthorizer).authorizeAdmin(mockSecurityContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.getIndexAlias()).thenReturn("table_search_index");

      String entityId = UUID.randomUUID().toString();
      when(mockVectorService.getExistingFingerprint("table_search_index", entityId))
          .thenReturn(null);

      Response response = resource.getFingerprint(mockSecurityContext, entityId);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    }
  }

  @Test
  void testGetFingerprintReturnsBadRequestForInvalidUuid() {
    doNothing().when(mockAuthorizer).authorizeAdmin(mockSecurityContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);

      Response response = resource.getFingerprint(mockSecurityContext, "not-a-uuid");

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    }
  }

  @Test
  void testGetFingerprintReturnsBadRequestForMissingParentId() {
    doNothing().when(mockAuthorizer).authorizeAdmin(mockSecurityContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);

      Response response = resource.getFingerprint(mockSecurityContext, null);

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    }
  }

  @Test
  void testGetFingerprintReturnsServiceUnavailableWhenDisabled() {
    doNothing().when(mockAuthorizer).authorizeAdmin(mockSecurityContext);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(false);

      Response response =
          resource.getFingerprint(mockSecurityContext, UUID.randomUUID().toString());

      assertEquals(Response.Status.SERVICE_UNAVAILABLE.getStatusCode(), response.getStatus());
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void testVectorSearchDropsDescendantTableHitWhenInheritedSchemaOwnerRevoked() {
    UUID aliceId = UUID.randomUUID();
    UUID bobId = UUID.randomUUID();
    UUID tableId = UUID.randomUUID();
    SubjectContext alice =
        new SubjectContext(new User().withId(aliceId).withName("alice").withIsAdmin(false), null);

    // Live table now inherits owner Bob after schema owner changed Alice -> Bob, while its chunk
    // still matches ALLOW isOwner() for Alice: the chunk rewrite that follows the schema change
    // runs in the background, so a query can arrive before it.
    Table liveTableOwnedByBob =
        new Table()
            .withId(tableId)
            .withName("orders")
            .withOwners(
                List.of(new EntityReference().withId(bobId).withName("bob").withType(Entity.USER)));
    EntityRepository<Table> tableRepo = mock(EntityRepository.class);
    when(tableRepo.getEntityType()).thenReturn(Entity.TABLE);
    when(tableRepo.getFields(any(String.class))).thenReturn(Fields.EMPTY_FIELDS);
    when(tableRepo.get(isNull(), anyList(), any(Fields.class), eq(Include.ALL)))
        .thenReturn(List.of(liveTableOwnedByBob));

    doAnswer(
            invocation -> {
              ResourceContextInterface ctx = invocation.getArgument(2);
              boolean ownedByAlice =
                  ctx.getOwners() != null
                      && ctx.getOwners().stream().anyMatch(o -> aliceId.equals(o.getId()));
              if (!ownedByAlice) {
                throw new AuthorizationException("Denied: inherited owner changed to Bob");
              }
              return null;
            })
        .when(mockAuthorizer)
        .authorize(eq(mockSecurityContext), any(OperationContext.class), any());

    VectorSearchRequest request = new VectorSearchRequest();
    request.query = "orders";
    request.size = 10;
    request.k = 50;
    Map<String, Object> staleChunkHit =
        Map.of("entityType", Entity.TABLE, "parentId", tableId.toString());
    VectorSearchResponse vectorResponse =
        new VectorSearchResponse(5L, List.of(staleChunkHit), 1L, false);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> authMock = mockStatic(DefaultAuthorizer.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
      authMock
          .when(() -> DefaultAuthorizer.getSubjectContext(mockSecurityContext))
          .thenReturn(alice);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.search(
              eq("orders"), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble(), any(), eq(alice)))
          .thenReturn(vectorResponse);

      Response response = resource.vectorSearchPost(mockSecurityContext, request);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
      VectorSearchResponse body = (VectorSearchResponse) response.getEntity();
      assertEquals(0, body.getHits().size(), "Stale inherited-owner chunk hit must be dropped");
      assertEquals(0L, body.getTotalHits(), "totalHits must be lowered by dropped hits");
      assertEquals(false, body.hasMore);
      verify(mockAuthorizer).authorize(eq(mockSecurityContext), any(OperationContext.class), any());
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void testVectorSearchDropsGlossaryTermAndDataProductHitsWhenParentOwnerContributesTeamDeny() {
    UUID callerId = UUID.randomUUID();
    UUID termId = UUID.randomUUID();
    UUID dataProductId = UUID.randomUUID();
    UUID allowedTableId = UUID.randomUUID();
    SubjectContext caller =
        new SubjectContext(new User().withId(callerId).withName("reader").withIsAdmin(false), null);

    GlossaryTerm term =
        new GlossaryTerm()
            .withId(termId)
            .withName("RestrictedTerm")
            .withOwners(
                List.of(
                    new EntityReference()
                        .withId(UUID.randomUUID())
                        .withName("explicitOwner")
                        .withType(Entity.USER)));
    DataProduct dataProduct =
        new DataProduct()
            .withId(dataProductId)
            .withName("RestrictedProduct")
            .withOwners(
                List.of(
                    new EntityReference()
                        .withId(UUID.randomUUID())
                        .withName("explicitOwner")
                        .withType(Entity.USER)));
    Table allowedTable = new Table().withId(allowedTableId).withName("public_orders");

    EntityRepository<GlossaryTerm> termRepo = mock(EntityRepository.class);
    when(termRepo.getEntityType()).thenReturn(Entity.GLOSSARY_TERM);
    when(termRepo.getFields(any(String.class))).thenReturn(Fields.EMPTY_FIELDS);
    when(termRepo.get(isNull(), anyList(), any(Fields.class), eq(Include.ALL)))
        .thenReturn(List.of(term));

    EntityRepository<DataProduct> dpRepo = mock(EntityRepository.class);
    when(dpRepo.getEntityType()).thenReturn(Entity.DATA_PRODUCT);
    when(dpRepo.getFields(any(String.class))).thenReturn(Fields.EMPTY_FIELDS);
    when(dpRepo.get(isNull(), anyList(), any(Fields.class), eq(Include.ALL)))
        .thenReturn(List.of(dataProduct));

    EntityRepository<Table> tableRepo = mock(EntityRepository.class);
    when(tableRepo.getEntityType()).thenReturn(Entity.TABLE);
    when(tableRepo.getFields(any(String.class))).thenReturn(Fields.EMPTY_FIELDS);
    when(tableRepo.get(isNull(), anyList(), any(Fields.class), eq(Include.ALL)))
        .thenReturn(List.of(allowedTable));

    // Canonical authorization denies the glossary term (parent Glossary owning-team deny) and the
    // data product (parent Domain owning-team deny), while allowing the table.
    doAnswer(
            invocation -> {
              OperationContext op = invocation.getArgument(1);
              if (Entity.GLOSSARY_TERM.equals(op.getResource())
                  || Entity.DATA_PRODUCT.equals(op.getResource())) {
                throw new AuthorizationException("Denied by parent owning-team policy");
              }
              return null;
            })
        .when(mockAuthorizer)
        .authorize(eq(mockSecurityContext), any(OperationContext.class), any());

    VectorSearchRequest request = new VectorSearchRequest();
    request.query = "orders";
    request.size = 10;
    request.k = 50;
    List<Map<String, Object>> hits =
        List.of(
            Map.of("entityType", Entity.GLOSSARY_TERM, "parentId", termId.toString()),
            Map.of("entityType", Entity.DATA_PRODUCT, "parentId", dataProductId.toString()),
            Map.of("entityType", Entity.TABLE, "parentId", allowedTableId.toString()));
    VectorSearchResponse vectorResponse = new VectorSearchResponse(5L, hits, 3L, false);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> authMock = mockStatic(DefaultAuthorizer.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      entityMock.when(() -> Entity.getEntityRepository(Entity.GLOSSARY_TERM)).thenReturn(termRepo);
      entityMock.when(() -> Entity.getEntityRepository(Entity.DATA_PRODUCT)).thenReturn(dpRepo);
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
      authMock
          .when(() -> DefaultAuthorizer.getSubjectContext(mockSecurityContext))
          .thenReturn(caller);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.search(
              eq("orders"), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble(), any(), eq(caller)))
          .thenReturn(vectorResponse);

      Response response = resource.vectorSearchPost(mockSecurityContext, request);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
      VectorSearchResponse body = (VectorSearchResponse) response.getEntity();
      assertEquals(1, body.getHits().size());
      assertEquals(1L, body.getTotalHits(), "totalHits must reflect the 2 dropped hits");
      assertEquals(false, body.hasMore);
      assertEquals(allowedTableId.toString(), body.getHits().getFirst().get("parentId"));
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void testVectorSearchDropsMalformedParentIdAndAdjustsTotalHitsAndHasMore() {
    UUID callerId = UUID.randomUUID();
    UUID allowedTableId = UUID.randomUUID();
    SubjectContext caller =
        new SubjectContext(new User().withId(callerId).withName("reader").withIsAdmin(false), null);

    Table allowedTable = new Table().withId(allowedTableId).withName("public_orders");
    EntityRepository<Table> tableRepo = mock(EntityRepository.class);
    when(tableRepo.getEntityType()).thenReturn(Entity.TABLE);
    when(tableRepo.getFields(any(String.class))).thenReturn(Fields.EMPTY_FIELDS);
    when(tableRepo.get(isNull(), anyList(), any(Fields.class), eq(Include.ALL)))
        .thenReturn(List.of(allowedTable));
    doNothing()
        .when(mockAuthorizer)
        .authorize(eq(mockSecurityContext), any(OperationContext.class), any());

    VectorSearchRequest request = new VectorSearchRequest();
    request.query = "orders";
    request.size = 2;
    request.k = 50;
    List<Map<String, Object>> hits =
        List.of(
            Map.of("entityType", Entity.TABLE, "parentId", "not-a-uuid"),
            Map.of("entityType", Entity.TABLE, "parentId", allowedTableId.toString()));
    // Engine reported 2 total hits and hasMore=true (stale flag): after dropping the malformed hit,
    // totalHits drops to 1 and effectiveFrom(0) + after(1) < 1 is false, so hasMore becomes false.
    VectorSearchResponse vectorResponse = new VectorSearchResponse(5L, hits, 2L, true);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> authMock = mockStatic(DefaultAuthorizer.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
      authMock
          .when(() -> DefaultAuthorizer.getSubjectContext(mockSecurityContext))
          .thenReturn(caller);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.search(
              eq("orders"), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble(), any(), eq(caller)))
          .thenReturn(vectorResponse);

      Response response = resource.vectorSearchPost(mockSecurityContext, request);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
      VectorSearchResponse body = (VectorSearchResponse) response.getEntity();
      assertEquals(1, body.getHits().size());
      assertEquals(1L, body.getTotalHits());
      assertEquals(false, body.hasMore);
      assertEquals(allowedTableId.toString(), body.getHits().getFirst().get("parentId"));
    }
  }

  @Test
  void testVectorSearchSkipsPerHitPostFilterForAdmin() {
    SubjectContext admin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);
    VectorSearchRequest request = new VectorSearchRequest();
    request.query = "orders";
    request.size = 10;
    request.k = 50;

    Map<String, Object> hit =
        Map.of("entityType", Entity.TABLE, "parentId", UUID.randomUUID().toString());
    VectorSearchResponse vectorResponse = new VectorSearchResponse(5L, List.of(hit), 1L, false);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> authMock = mockStatic(DefaultAuthorizer.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      authMock
          .when(() -> DefaultAuthorizer.getSubjectContext(mockSecurityContext))
          .thenReturn(admin);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.search(
              eq("orders"), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble(), any(), eq(admin)))
          .thenReturn(vectorResponse);

      Response response = resource.vectorSearchPost(mockSecurityContext, request);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
      VectorSearchResponse body = (VectorSearchResponse) response.getEntity();
      assertEquals(1, body.getHits().size());
      verify(mockVectorService)
          .search(eq("orders"), anyMap(), eq(10), eq(0), eq(50), anyDouble(), any(), eq(admin));
      verifyNoInteractions(mockAuthorizer);
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void testVectorSearchPreservesNullPaginationMetadataWhenLiveAuthDropsHit() {
    UUID callerId = UUID.randomUUID();
    UUID allowedTableId = UUID.randomUUID();
    SubjectContext caller =
        new SubjectContext(new User().withId(callerId).withName("reader").withIsAdmin(false), null);

    Table allowedTable = new Table().withId(allowedTableId).withName("public_orders");
    EntityRepository<Table> tableRepo = mock(EntityRepository.class);
    when(tableRepo.getEntityType()).thenReturn(Entity.TABLE);
    when(tableRepo.getFields(any(String.class))).thenReturn(Fields.EMPTY_FIELDS);
    when(tableRepo.get(isNull(), anyList(), any(Fields.class), eq(Include.ALL)))
        .thenReturn(List.of(allowedTable));
    doNothing()
        .when(mockAuthorizer)
        .authorize(eq(mockSecurityContext), any(OperationContext.class), any());

    VectorSearchRequest request = new VectorSearchRequest();
    request.query = "orders";
    request.size = 2;
    request.k = 50;
    List<Map<String, Object>> hits =
        List.of(
            Map.of("entityType", Entity.TABLE, "parentId", "not-a-uuid"),
            Map.of("entityType", Entity.TABLE, "parentId", allowedTableId.toString()));
    VectorSearchResponse vectorResponse = new VectorSearchResponse(5L, hits, null, null);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> authMock = mockStatic(DefaultAuthorizer.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepository);
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
      authMock
          .when(() -> DefaultAuthorizer.getSubjectContext(mockSecurityContext))
          .thenReturn(caller);
      when(mockSearchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      when(mockSearchRepository.getVectorIndexService()).thenReturn(mockVectorService);
      when(mockVectorService.search(
              eq("orders"), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble(), any(), eq(caller)))
          .thenReturn(vectorResponse);

      Response response = resource.vectorSearchPost(mockSecurityContext, request);

      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
      VectorSearchResponse body = (VectorSearchResponse) response.getEntity();
      assertEquals(1, body.getHits().size());
      assertEquals(allowedTableId.toString(), body.getHits().getFirst().get("parentId"));
      assertNull(body.getTotalHits(), "Unknown totalHits must stay null when hits are dropped");
      assertNull(body.hasMore, "Unknown hasMore must stay null when hits are dropped");
    }
  }
}
