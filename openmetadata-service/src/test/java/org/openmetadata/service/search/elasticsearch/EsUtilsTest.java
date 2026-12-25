package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_ENTITY_RELATIONSHIP_KEY;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_NODE_KEY;
import static org.openmetadata.service.search.SearchUtils.getLineageDirectionAggregationField;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.util.Pair;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.aggregations.TermsAggregation;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.Hit;
import es.co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import es.co.elastic.clients.json.JsonData;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.api.entityRelationship.EntityRelationshipDirection;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.lineage.MissingLineageEntityException;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

@ExtendWith(MockitoExtension.class)
class EsUtilsTest {
  @Mock private SearchRepository searchRepository;
  @Mock private ElasticsearchClient client;
  @Mock private SearchResponse<JsonData> searchResponse;
  @Mock private HitsMetadata<JsonData> hitsMetadata;
  @Mock private Hit<JsonData> firstHit;
  @Mock private Hit<JsonData> secondHit;

  @Test
  void testParseJsonQuery_withOuterQueryWrapper() throws JsonProcessingException {
    String queryWithWrapper =
        """
        {
          "query": {
            "term": {
              "field": "value"
            }
          }
        }
        """;

    String result = EsUtils.parseJsonQuery(queryWithWrapper);

    assertNotNull(result);
    assertTrue(result.contains("term"));
    assertTrue(result.contains("field"));
    assertTrue(result.contains("value"));
  }

  @Test
  void testParseJsonQuery_withoutOuterQueryWrapper() throws JsonProcessingException {
    String queryWithoutWrapper =
        """
        {
          "term": {
            "field": "value"
          }
        }
        """;

    String result = EsUtils.parseJsonQuery(queryWithoutWrapper);

    assertNotNull(result);
    assertTrue(result.contains("term"));
    assertTrue(result.contains("field"));
    assertTrue(result.contains("value"));
    assertEquals(queryWithoutWrapper.trim().replaceAll("\\s+", ""), result.replaceAll("\\s+", ""));
  }

  @Test
  void testParseJsonQuery_withBoolQuery() throws JsonProcessingException {
    String boolQuery =
        """
        {
          "query": {
            "bool": {
              "must": [
                {"term": {"status": "active"}},
                {"range": {"age": {"gte": 18}}}
              ]
            }
          }
        }
        """;

    String result = EsUtils.parseJsonQuery(boolQuery);

    assertNotNull(result);
    assertTrue(result.contains("bool"));
    assertTrue(result.contains("must"));
    assertTrue(result.contains("status"));
    assertTrue(result.contains("active"));
  }

  @Test
  void testParseJsonQuery_withMatchQuery() throws JsonProcessingException {
    String matchQuery =
        """
        {
          "query": {
            "match": {
              "description": "test query"
            }
          }
        }
        """;

    String result = EsUtils.parseJsonQuery(matchQuery);

    assertNotNull(result);
    assertTrue(result.contains("match"));
    assertTrue(result.contains("description"));
    assertTrue(result.contains("test query"));
  }

  @Test
  void testParseJsonQuery_withNestedQuery() throws JsonProcessingException {
    String nestedQuery =
        """
        {
          "query": {
            "nested": {
              "path": "user",
              "query": {
                "term": {"user.name": "john"}
              }
            }
          }
        }
        """;

    String result = EsUtils.parseJsonQuery(nestedQuery);

    assertNotNull(result);
    assertTrue(result.contains("nested"));
    assertTrue(result.contains("path"));
    assertTrue(result.contains("user"));
  }

  @Test
  void testParseJsonQuery_simpleTermQuery() throws JsonProcessingException {
    String simpleQuery = """
        {
          "term": {"owner": "admin"}
        }
        """;

    String result = EsUtils.parseJsonQuery(simpleQuery);

    assertNotNull(result);
    assertTrue(result.contains("term"));
    assertTrue(result.contains("owner"));
    assertTrue(result.contains("admin"));
  }

  @Test
  void testParseJsonQuery_invalidJson() {
    String invalidJson = "{ invalid json";

    assertThrows(JsonProcessingException.class, () -> EsUtils.parseJsonQuery(invalidJson));
  }

  @Test
  void testParseJsonQuery_emptyObject() throws JsonProcessingException {
    String emptyQuery = "{}";

    String result = EsUtils.parseJsonQuery(emptyQuery);

    assertNotNull(result);
    assertEquals("{}", result);
  }

  @Test
  void testParseJsonQuery_queryWrapperOnly() throws JsonProcessingException {
    String queryWrapperOnly = """
        {
          "query": {}
        }
        """;

    String result = EsUtils.parseJsonQuery(queryWrapperOnly);

    assertNotNull(result);
    assertEquals("{}", result);
  }

  @Test
  void testParseJsonQuery_complexNestedStructure() throws JsonProcessingException {
    String complexQuery =
        """
        {
          "query": {
            "bool": {
              "must": [
                {
                  "nested": {
                    "path": "tags",
                    "query": {
                      "term": {"tags.name": "important"}
                    }
                  }
                }
              ],
              "filter": [
                {"term": {"deleted": false}}
              ]
            }
          }
        }
        """;

    String result = EsUtils.parseJsonQuery(complexQuery);

    assertNotNull(result);
    assertTrue(result.contains("bool"));
    assertTrue(result.contains("must"));
    assertTrue(result.contains("filter"));
    assertTrue(result.contains("nested"));
    assertTrue(result.contains("tags"));
  }

  @Test
  void testJsonDataToMapRoundTripsDocument() {
    Map<String, Object> result =
        EsUtils.jsonDataToMap(EsUtils.toJsonData("{\"name\":\"orders\",\"deleted\":false}"));

    assertEquals("orders", result.get("name"));
    assertEquals(false, result.get("deleted"));
  }

  @Test
  void testJsonDataToMapReturnsEmptyMapForNullInput() {
    assertTrue(EsUtils.jsonDataToMap(null).isEmpty());
  }

  @Test
  void testToJsonDataRoundTripsValidJson() {
    JsonData jsonData = EsUtils.toJsonData("{\"name\":\"orders\",\"deleted\":false}");
    Map<String, Object> result = EsUtils.jsonDataToMap(jsonData);

    assertEquals("orders", result.get("name"));
    assertEquals(false, result.get("deleted"));
  }

  @Test
  void testToJsonDataRejectsInvalidJson() {
    IllegalArgumentException exception =
        assertThrows(IllegalArgumentException.class, () -> EsUtils.toJsonData("{invalid-json"));

    assertInstanceOf(JsonProcessingException.class, exception.getCause());
  }

  @Test
  void testGetEntityRelationshipAggregationFieldReturnsDirectionSpecificField() {
    assertEquals(
        FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
        EsUtils.getEntityRelationshipAggregationField(EntityRelationshipDirection.UPSTREAM));
    assertEquals(
        DOWNSTREAM_ENTITY_RELATIONSHIP_KEY,
        EsUtils.getEntityRelationshipAggregationField(EntityRelationshipDirection.DOWNSTREAM));
  }

  @Test
  void testGetSearchRequestForEntityRelationshipIncludesFiltersAggregationAndAliases() {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("table_search")).thenReturn("resolved.table");

      SearchRequest request =
          EsUtils.getSearchRequest(
              EntityRelationshipDirection.UPSTREAM,
              "table_search",
              "{\"query\":{\"term\":{\"owner\":\"data-eng\"}}}",
              "owners",
              Map.of("fullyQualifiedName.keyword", Set.of("sample.table")),
              3,
              15,
              true,
              List.of("name", "owner"),
              List.of("columns"));

      assertTrue(request.index().contains("resolved.table"));
      assertEquals(3, request.from());
      assertEquals(15, request.size());
      assertTrue(request.aggregations().containsKey("owners"));
      assertEquals(List.of("name", "owner"), request.source().filter().includes());
      assertEquals(List.of("columns"), request.source().filter().excludes());
      assertNotNull(request.query());
      assertNotNull(request.postFilter());
    }
  }

  @Test
  void lineageRequestCountsTheChildrenOfEveryParentItAsksAbout() {
    final Set<String> parents =
        IntStream.range(0, 25).mapToObj(i -> "parent" + i).collect(Collectors.toSet());

    final TermsAggregation counts = lineageCounts(Map.of(DOWNSTREAM_NODE_KEY, parents));

    assertEquals(25, counts.size());
    assertEquals(parents, Set.copyOf(counts.include().terms()));
  }

  @Test
  void lineageRequestFromARootKnownByIdKeepsEveryBucketOfOneHop() {
    final TermsAggregation counts =
        lineageCounts(Map.of("upstreamLineage.fromEntity.id.keyword", Set.of("root-id")));

    assertEquals(10_000, counts.size());
    assertNull(counts.include());
  }

  private TermsAggregation lineageCounts(final Map<String, Set<String>> keysAndValues) {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("lineage_search")).thenReturn("resolved.lineage");
      return EsUtils.getSearchRequest(
              LineageDirection.DOWNSTREAM,
              "lineage_search",
              null,
              "lineageAgg",
              keysAndValues,
              0,
              20,
              false,
              null,
              null)
          .aggregations()
          .get("lineageAgg")
          .terms();
    }
  }

  @Test
  void testGetSearchRequestForLineageUsesDownstreamAggregationField() {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("lineage_search")).thenReturn("resolved.lineage");

      SearchRequest request =
          EsUtils.getSearchRequest(
              LineageDirection.DOWNSTREAM,
              "lineage_search",
              "service.name:sample",
              "lineageAgg",
              Map.of("fromEntity", Set.of("table1"), "toEntity", Set.of("table2")),
              0,
              20,
              false,
              null,
              List.of("owners"));

      assertTrue(request.index().contains("resolved.lineage"));
      assertTrue(request.aggregations().containsKey("lineageAgg"));
      assertEquals(
          getLineageDirectionAggregationField(LineageDirection.DOWNSTREAM),
          request.aggregations().get("lineageAgg").terms().field());
      assertNotNull(request.postFilter());
      assertEquals(
          List.of("name.keyword", "fqnHash.keyword"),
          request.sort().stream().map(sort -> sort.field().field()).toList());
    }
  }

  @Test
  void testSearchEntitiesWithLimitOffsetBuildsRequestWithJsonFilter() throws Exception {
    ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
    when(client.search(requestCaptor.capture(), eq(JsonData.class))).thenReturn(searchResponse);

    SearchResponse<JsonData> result =
        EsUtils.searchEntitiesWithLimitOffset(
            client,
            "table_search_index",
            "{\"query\":{\"term\":{\"owner\":\"bot\"}}}",
            5,
            10,
            true,
            UnaryOperator.identity());

    assertSame(searchResponse, result);
    SearchRequest request = requestCaptor.getValue();
    assertTrue(request.index().contains("table_search_index"));
    assertEquals(5, request.from());
    assertEquals(10, request.size());
    assertNotNull(request.query());
  }

  @Test
  void testSearchEntitiesWithLimitOffsetIgnoresInvalidJsonFilter() throws Exception {
    ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
    when(client.search(requestCaptor.capture(), eq(JsonData.class))).thenReturn(searchResponse);

    SearchResponse<JsonData> result =
        EsUtils.searchEntitiesWithLimitOffset(
            client, "table_search_index", "{invalid", 0, 2, false, UnaryOperator.identity());

    assertSame(searchResponse, result);
    assertNotNull(requestCaptor.getValue().query());
  }

  @Test
  void testSearchEntitiesWithLimitOffsetWrapsTheWholeQueryInTheCallersAccess() throws Exception {
    ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
    when(client.search(requestCaptor.capture(), eq(JsonData.class))).thenReturn(searchResponse);

    EsUtils.searchEntitiesWithLimitOffset(
        client,
        "table_search_index",
        "{\"query\":{\"term\":{\"owner\":\"bot\"}}}",
        0,
        2,
        false,
        EntitiesWithLimitOffsetAccess::restrict);

    Query query = requestCaptor.getValue().query();
    assertEquals(List.of(EntitiesWithLimitOffsetAccess.CALLER), query.bool().filter());
    Query searched = query.bool().must().get(0);
    assertEquals("deleted", searched.bool().must().get(0).term().field());
    assertEquals(1, searched.bool().filter().size());
  }

  @Test
  void testSearchEntitiesWithLimitOffsetKeepsTheCallersAccessWhenTheFilterCannotBeParsed()
      throws Exception {
    ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
    when(client.search(requestCaptor.capture(), eq(JsonData.class))).thenReturn(searchResponse);

    EsUtils.searchEntitiesWithLimitOffset(
        client,
        "table_search_index",
        "{invalid",
        0,
        2,
        false,
        EntitiesWithLimitOffsetAccess::restrict);

    Query query = requestCaptor.getValue().query();
    assertEquals(List.of(EntitiesWithLimitOffsetAccess.CALLER), query.bool().filter());
    assertEquals("deleted", query.bool().must().get(0).term().field());
  }

  /** Stands in for the caller's search access: a filter only it adds. */
  private static final class EntitiesWithLimitOffsetAccess {
    static final Query CALLER = Query.of(q -> q.term(t -> t.field("callerAccess").value(true)));

    static Query restrict(Query query) {
      return Query.of(q -> q.bool(b -> b.must(query).filter(CALLER)));
    }
  }

  @Test
  void testSearchEREntitiesByKeyMapsHitsByFullyQualifiedName() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("table_search")).thenReturn("resolved.table");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
      when(searchResponse.hits()).thenReturn(hitsMetadata);
      when(hitsMetadata.hits()).thenReturn(List.of(firstHit, secondHit));
      when(firstHit.source())
          .thenReturn(
              EsUtils.toJsonData("{\"fullyQualifiedName\":\"sample.orders\",\"name\":\"orders\"}"));
      when(secondHit.source()).thenReturn(null);

      Map<String, Object> result =
          EsUtils.searchEREntitiesByKey(
              client,
              EntityRelationshipDirection.UPSTREAM,
              "table_search",
              "owner",
              Set.of("data-eng"),
              0,
              10,
              List.of("columns"));

      assertEquals(1, result.size());
      assertEquals("orders", ((Map<?, ?>) result.get("sample.orders")).get("name"));
    }
  }

  @Test
  void testSearchEREntityByKeyReturnsSingleMatch() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("table_search")).thenReturn("resolved.table");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
      when(searchResponse.hits()).thenReturn(hitsMetadata);
      when(hitsMetadata.hits()).thenReturn(List.of(firstHit));
      when(firstHit.source())
          .thenReturn(
              EsUtils.toJsonData("{\"fullyQualifiedName\":\"sample.orders\",\"name\":\"orders\"}"));

      Map<String, Object> result =
          EsUtils.searchEREntityByKey(
              client,
              EntityRelationshipDirection.UPSTREAM,
              "table_search",
              "owner",
              com.nimbusds.jose.util.Pair.of("data-eng", "sample.orders"),
              List.of());

      assertEquals("orders", result.get("name"));
    }
  }

  @Test
  void testSearchEREntityByKeyThrowsWhenMatchesAreMissing() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("table_search")).thenReturn("resolved.table");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
      when(searchResponse.hits()).thenReturn(hitsMetadata);
      when(hitsMetadata.hits()).thenReturn(List.of());

      assertThrows(
          SearchException.class,
          () ->
              EsUtils.searchEREntityByKey(
                  client,
                  EntityRelationshipDirection.UPSTREAM,
                  "table_search",
                  "owner",
                  com.nimbusds.jose.util.Pair.of("data-eng", "sample.orders"),
                  List.of()));
    }
  }

  @Test
  void testSearchEntitiesByKeyMapsLineageHits() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("lineage_search")).thenReturn("resolved.lineage");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
      when(searchResponse.hits()).thenReturn(hitsMetadata);
      when(hitsMetadata.hits()).thenReturn(List.of(firstHit));
      when(firstHit.source())
          .thenReturn(
              EsUtils.toJsonData(
                  "{\"fullyQualifiedName\":\"sample.orders\",\"direction\":\"upstream\"}"));

      Map<String, Object> result =
          EsUtils.searchEntitiesByKey(
              client,
              LineageDirection.UPSTREAM,
              "lineage_search",
              "fromEntity",
              Set.of("sample.dashboard"),
              1,
              5,
              List.of("owners"));

      assertEquals(1, result.size());
      assertEquals("upstream", ((Map<?, ?>) result.get("sample.orders")).get("direction"));
    }
  }

  @Test
  void testSearchEntityByKeyKeepsMissingNodesAsSearchFailures() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("lineage_search")).thenReturn("resolved.lineage");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
      when(searchResponse.hits()).thenReturn(hitsMetadata);
      when(hitsMetadata.hits()).thenReturn(List.of());

      SearchException error =
          assertThrows(
              SearchException.class,
              () ->
                  EsUtils.searchEntityByKey(
                      client,
                      null,
                      "lineage_search",
                      FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
                      Pair.of("missing-hash", "sample.missing_dashboard"),
                      List.of()));

      assertEquals(500, error.getResponse().getStatus());
      assertInstanceOf(MissingLineageEntityException.class, error);
      assertTrue(error.getMessage().contains("sample.missing_dashboard"));
    }
  }

  @Test
  void testSearchEntityByKeyPreservesSearchFailure() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("lineage_search")).thenReturn("resolved.lineage");
      IOException failure = new IOException("Search backend unavailable");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenThrow(failure);

      assertSame(
          failure,
          assertThrows(
              IOException.class,
              () ->
                  EsUtils.searchEntityByKey(
                      client,
                      null,
                      "lineage_search",
                      FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
                      Pair.of("missing-hash", "sample.missing_dashboard"),
                      List.of())));
    }
  }

  @Test
  void testSearchEntityByKeyThrowsWhenMultipleMatchesExist() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("lineage_search")).thenReturn("resolved.lineage");
      when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(searchResponse);
      when(searchResponse.hits()).thenReturn(hitsMetadata);
      when(hitsMetadata.hits()).thenReturn(List.of(firstHit, secondHit));
      when(firstHit.source())
          .thenReturn(EsUtils.toJsonData("{\"fullyQualifiedName\":\"sample.orders\"}"));
      when(secondHit.source())
          .thenReturn(EsUtils.toJsonData("{\"fullyQualifiedName\":\"sample.marketing\"}"));

      assertThrows(
          SearchException.class,
          () ->
              EsUtils.searchEntityByKey(
                  client,
                  LineageDirection.DOWNSTREAM,
                  "lineage_search",
                  "fromEntity",
                  com.nimbusds.jose.util.Pair.of("sample.dashboard", "sample.orders"),
                  List.of()));
    }
  }

  @Test
  void enrichIndexMappingThrowsOnNullOrEmptyInput() {
    assertThrows(
        IllegalArgumentException.class, () -> EsUtils.enrichIndexMappingForElasticsearch(null));
    assertThrows(
        IllegalArgumentException.class, () -> EsUtils.enrichIndexMappingForElasticsearch(""));
  }

  @Test
  void enrichIndexMappingSkipsEmbeddingWhenFingerprintFieldAbsent() {
    String mapping = "{\"mappings\":{\"properties\":{\"name\":{\"type\":\"keyword\"}}}}";
    String result = EsUtils.enrichIndexMappingForElasticsearch(mapping);
    assertFalse(
        result.contains("dense_vector"),
        "Should not add embedding when fingerprint field is absent");
  }

  @Test
  void enrichIndexMappingInjectsEmbeddingWhenFingerprintPresentAndVectorEnabled() {
    String mapping =
        "{\"mappings\":{\"properties\":{\"name\":{\"type\":\"keyword\"},\"fingerprint\":{\"type\":\"keyword\"}}}}";

    org.openmetadata.service.search.vector.client.EmbeddingClient mockEmbeddingClient =
        org.mockito.Mockito.mock(
            org.openmetadata.service.search.vector.client.EmbeddingClient.class);
    org.mockito.Mockito.when(mockEmbeddingClient.getDimension()).thenReturn(768);
    org.mockito.Mockito.when(mockEmbeddingClient.getModelId()).thenReturn("test-model");

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      org.mockito.Mockito.when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      org.mockito.Mockito.when(searchRepository.getEmbeddingClient())
          .thenReturn(mockEmbeddingClient);

      String result = EsUtils.enrichIndexMappingForElasticsearch(mapping);

      assertTrue(result.contains("\"dense_vector\""), "Should add dense_vector field");
      assertTrue(result.contains("\"dims\":768"), "Should set correct dimension");
      assertTrue(
          result.contains("\"embedding_model\":\"test-model\""),
          "Should add _meta.embedding_model");
      assertTrue(
          result.contains("\"embedding_dimension\":768"), "Should add _meta.embedding_dimension");
    }
  }

  @Test
  void enrichIndexMappingThrowsWhenMetaDimensionMismatchesClient() {
    // dense_vector.dims is immutable on an existing ES index. If the embedding
    // client reports a different dimension than what the index was built with,
    // silently rewriting dims would either be rejected by ES (putMapping) or
    // produce a mapping that disagrees with stored vectors. Must hard-fail.
    String mapping =
        "{\"mappings\":{"
            + "\"_meta\":{\"embedding_model\":\"old-model\",\"embedding_dimension\":384},"
            + "\"properties\":{\"name\":{\"type\":\"keyword\"},\"fingerprint\":{\"type\":\"keyword\"}}"
            + "}}";

    org.openmetadata.service.search.vector.client.EmbeddingClient mockEmbeddingClient =
        org.mockito.Mockito.mock(
            org.openmetadata.service.search.vector.client.EmbeddingClient.class);
    org.mockito.Mockito.when(mockEmbeddingClient.getDimension()).thenReturn(1536);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      org.mockito.Mockito.when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      org.mockito.Mockito.when(searchRepository.getEmbeddingClient())
          .thenReturn(mockEmbeddingClient);

      IllegalStateException ex =
          assertThrows(
              IllegalStateException.class,
              () -> EsUtils.enrichIndexMappingForElasticsearch(mapping));
      assertTrue(
          ex.getMessage().contains("384") && ex.getMessage().contains("1536"),
          "Exception message must include both old and new dimensions");
      assertTrue(
          ex.getMessage().toLowerCase().contains("reindex"),
          "Exception message must direct the operator to reindex");
    }
  }

  @Test
  void enrichIndexMappingThrowsWhenExistingEmbeddingDimsDiffersFromClient() {
    // Index already has properties.embedding with dims=384 but no _meta block.
    // dense_vector.dims is immutable, so we must hard-fail rather than rewrite
    // (which would either be rejected by ES putMapping or corrupt search).
    String mapping =
        "{\"mappings\":{"
            + "\"properties\":{"
            + "\"name\":{\"type\":\"keyword\"},"
            + "\"fingerprint\":{\"type\":\"keyword\"},"
            + "\"embedding\":{\"type\":\"dense_vector\",\"dims\":384,\"index\":true,\"similarity\":\"cosine\"}"
            + "}"
            + "}}";

    org.openmetadata.service.search.vector.client.EmbeddingClient mockEmbeddingClient =
        org.mockito.Mockito.mock(
            org.openmetadata.service.search.vector.client.EmbeddingClient.class);
    org.mockito.Mockito.when(mockEmbeddingClient.getDimension()).thenReturn(1536);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      org.mockito.Mockito.when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      org.mockito.Mockito.when(searchRepository.getEmbeddingClient())
          .thenReturn(mockEmbeddingClient);

      IllegalStateException ex =
          assertThrows(
              IllegalStateException.class,
              () -> EsUtils.enrichIndexMappingForElasticsearch(mapping));
      assertTrue(
          ex.getMessage().contains("384") && ex.getMessage().contains("1536"),
          "Exception message must include both old and new dimensions");
      assertTrue(
          ex.getMessage().toLowerCase().contains("reindex"),
          "Exception message must direct the operator to reindex");
    }
  }

  @Test
  void enrichIndexMappingPreservesExistingMetaFields() {
    // Existing _meta has user/build metadata that must survive enrichment.
    // Embedding dimension matches client so no mismatch path is triggered.
    String mapping =
        "{\"mappings\":{"
            + "\"_meta\":{"
            + "\"embedding_dimension\":384,"
            + "\"build_version\":\"1.13.0\","
            + "\"custom_tag\":\"keep-me\""
            + "},"
            + "\"properties\":{\"name\":{\"type\":\"keyword\"},\"fingerprint\":{\"type\":\"keyword\"}}"
            + "}}";

    org.openmetadata.service.search.vector.client.EmbeddingClient mockEmbeddingClient =
        org.mockito.Mockito.mock(
            org.openmetadata.service.search.vector.client.EmbeddingClient.class);
    org.mockito.Mockito.when(mockEmbeddingClient.getDimension()).thenReturn(384);
    org.mockito.Mockito.when(mockEmbeddingClient.getModelId()).thenReturn("new-model");

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      org.mockito.Mockito.when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
      org.mockito.Mockito.when(searchRepository.getEmbeddingClient())
          .thenReturn(mockEmbeddingClient);

      String result = EsUtils.enrichIndexMappingForElasticsearch(mapping);

      assertTrue(
          result.contains("\"build_version\":\"1.13.0\""),
          "Existing _meta.build_version must be preserved");
      assertTrue(
          result.contains("\"custom_tag\":\"keep-me\""),
          "Existing _meta.custom_tag must be preserved");
      assertTrue(
          result.contains("\"embedding_model\":\"new-model\""),
          "_meta.embedding_model must be upserted");
      assertTrue(
          result.contains("\"embedding_dimension\":384"),
          "_meta.embedding_dimension must be present");
    }
  }

  @Test
  void testSearchEntitiesUsesResolvedAliasAndPostFilter() throws Exception {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      when(searchRepository.getIndexOrAliasName("table_search")).thenReturn("resolved.table");
      ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
      when(client.search(requestCaptor.capture(), eq(JsonData.class))).thenReturn(searchResponse);

      SearchResponse<JsonData> result =
          EsUtils.searchEntities(client, "table_search", "owner:bot", true);

      assertSame(searchResponse, result);
      SearchRequest request = requestCaptor.getValue();
      assertTrue(request.index().contains("resolved.table"));
      assertEquals(10000, request.size());
      assertNotNull(request.postFilter());
    }
  }

  private static final String VECTOR_MAPPING =
      "{\"mappings\":{\"properties\":{\"fingerprint\":{\"type\":\"keyword\"}}}}";

  private static JsonNode embeddingOf(String mapping) {
    return JsonUtils.readTree(mapping).path("mappings").path("properties").path("embedding");
  }

  private void withEmbeddingClient(Runnable test) {
    EmbeddingClient embeddings = mock(EmbeddingClient.class);
    when(embeddings.getDimension()).thenReturn(8);
    lenient().when(embeddings.getModelId()).thenReturn("test-model");
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    when(searchRepository.getEmbeddingClient()).thenReturn(embeddings);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      test.run();
    }
  }

  @Test
  void aNewEmbeddingField_getsThePinnedHnswOptions() {
    withEmbeddingClient(
        () -> {
          JsonNode options =
              embeddingOf(EsUtils.enrichIndexMappingForElasticsearch(VECTOR_MAPPING))
                  .path("index_options");
          assertEquals("hnsw", options.path("type").asText());
          assertEquals(48, options.path("m").asInt());
          assertEquals(256, options.path("ef_construction").asInt());
        });
  }

  @Test
  void anExistingEmbeddingField_keepsItsOwnOptions() {
    String existing =
        "{\"mappings\":{\"properties\":{\"fingerprint\":{\"type\":\"keyword\"},"
            + "\"embedding\":{\"type\":\"dense_vector\",\"dims\":8,"
            + "\"index_options\":{\"type\":\"int8_hnsw\"}}}}}";
    withEmbeddingClient(
        () ->
            assertEquals(
                "int8_hnsw",
                embeddingOf(EsUtils.enrichIndexMappingForElasticsearch(existing))
                    .path("index_options")
                    .path("type")
                    .asText()));
  }

  @Test
  void aMappingUpdate_leavesOutAnEmbeddingTheLiveIndexAlreadyMaps() {
    withEmbeddingClient(
        () -> {
          JsonNode mappings =
              JsonUtils.readTree(
                      EsUtils.enrichIndexMappingForElasticsearchUpdate(
                          VECTOR_MAPPING, () -> new LiveEmbeddingField(true, Set.of(8))))
                  .path("mappings");
          assertFalse(mappings.path("properties").has("embedding"));
          assertTrue(mappings.path("properties").has("fingerprint"));
          assertEquals(8, mappings.path("_meta").path("embedding_dimension").asInt());
        });
  }

  @Test
  void aMappingUpdate_addsThePinnedEmbeddingWhenTheLiveIndexHasNone() {
    withEmbeddingClient(
        () -> {
          JsonNode embedding =
              embeddingOf(
                  EsUtils.enrichIndexMappingForElasticsearchUpdate(
                      VECTOR_MAPPING, () -> LiveEmbeddingField.NOT_MAPPED));
          assertEquals(8, embedding.path("dims").asInt());
          assertEquals("hnsw", embedding.path("index_options").path("type").asText());
          assertEquals(48, embedding.path("index_options").path("m").asInt());
        });
  }

  @Test
  void aMappingUpdate_failsWhenTheLiveEmbeddingHasAnotherDimension() {
    withEmbeddingClient(
        () ->
            assertThrows(
                IllegalStateException.class,
                () ->
                    EsUtils.enrichIndexMappingForElasticsearchUpdate(
                        VECTOR_MAPPING, () -> new LiveEmbeddingField(true, Set.of(384)))));
  }

  @Test
  void aMappingUpdate_withoutEmbeddings_neverReadsTheLiveIndex() {
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(false);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      String updated =
          EsUtils.enrichIndexMappingForElasticsearchUpdate(
              VECTOR_MAPPING,
              () -> {
                throw new AssertionError("the live mapping must not be read");
              });
      assertFalse(embeddingOf(updated).isObject());
    }
  }
}
