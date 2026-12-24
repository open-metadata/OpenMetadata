package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;

import com.nimbusds.jose.util.Pair;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.Hit;
import es.co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import es.co.elastic.clients.json.JsonData;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.InMemoryCacheProvider;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.lineage.LineageGraphConfiguration;
import org.openmetadata.service.search.lineage.LineageQueryContext;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.lineage.MissingLineageEntityException;
import org.openmetadata.service.search.lineage.RedisLineageGraphCache;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.LineageUtil;

@ExtendWith(MockitoExtension.class)
class ESLineageGraphBuilderTest {
  private static final String NODE_LEVEL_QUERY_FILTER =
      "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"name\":\"lineage-node\"}}]}}}";

  @Mock private ElasticsearchClient esClient;
  @Mock private SearchResponse<JsonData> searchResponse;
  @Mock private HitsMetadata<JsonData> hitsMetadata;
  @Mock private SearchRepository searchRepository;

  private static final String ROOT_FQN = "service.database.schema.root_table";
  private static final String UPSTREAM_FQN = "service.database.schema.upstream_table";
  private static final String DOWNSTREAM_FQN = "service.database.schema.downstream_table";

  private void stubEsUtilsGetSearchRequest(MockedStatic<EsUtils> esUtilsMock) {
    SearchRequest mockRequest = SearchRequest.of(b -> b.index("test_index"));
    esUtilsMock
        .when(
            () ->
                EsUtils.getSearchRequest(
                    nullable(LineageDirection.class),
                    anyString(),
                    any(),
                    any(),
                    any(),
                    anyInt(),
                    anyInt(),
                    any(),
                    any(),
                    any()))
        .thenReturn(mockRequest);
  }

  private void stubEsClientSearch() throws IOException {
    when(esClient.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
    when(searchResponse.hits()).thenReturn(hitsMetadata);
  }

  @Test
  void searchLineageByEntityCount_missingRootReturns404() throws IOException {
    try (final MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubRootRepository(entity);
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of());

      final EntityNotFoundException error =
          assertThrows(EntityNotFoundException.class, this::fetchRootPage);

      assertEquals(404, error.getResponse().getStatus());
      assertTrue(error.getMessage().contains(ROOT_FQN));
    }
  }

  @Test
  void searchLineageByEntityCount_timedOutRootSearchRemains500() throws IOException {
    try (final MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubRootRepository(entity);
      final SearchResponse<JsonData> timeout =
          new SearchResponse.Builder<JsonData>()
              .took(1)
              .timedOut(true)
              .shards(shards -> shards.total(1).successful(1).failed(0))
              .hits(hits -> hits.hits(List.of()))
              .build();
      when(esClient.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(timeout);

      final SearchException error = assertThrows(SearchException.class, this::fetchRootPage);

      assertEquals(500, error.getResponse().getStatus());
      assertFalse(error instanceof MissingLineageEntityException);
    }
  }

  private void stubRootRepository(final MockedStatic<Entity> entity) {
    entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
    when(searchRepository.getIndexOrAliasName(GLOBAL_SEARCH_ALIAS)).thenReturn("global_search");
  }

  private SearchLineageResult fetchRootPage() throws IOException {
    return fetchRootPage(null);
  }

  private SearchLineageResult fetchRootPage(UUID rootId) throws IOException {
    return new ESLineageGraphBuilder(esClient)
        .searchLineageByEntityCount(
            new EntityCountLineageRequest()
                .withFqn(ROOT_FQN)
                .withRootId(rootId)
                .withDirection(LineageDirection.DOWNSTREAM)
                .withNodeDepth(0)
                .withIncludeSourceFields(Set.of()));
  }

  @Test
  void searchLineageByEntityCount_rootIdIndexedUnderAnotherFqnReturns404() throws IOException {
    try (final MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubRootRepository(entity);
      stubEsClientSearch();
      UUID rootId = UUID.randomUUID();
      Hit<JsonData> renamed =
          sourceHit(
              Map.of(
                  "id", rootId.toString(),
                  "entityType", "table",
                  "fullyQualifiedName", "service.database.schema.renamed_table"));
      when(hitsMetadata.hits()).thenReturn(List.of(renamed));

      final EntityNotFoundException error =
          assertThrows(EntityNotFoundException.class, () -> fetchRootPage(rootId));

      assertEquals(404, error.getResponse().getStatus());
      assertTrue(error.getMessage().contains(ROOT_FQN));
    }
  }

  @Test
  void searchLineage_missingRootIsLookedUpOnceAndNotRetriedOnTheLegacyPath() throws IOException {
    try (final MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubRootRepository(entity);
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of());

      assertThrows(
          EntityNotFoundException.class,
          () ->
              new ESLineageGraphBuilder(esClient)
                  .searchLineage(
                      new org.openmetadata.schema.api.lineage.SearchLineageRequest()
                          .withFqn(ROOT_FQN)
                          .withUpstreamDepth(0)
                          .withDownstreamDepth(0)
                          .withIncludeDeleted(false)
                          .withIncludeSourceFields(Set.of())
                          .withIsConnectedVia(false)));

      verify(esClient, times(1)).search(any(SearchRequest.class), eq(JsonData.class));
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void estimateGraphSize_withRootIdCountsTheFanoutOfTheRootById() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(utilsMock);
      stubEsClientSearch();
      UUID rootId = UUID.randomUUID();

      new ESLineageGraphBuilder(esClient)
          .estimateGraphSize(
              LineageQueryContext.builder()
                  .request(
                      new org.openmetadata.schema.api.lineage.SearchLineageRequest()
                          .withFqn(ROOT_FQN)
                          .withRootId(rootId)
                          .withUpstreamDepth(0)
                          .withDownstreamDepth(1))
                  .build());

      ArgumentCaptor<Map<String, Set<String>>> keys = ArgumentCaptor.forClass(Map.class);
      utilsMock.verify(
          () ->
              EsUtils.getSearchRequest(
                  eq(LineageDirection.DOWNSTREAM),
                  anyString(),
                  any(),
                  any(),
                  keys.capture(),
                  anyInt(),
                  anyInt(),
                  any(),
                  any(),
                  any()));
      assertEquals(
          Map.of("upstreamLineage.fromEntity.id.keyword", Set.of(rootId.toString())),
          keys.getValue());
    }
  }

  private static Hit<JsonData> sourceHit(Map<String, Object> doc) {
    JsonData json = Mockito.mock(JsonData.class);
    when(json.toJson())
        .thenReturn(
            jakarta.json.Json.createReader(new java.io.StringReader(JsonUtils.pojoToJson(doc)))
                .readValue());
    @SuppressWarnings("unchecked")
    Hit<JsonData> hit = Mockito.mock(Hit.class);
    when(hit.source()).thenReturn(json);
    return hit;
  }

  @Test
  void getLineagePaginationInfo_withNodeFilter_callsFilteredDepthCounts() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of());

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      LineagePaginationInfo result =
          builder.getLineagePaginationInfo(ROOT_FQN, 2, 2, NODE_LEVEL_QUERY_FILTER, false, "table");

      assertNotNull(result);
      assertEquals(1, result.getTotalUpstreamEntities());
      assertEquals(1, result.getTotalDownstreamEntities());
      assertNotNull(result.getUpstreamDepthInfo());
      assertNotNull(result.getDownstreamDepthInfo());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void getLineagePaginationInfo_withNodeFilter_returnsFilteredCounts() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Hit<JsonData> mockHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      JsonData mockJsonData = Mockito.mock(JsonData.class);
      when(mockHit.source()).thenReturn(mockJsonData);

      Map<String, Object> upstreamDoc = new HashMap<>();
      upstreamDoc.put("fullyQualifiedName", UPSTREAM_FQN);
      upstreamDoc.put("entityType", "table");

      esUtilsMock.when(() -> EsUtils.jsonDataToMap(any(JsonData.class))).thenReturn(upstreamDoc);

      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of(mockHit), List.of());

      Map<String, Object> matchingResult = new HashMap<>();
      matchingResult.put(UPSTREAM_FQN, upstreamDoc);

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntitiesByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      anySet(),
                      anyInt(),
                      anyInt(),
                      anyList(),
                      anyString()))
          .thenReturn(matchingResult);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);
      LineagePaginationInfo result =
          builder.getLineagePaginationInfo(ROOT_FQN, 1, 0, NODE_LEVEL_QUERY_FILTER, false, "table");

      assertNotNull(result);
      assertTrue(result.getTotalUpstreamEntities() >= 1);
      assertNotNull(result.getUpstreamDepthInfo());
      assertFalse(result.getUpstreamDepthInfo().isEmpty());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_withQueryFilter_exercisesFilteredPath() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc = new HashMap<>();
      rootDoc.put("id", java.util.UUID.randomUUID().toString());
      rootDoc.put("fullyQualifiedName", ROOT_FQN);
      rootDoc.put("entityType", "table");

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      Hit<JsonData> mockHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      JsonData mockJsonData = Mockito.mock(JsonData.class);
      when(mockHit.source()).thenReturn(mockJsonData);

      Map<String, Object> downstreamDoc = new HashMap<>();
      downstreamDoc.put("fullyQualifiedName", DOWNSTREAM_FQN);
      downstreamDoc.put("entityType", "table");
      downstreamDoc.put("id", java.util.UUID.randomUUID().toString());

      esUtilsMock.when(() -> EsUtils.jsonDataToMap(any(JsonData.class))).thenReturn(downstreamDoc);

      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of(mockHit), List.of());

      Map<String, Object> matchingDocs = new HashMap<>();
      matchingDocs.put(DOWNSTREAM_FQN, downstreamDoc);

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntitiesByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      anySet(),
                      anyInt(),
                      anyInt(),
                      anyList(),
                      anyString()))
          .thenReturn(matchingDocs);

      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.DOWNSTREAM)
              .withMaxDepth(2)
              .withQueryFilter(NODE_LEVEL_QUERY_FILTER)
              .withIncludeDeleted(false)
              .withFrom(0)
              .withSize(50)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertNotNull(result);
      assertNotNull(result.getNodes());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_withQueryFilter_upstreamNegatesDepth() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc = new HashMap<>();
      rootDoc.put("id", java.util.UUID.randomUUID().toString());
      rootDoc.put("fullyQualifiedName", ROOT_FQN);
      rootDoc.put("entityType", "table");

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      Hit<JsonData> mockHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      JsonData mockJsonData = Mockito.mock(JsonData.class);
      when(mockHit.source()).thenReturn(mockJsonData);

      Map<String, Object> upstreamDoc = new HashMap<>();
      upstreamDoc.put("id", java.util.UUID.randomUUID().toString());
      upstreamDoc.put("fullyQualifiedName", UPSTREAM_FQN);
      upstreamDoc.put("entityType", "table");

      esUtilsMock.when(() -> EsUtils.jsonDataToMap(any(JsonData.class))).thenReturn(upstreamDoc);

      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of(mockHit), List.of());

      Map<String, Object> matchingDocs = new HashMap<>();
      matchingDocs.put(UPSTREAM_FQN, upstreamDoc);

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntitiesByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      anySet(),
                      anyInt(),
                      anyInt(),
                      anyList(),
                      anyString()))
          .thenReturn(matchingDocs);

      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.UPSTREAM)
              .withMaxDepth(2)
              .withQueryFilter(NODE_LEVEL_QUERY_FILTER)
              .withIncludeDeleted(false)
              .withFrom(0)
              .withSize(50)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertNotNull(result);
      assertNotNull(result.getNodes());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void executeInMemory_withDirectionalRequestOnlyReturnsRequestedDirection() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc =
          entityDoc(ROOT_FQN, List.of(lineageEdge(UPSTREAM_FQN, ROOT_FQN)));
      Map<String, Object> upstreamDoc = entityDoc(UPSTREAM_FQN, List.of());

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      JsonData rootJson = Mockito.mock(JsonData.class);
      JsonData upstreamJson = Mockito.mock(JsonData.class);

      Hit<JsonData> rootHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      Hit<JsonData> upstreamHit = (Hit<JsonData>) Mockito.mock(Hit.class);

      when(rootHit.source()).thenReturn(rootJson);
      when(upstreamHit.source()).thenReturn(upstreamJson);

      SearchResponse<JsonData> rootTraversalResponse = Mockito.mock(SearchResponse.class);
      SearchResponse<JsonData> upstreamTraversalResponse = Mockito.mock(SearchResponse.class);
      HitsMetadata<JsonData> rootTraversalHits = Mockito.mock(HitsMetadata.class);
      HitsMetadata<JsonData> upstreamTraversalHits = Mockito.mock(HitsMetadata.class);

      when(rootTraversalResponse.hits()).thenReturn(rootTraversalHits);
      when(upstreamTraversalResponse.hits()).thenReturn(upstreamTraversalHits);
      when(rootTraversalHits.hits()).thenReturn(List.of(rootHit));
      when(upstreamTraversalHits.hits()).thenReturn(List.of(upstreamHit));

      when(esClient.search(any(SearchRequest.class), eq(JsonData.class)))
          .thenReturn(rootTraversalResponse, upstreamTraversalResponse);

      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(
              invocation -> {
                JsonData jsonData = invocation.getArgument(0);
                if (jsonData == rootJson) {
                  return rootDoc;
                }
                if (jsonData == upstreamJson) {
                  return upstreamDoc;
                }

                return Map.of();
              });

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);
      SearchLineageResult result =
          builder.executeInMemory(
              LineageQueryContext.builder()
                  .request(
                      new org.openmetadata.schema.api.lineage.SearchLineageRequest()
                          .withFqn(ROOT_FQN)
                          .withDirection(LineageDirection.UPSTREAM)
                          .withUpstreamDepth(1)
                          .withDownstreamDepth(1)
                          .withIncludeDeleted(false)
                          .withIncludeSourceFields(Set.of())
                          .withIsConnectedVia(false))
                  .estimatedNodeCount(2)
                  .build(),
              1000);

      assertTrue(result.getNodes().containsKey(ROOT_FQN));
      assertTrue(result.getNodes().containsKey(UPSTREAM_FQN));
      assertFalse(result.getNodes().containsKey(DOWNSTREAM_FQN));
      assertTrue(result.getUpstreamEdges().containsKey(UPSTREAM_FQN + "->" + ROOT_FQN));
      assertTrue(result.getDownstreamEdges().isEmpty());
      verify(esClient, times(2)).search(any(SearchRequest.class), eq(JsonData.class));
    }
  }

  private static final String PARENT_A = "service.database.schema.parent_a";
  private static final String PARENT_B = "service.database.schema.parent_b";
  private static final String GRANDPARENT_A = "service.database.schema.grandparent_a";
  private static final String GRANDPARENT_B = "service.database.schema.grandparent_b";

  /**
   * A visibility walk stops after the hop at which it holds more nodes than its limit, here two:
   * nodes past that many are never decided, so reading on would change no decision.
   */
  @Test
  void walkLineage_stopsAfterTheHopThatTakesItPastItsNodeLimit() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {
      stubTwoHopsOfUpstreamLineage(entityMock, utilsMock);

      SearchLineageResult walk = new ESLineageGraphBuilder(esClient).walkLineage(upstreamWalk(), 2);

      assertEquals(Set.of(ROOT_FQN, PARENT_A, PARENT_B), walk.getNodes().keySet());
    }
  }

  /**
   * A walk that stopped holds only part of the lineage, so it must not answer a later request that
   * reads the whole lineage: the same request is searched again.
   */
  @Test
  void walkLineage_doesNotCacheAWalkThatStopped() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {
      stubTwoHopsOfUpstreamLineage(entityMock, utilsMock);
      ESLineageGraphBuilder builder = cachedBuilder();

      builder.walkLineage(upstreamWalk(), 2);
      long searchesOfTheFirstWalk = searchesSoFar();
      builder.walkLineage(upstreamWalk(), 2);

      assertTrue(searchesSoFar() > searchesOfTheFirstWalk);
    }
  }

  /** A builder whose walks are cached in memory, as they are when a cache is configured. */
  private ESLineageGraphBuilder cachedBuilder() {
    InMemoryCacheProvider cacheProvider = new InMemoryCacheProvider();
    CacheConfig cacheConfig = new CacheConfig();
    cacheConfig.provider = CacheConfig.Provider.redis;
    cacheConfig.lineageTtlSeconds = 60;
    cacheConfig.redis.keyspace = "om:test";
    LineageGraphConfiguration config = LineageGraphConfiguration.getDefault();
    return new ESLineageGraphBuilder(
        esClient,
        config,
        new RedisLineageGraphCache(config, () -> cacheProvider, () -> cacheConfig));
  }

  /** A walk that read the whole lineage is cached, and the same request is answered from it. */
  @Test
  void walkLineage_answersARepeatedCompleteWalkFromTheCache() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {
      stubTwoHopsOfUpstreamLineage(entityMock, utilsMock);
      ESLineageGraphBuilder builder = cachedBuilder();

      SearchLineageResult first = builder.walkLineage(upstreamWalk(), 10);
      long searchesOfTheFirstWalk = searchesSoFar();
      SearchLineageResult second = builder.walkLineage(upstreamWalk(), 10);

      assertEquals(searchesOfTheFirstWalk, searchesSoFar());
      assertEquals(
          Set.of(ROOT_FQN, PARENT_A, PARENT_B, GRANDPARENT_A, GRANDPARENT_B),
          first.getNodes().keySet());
      assertEquals(first.getNodes().keySet(), second.getNodes().keySet());
    }
  }

  private long searchesSoFar() {
    return Mockito.mockingDetails(esClient).getInvocations().stream()
        .filter(call -> "search".equals(call.getMethod().getName()))
        .count();
  }

  /** The root's upstream, as far as it goes: two parents, each with a grandparent of its own. */
  private void stubTwoHopsOfUpstreamLineage(
      MockedStatic<Entity> entityMock, MockedStatic<EsUtils> utilsMock) throws IOException {
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
    stubEsUtilsGetSearchRequest(utilsMock);
    Map<String, Object> rootDoc =
        entityDoc(
            ROOT_FQN, List.of(lineageEdge(PARENT_A, ROOT_FQN), lineageEdge(PARENT_B, ROOT_FQN)));
    utilsMock
        .when(
            () ->
                EsUtils.searchEntityByKey(
                    any(ElasticsearchClient.class),
                    any(),
                    anyString(),
                    anyString(),
                    any(),
                    anyList()))
        .thenReturn(rootDoc);
    Map<JsonData, Map<String, Object>> sources = new HashMap<>();
    utilsMock
        .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
        .thenAnswer(call -> sources.getOrDefault(call.getArgument(0), Map.of()));
    SearchResponse<JsonData> rootHop = hopReturning(sources, rootDoc);
    SearchResponse<JsonData> parentHop =
        hopReturning(
            sources,
            entityDoc(PARENT_A, List.of(lineageEdge(GRANDPARENT_A, PARENT_A))),
            entityDoc(PARENT_B, List.of(lineageEdge(GRANDPARENT_B, PARENT_B))));
    SearchResponse<JsonData> grandparentHop =
        hopReturning(
            sources, entityDoc(GRANDPARENT_A, List.of()), entityDoc(GRANDPARENT_B, List.of()));
    SearchResponse<JsonData> emptyHop = hopReturning(sources);
    Mockito.lenient()
        .when(esClient.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenReturn(rootHop, parentHop, grandparentHop, emptyHop);
  }

  private static SearchLineageRequest upstreamWalk() {
    return new SearchLineageRequest()
        .withFqn(ROOT_FQN)
        .withDirection(LineageDirection.UPSTREAM)
        .withUpstreamDepth(10000)
        .withDownstreamDepth(0)
        .withLayerFrom(0)
        .withLayerSize(10000)
        .withIncludeDeleted(false)
        .withIncludeSourceFields(Set.of())
        .withIsConnectedVia(false);
  }

  /** One hop's search response, returning {@code docs}; {@code sources} maps each hit to its doc. */
  @SafeVarargs
  @SuppressWarnings("unchecked")
  private static SearchResponse<JsonData> hopReturning(
      Map<JsonData, Map<String, Object>> sources, Map<String, Object>... docs) {
    List<Hit<JsonData>> hits = new java.util.ArrayList<>();
    for (Map<String, Object> doc : docs) {
      JsonData json = Mockito.mock(JsonData.class);
      Hit<JsonData> hit = (Hit<JsonData>) Mockito.mock(Hit.class);
      Mockito.lenient().when(hit.source()).thenReturn(json);
      sources.put(json, doc);
      hits.add(hit);
    }
    SearchResponse<JsonData> response = Mockito.mock(SearchResponse.class);
    HitsMetadata<JsonData> metadata = Mockito.mock(HitsMetadata.class);
    Mockito.lenient().when(response.hits()).thenReturn(metadata);
    Mockito.lenient().when(metadata.hits()).thenReturn(hits);
    return response;
  }

  private Map<String, Object> entityDoc(String fqn, List<EsLineageData> upstreamLineage) {
    Map<String, Object> entityDoc = new HashMap<>();
    entityDoc.put("id", idOf(fqn).toString());
    entityDoc.put("fullyQualifiedName", fqn);
    entityDoc.put("entityType", "table");
    entityDoc.put("upstreamLineage", upstreamLineage);

    return entityDoc;
  }

  /**
   * A slim walk document as returned by the depth-walk search — only {@code
   * LINEAGE_WALK_FIELDS} (fqn + upstreamLineage edge refs), no {@code id} or {@code
   * entityType}. getEntitiesAtSpecificDepthWithPagination overwrites the root's entry in
   * allEntitiesUpToDepth with one of these for UPSTREAM, so the root-edge fix must read the
   * full document from result.getNodes() instead.
   */
  private Map<String, Object> walkDoc(String fqn, List<EsLineageData> upstreamLineage) {
    Map<String, Object> walkDoc = new HashMap<>();
    walkDoc.put("fullyQualifiedName", fqn);
    walkDoc.put("upstreamLineage", upstreamLineage);

    return walkDoc;
  }

  /** What the pagination info of the root counts downstream, two deep. */
  private static SearchLineageRequest downstreamCounted() {
    return new SearchLineageRequest()
        .withFqn(ROOT_FQN)
        .withEntityType("table")
        .withRootId(idOf(ROOT_FQN))
        .withUpstreamDepth(0)
        .withDownstreamDepth(2)
        .withIncludeDeleted(false);
  }

  private static java.util.UUID idOf(String fqn) {
    return java.util.UUID.nameUUIDFromBytes(fqn.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  private EsLineageData lineageEdge(String fromFqn, String toFqn) {
    return new EsLineageData()
        .withDocId(fromFqn + "->" + toFqn)
        .withFromEntity(
            new RelationshipRef()
                .withId(idOf(fromFqn))
                .withFullyQualifiedName(fromFqn)
                .withFqnHash(FullyQualifiedName.buildHash(fromFqn))
                .withType("table"))
        .withToEntity(
            new RelationshipRef()
                .withId(idOf(toFqn))
                .withFullyQualifiedName(toFqn)
                .withFqnHash(FullyQualifiedName.buildHash(toFqn))
                .withType("table"));
  }

  @Test
  void getLineagePaginationInfo_withNodeFilter_emptyEntities_returnsEmptyDepthCounts()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of());

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      LineagePaginationInfo result =
          builder.getLineagePaginationInfo(ROOT_FQN, 1, 1, NODE_LEVEL_QUERY_FILTER, false, "table");

      assertNotNull(result);
      assertEquals(1, result.getTotalUpstreamEntities());
      assertEquals(1, result.getTotalDownstreamEntities());
    }
  }

  @Test
  void searchLineageByEntityCount_withNodeDepthZero_returnsRootOnly() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);

      Map<String, Object> rootDoc = new HashMap<>();
      rootDoc.put("id", java.util.UUID.randomUUID().toString());
      rootDoc.put("fullyQualifiedName", ROOT_FQN);
      rootDoc.put("entityType", "table");

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.DOWNSTREAM)
              .withMaxDepth(2)
              .withNodeDepth(0)
              .withIncludeDeleted(false)
              .withFrom(0)
              .withSize(50)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertNotNull(result);
      assertTrue(result.getNodes().containsKey(ROOT_FQN));
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_withQueryFilter_emptyMatchingDocs() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc = new HashMap<>();
      rootDoc.put("fullyQualifiedName", ROOT_FQN);
      rootDoc.put("entityType", "table");

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      Hit<JsonData> mockHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      JsonData mockJsonData = Mockito.mock(JsonData.class);
      when(mockHit.source()).thenReturn(mockJsonData);

      Map<String, Object> entityDoc = new HashMap<>();
      entityDoc.put("fullyQualifiedName", DOWNSTREAM_FQN);
      entityDoc.put("entityType", "table");

      esUtilsMock.when(() -> EsUtils.jsonDataToMap(any(JsonData.class))).thenReturn(entityDoc);

      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of(mockHit), List.of());

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntitiesByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      anySet(),
                      anyInt(),
                      anyInt(),
                      anyList(),
                      anyString()))
          .thenReturn(new HashMap<>());

      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.DOWNSTREAM)
              .withMaxDepth(1)
              .withQueryFilter(NODE_LEVEL_QUERY_FILTER)
              .withIncludeDeleted(false)
              .withFrom(0)
              .withSize(50)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertNotNull(result);
      assertNotNull(result.getNodes());
    }
  }

  @Test
  void getLineagePaginationInfo_withNodeFilter_zeroDepths_skipsFilteredCounts() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(utilsMock);
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of());

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      LineagePaginationInfo result =
          builder.getLineagePaginationInfo(ROOT_FQN, 0, 0, NODE_LEVEL_QUERY_FILTER, false, "table");

      assertNotNull(result);
      assertEquals(1, result.getTotalUpstreamEntities());
      assertEquals(1, result.getTotalDownstreamEntities());
      assertEquals(0, result.getMaxUpstreamDepth());
      assertEquals(0, result.getMaxDownstreamDepth());
    }
  }

  @Test
  void getLineagePaginationInfo_noQueryFilter_callsDepthWiseEntityCounts() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(List.of());

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      // null queryFilter exercises the else branch (getDepthWiseEntityCounts)
      LineagePaginationInfo result =
          builder.getLineagePaginationInfo(ROOT_FQN, 2, 2, null, false, "table");

      assertNotNull(result);
      assertNotNull(result.getUpstreamDepthInfo());
      assertNotNull(result.getDownstreamDepthInfo());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void getLineagePaginationInfo_withNodeFilter_downstreamEntities_exercisesFilteredCounts()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Hit<JsonData> mockHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      JsonData mockJsonData = Mockito.mock(JsonData.class);
      when(mockHit.source()).thenReturn(mockJsonData);

      Map<String, Object> downstreamDoc = new HashMap<>();
      downstreamDoc.put("fullyQualifiedName", DOWNSTREAM_FQN);
      downstreamDoc.put("entityType", "table");

      esUtilsMock.when(() -> EsUtils.jsonDataToMap(any(JsonData.class))).thenReturn(downstreamDoc);

      stubEsClientSearch();
      // First call returns one hit (downstream entity at depth 1), second returns empty
      when(hitsMetadata.hits()).thenReturn(List.of(mockHit), List.of());

      Map<String, Object> matchingResult = new HashMap<>();
      matchingResult.put(DOWNSTREAM_FQN, downstreamDoc);

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntitiesByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      anySet(),
                      anyInt(),
                      anyInt(),
                      anyList(),
                      anyString()))
          .thenReturn(matchingResult);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);
      // Downstream direction — BFS discovers entities via fullyQualifiedName field
      LineagePaginationInfo result =
          builder.getLineagePaginationInfo(ROOT_FQN, 0, 1, NODE_LEVEL_QUERY_FILTER, false, "table");

      assertNotNull(result);
      assertNotNull(result.getDownstreamDepthInfo());
      assertTrue(result.getTotalDownstreamEntities() >= 1);
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_noFilter_exercisesUnfilteredPagination() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc = new HashMap<>();
      rootDoc.put("fullyQualifiedName", ROOT_FQN);
      rootDoc.put("entityType", "table");

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      Hit<JsonData> mockHit = (Hit<JsonData>) Mockito.mock(Hit.class);
      JsonData mockJsonData = Mockito.mock(JsonData.class);
      when(mockHit.source()).thenReturn(mockJsonData);

      Map<String, Object> downstreamDoc = new HashMap<>();
      downstreamDoc.put("fullyQualifiedName", DOWNSTREAM_FQN);
      downstreamDoc.put("entityType", "table");
      downstreamDoc.put("id", java.util.UUID.randomUUID().toString());

      esUtilsMock.when(() -> EsUtils.jsonDataToMap(any(JsonData.class))).thenReturn(downstreamDoc);

      stubEsClientSearch();
      Mockito.lenient().when(mockHit.id()).thenReturn(downstreamDoc.get("id").toString());
      when(hitsMetadata.hits()).thenReturn(List.of(mockHit));

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(downstreamDoc);

      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      // No queryFilter, no columnFilter — exercises the unfiltered pagination path
      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.DOWNSTREAM)
              .withMaxDepth(1)
              .withNodeDepth(1)
              .withIncludeDeleted(false)
              .withFrom(0)
              .withSize(50)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertNotNull(result);
      assertNotNull(result.getNodes());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_noFilter_sortsEntitiesBeforePagination() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc = entityDoc(ROOT_FQN, List.of());
      Map<String, Object> docA =
          entityDoc(
              "service.database.schema.a_table",
              List.of(lineageEdge(ROOT_FQN, "service.database.schema.a_table")));
      Map<String, Object> docB =
          entityDoc(
              "service.database.schema.b_table",
              List.of(lineageEdge(ROOT_FQN, "service.database.schema.b_table")));
      Map<String, Object> docC =
          entityDoc(
              "service.database.schema.c_table",
              List.of(lineageEdge(ROOT_FQN, "service.database.schema.c_table")));

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc);

      JsonData jsonA = Mockito.mock(JsonData.class);
      JsonData jsonB = Mockito.mock(JsonData.class);
      JsonData jsonC = Mockito.mock(JsonData.class);
      Hit<JsonData> hitA = (Hit<JsonData>) Mockito.mock(Hit.class);
      Hit<JsonData> hitB = (Hit<JsonData>) Mockito.mock(Hit.class);
      Hit<JsonData> hitC = (Hit<JsonData>) Mockito.mock(Hit.class);
      when(hitA.source()).thenReturn(jsonA);
      when(hitB.source()).thenReturn(jsonB);
      when(hitC.source()).thenReturn(jsonC);
      Mockito.lenient().when(hitA.id()).thenReturn(docA.get("id").toString());
      Mockito.lenient().when(hitB.id()).thenReturn(docB.get("id").toString());
      Mockito.lenient().when(hitC.id()).thenReturn(docC.get("id").toString());

      stubEsClientSearch();
      // The walk and the page load both see all three; sorting orders them a, b, c
      // and from=1 skips the first non-root entity (a), so the page holds b and c.
      when(hitsMetadata.hits()).thenReturn(List.of(hitC, hitA, hitB));

      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(
              invocation -> {
                JsonData jsonData = invocation.getArgument(0);
                if (jsonData == jsonA) {
                  return docA;
                }
                if (jsonData == jsonB) {
                  return docB;
                }
                if (jsonData == jsonC) {
                  return docC;
                }
                return Map.of();
              });

      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.DOWNSTREAM)
              .withMaxDepth(1)
              .withNodeDepth(1)
              .withIncludeDeleted(false)
              .withFrom(1)
              .withSize(2)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertTrue(result.getNodes().containsKey(ROOT_FQN));
      assertFalse(result.getNodes().containsKey("service.database.schema.a_table"));
      assertTrue(result.getNodes().containsKey("service.database.schema.b_table"));
      assertTrue(result.getNodes().containsKey("service.database.schema.c_table"));
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_noFilter_pageBoundary_returnsSizeNonRootRowsOnPage1()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      String e1 = "service.database.schema.e1_table";
      String e2 = "service.database.schema.e2_table";
      String e3 = "service.database.schema.e3_table";
      String e4 = "service.database.schema.e4_table";

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(entityDoc(ROOT_FQN, List.of()));

      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      List<Hit<JsonData>> walkHits =
          List.of(
              hitFor(docs, entityDoc(e3, List.of(lineageEdge(ROOT_FQN, e3)))),
              hitFor(docs, entityDoc(e1, List.of(lineageEdge(ROOT_FQN, e1)))),
              hitFor(docs, entityDoc(e4, List.of(lineageEdge(ROOT_FQN, e4)))),
              hitFor(docs, entityDoc(e2, List.of(lineageEdge(ROOT_FQN, e2)))));
      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(walkHits, walkHits);
      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      SearchLineageResult result =
          new ESLineageGraphBuilder(esClient)
              .searchLineageByEntityCount(
                  new EntityCountLineageRequest()
                      .withFqn(ROOT_FQN)
                      .withDirection(LineageDirection.DOWNSTREAM)
                      .withMaxDepth(1)
                      .withNodeDepth(1)
                      .withIncludeDeleted(false)
                      .withFrom(0)
                      .withSize(2)
                      .withIncludeSourceFields(Set.of())
                      .withIsConnectedVia(false));

      assertTrue(result.getNodes().containsKey(ROOT_FQN));
      assertTrue(result.getNodes().containsKey(e1));
      assertTrue(result.getNodes().containsKey(e2));
      assertFalse(result.getNodes().containsKey(e3));
      assertFalse(result.getNodes().containsKey(e4));
      assertEquals(3, result.getNodes().size());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_partialVisibility_pagesAndCountsOnlyCountedNodes()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(utilsMock);

      String e1 = "service.database.schema.e1_table";
      String e2 = "service.database.schema.e2_table";
      String e3 = "service.database.schema.e3_table";
      String e4 = "service.database.schema.e4_table";

      utilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(entityDoc(ROOT_FQN, List.of()));

      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      List<Hit<JsonData>> walkHits =
          List.of(
              hitFor(docs, entityDoc(e3, List.of(lineageEdge(ROOT_FQN, e3)))),
              hitFor(docs, entityDoc(e1, List.of(lineageEdge(ROOT_FQN, e1)))),
              hitFor(docs, entityDoc(e4, List.of(lineageEdge(ROOT_FQN, e4)))),
              hitFor(docs, entityDoc(e2, List.of(lineageEdge(ROOT_FQN, e2)))));
      utilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(walkHits, walkHits);
      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      // e1 and e3 sort first, so a page cut from every child would hold them.
      LineageVisibility visibility =
          LineageVisibility.EVERYTHING.with(
              LineageDirection.DOWNSTREAM, Set.of(ROOT_FQN, e2, e4), true);
      SearchLineageResult result =
          new ESLineageGraphBuilder(esClient)
              .searchLineageByEntityCount(
                  new EntityCountLineageRequest()
                      .withFqn(ROOT_FQN)
                      .withDirection(LineageDirection.DOWNSTREAM)
                      .withMaxDepth(1)
                      .withNodeDepth(1)
                      .withDownstreamDepth(1)
                      .withUpstreamDepth(0)
                      .withIncludePaginationInfo(true)
                      .withIncludeDeleted(false)
                      .withFrom(0)
                      .withSize(2)
                      .withIncludeSourceFields(Set.of())
                      .withIsConnectedVia(false),
                  visibility);

      assertEquals(Set.of(ROOT_FQN, e2, e4), result.getNodes().keySet());
      assertEquals(3, result.getPaginationInfo().getTotalDownstreamEntities());
      assertEquals(2, result.getPaginationInfo().getDownstreamDepthInfo().get(1).getEntityCount());
      assertEquals(1, result.getPaginationInfo().getMaxDownstreamDepth());
    }
  }

  @Test
  void getLineagePaginationInfo_partialVisibility_countsOnlyCountedNodes() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(utilsMock);

      String e1 = "service.database.schema.e1_table";
      String e2 = "service.database.schema.e2_table";
      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      List<Hit<JsonData>> children =
          List.of(
              hitFor(docs, entityDoc(e1, List.of(lineageEdge(ROOT_FQN, e1)))),
              hitFor(docs, entityDoc(e2, List.of(lineageEdge(ROOT_FQN, e2)))));
      utilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(children);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);
      LineagePaginationInfo all =
          builder.getLineagePaginationInfo(
              ROOT_FQN, 0, 2, null, false, "table", null, null, idOf(ROOT_FQN));
      LineagePaginationInfo everything =
          builder.getLineagePaginationInfo(
              downstreamCounted(),
              LineageVisibility.EVERYTHING.with(
                  LineageDirection.DOWNSTREAM, Set.of(ROOT_FQN, e1, e2), false));
      LineagePaginationInfo seen =
          builder.getLineagePaginationInfo(
              downstreamCounted(),
              LineageVisibility.EVERYTHING.with(
                  LineageDirection.DOWNSTREAM, Set.of(ROOT_FQN, e2), true));

      assertEquals(3, all.getTotalDownstreamEntities());
      assertEquals(all, everything);
      assertEquals(2, seen.getTotalDownstreamEntities());
      assertEquals(1, seen.getDownstreamDepthInfo().get(1).getEntityCount());
      assertEquals(all.getMaxDownstreamDepth(), seen.getMaxDownstreamDepth());
    }
  }

  /**
   * root → hidden → leaf and root → a → b → leaf, with hidden not counted. Depths are counted on
   * the decided graph: leaf is reached only through b, so it counts once, at the third hop.
   */
  @Test
  void getLineagePaginationInfo_partialVisibility_countsDepthsThroughCountedNodesOnly()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(utilsMock);

      String hidden = "service.database.schema.hidden_table";
      String a = "service.database.schema.a_table";
      String b = "service.database.schema.b_table";
      String leaf = "service.database.schema.leaf_table";
      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      Map<String, Object> leafDoc =
          entityDoc(leaf, List.of(lineageEdge(hidden, leaf), lineageEdge(b, leaf)));
      List<Hit<JsonData>> firstHop =
          List.of(
              hitFor(docs, entityDoc(hidden, List.of(lineageEdge(ROOT_FQN, hidden)))),
              hitFor(docs, entityDoc(a, List.of(lineageEdge(ROOT_FQN, a)))));
      // Each hop answers what its search matches: the documents with an edge from the frontier.
      // hidden is not counted, so it never joins the frontier and leaf is first reached from b.
      List<Hit<JsonData>> secondHop =
          List.of(hitFor(docs, entityDoc(b, List.of(lineageEdge(a, b)))));
      List<Hit<JsonData>> thirdHop = List.of(hitFor(docs, leafDoc));
      utilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(firstHop, secondHop, thirdHop, List.of());

      LineagePaginationInfo seen =
          new ESLineageGraphBuilder(esClient)
              .getLineagePaginationInfo(
                  downstreamCounted().withDownstreamDepth(4),
                  LineageVisibility.EVERYTHING.with(
                      LineageDirection.DOWNSTREAM, Set.of(ROOT_FQN, a, b, leaf), true));

      Map<Integer, Integer> byDepth = new HashMap<>();
      seen.getDownstreamDepthInfo()
          .forEach(depth -> byDepth.put(depth.getDepth(), depth.getEntityCount()));
      assertEquals(Map.of(0, 1, 1, 1, 2, 1, 3, 1), byDepth);
      assertEquals(4, seen.getTotalDownstreamEntities());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_noFilter_pageBoundary_lastEntityReachableAtExactMultiple()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      String e1 = "service.database.schema.e1_table";
      String e2 = "service.database.schema.e2_table";
      String e3 = "service.database.schema.e3_table";
      String e4 = "service.database.schema.e4_table";

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(entityDoc(ROOT_FQN, List.of()));

      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      List<Hit<JsonData>> walkHits =
          List.of(
              hitFor(docs, entityDoc(e1, List.of(lineageEdge(ROOT_FQN, e1)))),
              hitFor(docs, entityDoc(e2, List.of(lineageEdge(ROOT_FQN, e2)))),
              hitFor(docs, entityDoc(e3, List.of(lineageEdge(ROOT_FQN, e3)))),
              hitFor(docs, entityDoc(e4, List.of(lineageEdge(ROOT_FQN, e4)))));
      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(walkHits, walkHits);
      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      SearchLineageResult result =
          new ESLineageGraphBuilder(esClient)
              .searchLineageByEntityCount(
                  new EntityCountLineageRequest()
                      .withFqn(ROOT_FQN)
                      .withDirection(LineageDirection.DOWNSTREAM)
                      .withMaxDepth(1)
                      .withNodeDepth(1)
                      .withIncludeDeleted(false)
                      .withFrom(2)
                      .withSize(2)
                      .withIncludeSourceFields(Set.of())
                      .withIsConnectedVia(false));

      assertTrue(result.getNodes().containsKey(ROOT_FQN));
      assertFalse(result.getNodes().containsKey(e1));
      assertFalse(result.getNodes().containsKey(e2));
      assertTrue(result.getNodes().containsKey(e3));
      assertTrue(result.getNodes().containsKey(e4));
      assertEquals(3, result.getNodes().size());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_noFilter_pageBoundary_upstreamReturnsSizeNonRootRowsOnPage1()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      String up1 = "service.database.schema.up1_table";
      String up2 = "service.database.schema.up2_table";

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(
              entityDoc(ROOT_FQN, List.of(lineageEdge(up1, ROOT_FQN), lineageEdge(up2, ROOT_FQN))));

      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      // The depth-0 walk returns a slim LINEAGE_WALK_FIELDS document (no id/entityType) —
      // the production shape. The root-edge fix reads the full document from result.getNodes()
      // (loaded by addRootEntityWithPagingCounts), not this walk document.
      Map<String, Object> rootWalkDoc =
          walkDoc(ROOT_FQN, List.of(lineageEdge(up1, ROOT_FQN), lineageEdge(up2, ROOT_FQN)));
      List<Hit<JsonData>> rootHits = List.of(hitFor(docs, rootWalkDoc));
      List<Hit<JsonData>> upstreamHits =
          List.of(hitFor(docs, entityDoc(up1, List.of())), hitFor(docs, entityDoc(up2, List.of())));
      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(rootHits, upstreamHits, upstreamHits);
      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      SearchLineageResult result =
          new ESLineageGraphBuilder(esClient)
              .searchLineageByEntityCount(
                  new EntityCountLineageRequest()
                      .withFqn(ROOT_FQN)
                      .withDirection(LineageDirection.UPSTREAM)
                      .withMaxDepth(1)
                      .withNodeDepth(1)
                      .withIncludeDeleted(false)
                      .withFrom(0)
                      .withSize(2)
                      .withIncludeSourceFields(Set.of())
                      .withIsConnectedVia(false));

      assertTrue(result.getNodes().containsKey(ROOT_FQN));
      assertTrue(result.getNodes().containsKey(up1));
      assertTrue(result.getNodes().containsKey(up2));
      assertEquals(3, result.getNodes().size());
      // The root is excluded from the page window, but its upstream edges
      // (up1 → root, up2 → root) must still be present — they live in the
      // root's document, not the parents' documents.
      assertTrue(result.getUpstreamEdges().containsKey(up1 + "->" + ROOT_FQN));
      assertTrue(result.getUpstreamEdges().containsKey(up2 + "->" + ROOT_FQN));
      assertTrue(result.getDownstreamEdges().isEmpty());
    }
  }

  /**
   * A page used to read every node at every depth in full, every column and SQL statement, then
   * keep the page. The walk now reads only what finds the next level, and whole documents are
   * loaded for the page alone, with the fields the caller asked for.
   */
  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_walksSlimAndLoadsWholeDocumentsForThePageOnly()
      throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);
      String fqnA = "service.database.schema.a_table";
      String fqnB = "service.database.schema.b_table";
      String fqnC = "service.database.schema.c_table";
      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(entityDoc(ROOT_FQN, List.of()));
      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      List<Hit<JsonData>> walkHits =
          List.of(
              hitFor(docs, entityDoc(fqnC, List.of(lineageEdge(ROOT_FQN, fqnC)))),
              hitFor(docs, entityDoc(fqnA, List.of(lineageEdge(ROOT_FQN, fqnA)))),
              hitFor(docs, entityDoc(fqnB, List.of(lineageEdge(ROOT_FQN, fqnB)))));
      Map<String, Object> wholeB = entityDoc(fqnB, List.of(lineageEdge(ROOT_FQN, fqnB)));
      wholeB.put("columns", List.of(Map.of("name", "id")));
      Map<String, Object> wholeC = entityDoc(fqnC, List.of(lineageEdge(ROOT_FQN, fqnC)));
      wholeC.put("columns", List.of(Map.of("name", "id")));
      List<Hit<JsonData>> pageHits = List.of(hitFor(docs, wholeB), hitFor(docs, wholeC));
      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(walkHits, pageHits);
      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      SearchLineageResult result =
          new ESLineageGraphBuilder(esClient)
              .searchLineageByEntityCount(
                  new EntityCountLineageRequest()
                      .withFqn(ROOT_FQN)
                      .withDirection(LineageDirection.DOWNSTREAM)
                      .withMaxDepth(1)
                      .withNodeDepth(1)
                      .withIncludeDeleted(false)
                      .withFrom(1)
                      .withSize(2)
                      .withIncludeSourceFields(Set.of())
                      .withIsConnectedVia(false));

      ArgumentCaptor<Map<String, Set<String>>> keys = ArgumentCaptor.forClass(Map.class);
      ArgumentCaptor<List<String>> includes = ArgumentCaptor.forClass(List.class);
      esUtilsMock.verify(
          () ->
              EsUtils.getSearchRequest(
                  nullable(LineageDirection.class),
                  anyString(),
                  any(),
                  any(),
                  keys.capture(),
                  anyInt(),
                  anyInt(),
                  any(),
                  includes.capture(),
                  any()),
          Mockito.atLeastOnce());
      int pageCall =
          keys.getAllValues()
              .indexOf(Map.of("_id", Set.of(idOf(fqnB).toString(), idOf(fqnC).toString())));
      assertTrue(pageCall >= 0, "one request loads exactly the page's two documents, by id");
      assertEquals(List.of(), includes.getAllValues().get(pageCall), "with the caller's fields");
      assertEquals(
          List.of("fullyQualifiedName", "id", "entityType"),
          includes.getAllValues().get(0),
          "a downstream hop's search already matched an edge from the frontier, so it reads only"
              + " which entity each hit is");
      assertTrue(
          ((Map<String, Object>) result.getNodes().get(fqnB).getEntity()).containsKey("columns"),
          "a page node is the whole document, not the walk's");
      assertFalse(result.getNodes().containsKey(fqnA));
    }
  }

  @SuppressWarnings("unchecked")
  private static Hit<JsonData> hitFor(
      Map<JsonData, Map<String, Object>> docs, Map<String, Object> doc) {
    JsonData json = Mockito.mock(JsonData.class);
    Hit<JsonData> hit = Mockito.mock(Hit.class);
    when(hit.source()).thenReturn(json);
    Mockito.lenient().when(hit.id()).thenReturn(Objects.toString(doc.get("id"), null));
    docs.put(json, doc);
    return hit;
  }

  @SuppressWarnings("unchecked")
  @Test
  void searchLineageByEntityCount_includePaginationInfo_returnsCombinedCounts() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> esUtilsMock = mockStatic(EsUtils.class);
        MockedStatic<LineageUtil> lineageUtilMock =
            mockStatic(LineageUtil.class, Mockito.CALLS_REAL_METHODS)) {

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(esUtilsMock);

      Map<String, Object> rootDoc = entityDoc(ROOT_FQN, List.of());
      Map<String, Object> docA =
          entityDoc(
              "service.database.schema.a_table",
              List.of(lineageEdge(ROOT_FQN, "service.database.schema.a_table")));
      Map<String, Object> docB =
          entityDoc(
              "service.database.schema.b_table",
              List.of(lineageEdge(ROOT_FQN, "service.database.schema.b_table")));

      esUtilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      anyString(),
                      any(),
                      anyList()))
          .thenReturn(rootDoc, docA, docB);

      JsonData jsonA = Mockito.mock(JsonData.class);
      JsonData jsonB = Mockito.mock(JsonData.class);
      Hit<JsonData> hitA = (Hit<JsonData>) Mockito.mock(Hit.class);
      Hit<JsonData> hitB = (Hit<JsonData>) Mockito.mock(Hit.class);
      when(hitA.source()).thenReturn(jsonA);
      when(hitB.source()).thenReturn(jsonB);

      stubEsClientSearch();
      Mockito.lenient().when(hitA.id()).thenReturn(docA.get("id").toString());
      Mockito.lenient().when(hitB.id()).thenReturn(docB.get("id").toString());
      when(hitsMetadata.hits()).thenReturn(List.of(hitA, hitB));

      esUtilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(
              invocation -> {
                JsonData jsonData = invocation.getArgument(0);
                if (jsonData == jsonA) {
                  return docA;
                }
                if (jsonData == jsonB) {
                  return docB;
                }
                return Map.of();
              });

      lineageUtilMock
          .when(() -> LineageUtil.replaceWithEntityLevelTagsBatch(anyList()))
          .then(invocation -> null);

      ESLineageGraphBuilder builder = new ESLineageGraphBuilder(esClient);

      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(ROOT_FQN)
              .withDirection(LineageDirection.DOWNSTREAM)
              .withMaxDepth(1)
              .withNodeDepth(1)
              .withDownstreamDepth(1)
              .withUpstreamDepth(0)
              .withIncludePaginationInfo(true)
              .withIncludeDeleted(false)
              .withFrom(0)
              .withSize(2)
              .withIncludeSourceFields(Set.of())
              .withIsConnectedVia(false);

      SearchLineageResult result = builder.searchLineageByEntityCount(request);

      assertNotNull(result.getPaginationInfo());
      assertEquals(3, result.getPaginationInfo().getTotalDownstreamEntities());
      assertEquals(1, result.getPaginationInfo().getTotalUpstreamEntities());
      assertEquals(2, result.getPaginationInfo().getDownstreamDepthInfo().size());
      assertEquals(2, result.getPaginationInfo().getDownstreamDepthInfo().get(1).getEntityCount());
    }
  }

  @SuppressWarnings("unchecked")
  @Test
  void executeInMemory_withRootIdLoadsTheRootByIdAndKeysItsFirstHopById() throws IOException {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<EsUtils> utilsMock = mockStatic(EsUtils.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubEsUtilsGetSearchRequest(utilsMock);
      UUID rootId = idOf(ROOT_FQN);
      String sameFqnDownstream = "service.database.schema.same_fqn_downstream";
      EsLineageData edgeFromSameFqn = lineageEdge(ROOT_FQN, sameFqnDownstream);
      edgeFromSameFqn.getFromEntity().setId(UUID.randomUUID());
      utilsMock
          .when(
              () ->
                  EsUtils.searchEntityByKey(
                      any(ElasticsearchClient.class),
                      any(),
                      anyString(),
                      eq("_id"),
                      argThat(
                          (Pair<String, String> key) -> rootId.toString().equals(key.getLeft())),
                      anyList()))
          .thenReturn(entityDoc(ROOT_FQN, List.of()));
      Map<JsonData, Map<String, Object>> docs = new HashMap<>();
      List<Hit<JsonData>> hits =
          List.of(
              hitFor(
                  docs, entityDoc(DOWNSTREAM_FQN, List.of(lineageEdge(ROOT_FQN, DOWNSTREAM_FQN)))),
              hitFor(docs, entityDoc(sameFqnDownstream, List.of(edgeFromSameFqn))));
      utilsMock
          .when(() -> EsUtils.jsonDataToMap(any(JsonData.class)))
          .thenAnswer(invocation -> docs.getOrDefault(invocation.getArgument(0), Map.of()));
      stubEsClientSearch();
      when(hitsMetadata.hits()).thenReturn(hits);

      SearchLineageResult result =
          new ESLineageGraphBuilder(esClient)
              .executeInMemory(
                  LineageQueryContext.builder()
                      .request(
                          new org.openmetadata.schema.api.lineage.SearchLineageRequest()
                              .withFqn(ROOT_FQN)
                              .withRootId(rootId)
                              .withUpstreamDepth(0)
                              .withDownstreamDepth(1)
                              .withIncludeDeleted(false)
                              .withIncludeSourceFields(Set.of())
                              .withIsConnectedVia(false))
                      .estimatedNodeCount(2)
                      .build(),
                  1000);

      assertTrue(result.getNodes().containsKey(ROOT_FQN));
      assertTrue(result.getNodes().containsKey(DOWNSTREAM_FQN));
      assertFalse(result.getNodes().containsKey(sameFqnDownstream));
      ArgumentCaptor<Map<String, Set<String>>> keys = ArgumentCaptor.forClass(Map.class);
      utilsMock.verify(
          () ->
              EsUtils.getSearchRequest(
                  eq(LineageDirection.DOWNSTREAM),
                  anyString(),
                  any(),
                  any(),
                  keys.capture(),
                  anyInt(),
                  anyInt(),
                  any(),
                  any(),
                  any()),
          atLeastOnce());
      // Every downstream lookup from the root, the walk and its child count, is keyed by its id.
      assertTrue(
          keys.getAllValues().stream()
              .allMatch(
                  key ->
                      Map.of("upstreamLineage.fromEntity.id.keyword", Set.of(rootId.toString()))
                          .equals(key)));
    }
  }
}
