package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Response;
import es.co.elastic.clients.transport.rest5_client.low_level.ResponseException;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.lang3.function.FailableRunnable;
import org.apache.hc.core5.http.HttpEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.client.EmbeddingUnavailableException;
import org.openmetadata.service.search.vector.utils.DTOs;
import org.openmetadata.service.search.vector.utils.EmbeddedEntityTypes;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.slf4j.LoggerFactory;

class ElasticSearchVectorServiceTest {

  private static final String EMPTY_HITS_RESPONSE =
      "{\"hits\":{\"total\":{\"value\":0},\"hits\":[]}}";

  private ElasticSearchVectorService vectorService;
  private ElasticsearchClient mockEsClient;
  private Rest5Client mockRestClient;
  private EmbeddingClient mockEmbeddingClient;

  @BeforeEach
  void setup() throws Exception {
    mockEsClient = mock(ElasticsearchClient.class);
    Rest5ClientTransport mockTransport = mock(Rest5ClientTransport.class);
    mockRestClient = mock(Rest5Client.class);

    when(mockEsClient._transport()).thenReturn(mockTransport);
    when(mockTransport.restClient()).thenReturn(mockRestClient);

    mockEmbeddingClient = mock(EmbeddingClient.class);
    when(mockEmbeddingClient.embed(any(String.class))).thenReturn(new float[] {0.1f, 0.2f, 0.3f});
    when(mockEmbeddingClient.embedQuery(any(String.class)))
        .thenReturn(new float[] {0.1f, 0.2f, 0.3f});

    vectorService = new ElasticSearchVectorService(mockEsClient, mockEmbeddingClient, cleanup);
  }

  // Entity ids the database no longer holds live, and the cleanups a promotion started.
  private final Set<String> deletedEntities = ConcurrentHashMap.newKeySet();
  private final List<Runnable> startedCleanups = new ArrayList<>();
  private final List<Runnable> scheduledChecks = new ArrayList<>();
  private final ChunkIndexCleanup cleanup =
      new ChunkIndexCleanup(
          (entityType, ids) ->
              ids.stream().filter(id -> !deletedEntities.contains(id)).collect(Collectors.toSet()),
          () -> mock(ChunkSetHealRunner.Lease.class),
          startedCleanups::add,
          (period, check) -> scheduledChecks.add(check));

  private final ListAppender<ILoggingEvent> serviceLog = new ListAppender<>();

  @BeforeEach
  void captureServiceLog() {
    serviceLog.start();
    ((Logger) LoggerFactory.getLogger(AbstractVectorIndexService.class)).addAppender(serviceLog);
  }

  @AfterEach
  void releaseServiceLog() {
    ((Logger) LoggerFactory.getLogger(AbstractVectorIndexService.class)).detachAppender(serviceLog);
  }

  @Test
  void readableAnchorsAreResolvedOnceAndReachEveryOverfetchPage() throws Exception {
    String anchorId = UUID.randomUUID().toString();
    AtomicInteger resolutions = new AtomicInteger();
    ElasticSearchVectorService service =
        new ElasticSearchVectorService(
            mockEsClient,
            mockEmbeddingClient,
            2,
            parameters -> {
              resolutions.incrementAndGet();
              return Set.of(anchorId);
            });
    String firstPage =
        "{\"hits\":{\"total\":{\"value\":2},\"hits\":[{\"_score\":0.9,\"_source\":{\"parentId\":\"first\"}}]}}";
    String secondPage =
        "{\"hits\":{\"total\":{\"value\":2},\"hits\":[{\"_score\":0.8,\"_source\":{\"parentId\":\"second\"}}]}}";
    mockRestClientResponseSequence(firstPage, secondPage);
    SubjectContext subject =
        new SubjectContext(new User().withId(UUID.randomUUID()).withName("reader"), null);
    VectorSearchParameters parameters =
        new VectorSearchParameters(
            "orders",
            Map.of("primaryEntityId", List.of(anchorId)),
            1,
            0,
            10,
            0,
            null,
            subject,
            null);

    DTOs.VectorSearchResponse response = service.search(parameters);

    assertEquals(1, resolutions.get());
    assertEquals("first", response.hits.getFirst().get("parentId"));
    assertTrue(response.hasMore);
    ArgumentCaptor<Request> captor = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, times(2)).performRequest(captor.capture());
    List<Request> requests = captor.getAllValues();
    for (int i = 0; i < requests.size(); i++) {
      try (var content = requests.get(i).getEntity().getContent()) {
        var body = JsonUtils.readTree(new String(content.readAllBytes(), StandardCharsets.UTF_8));
        String visibility = body.path("knn").path("filter").path("bool").path("filter").toString();
        assertTrue(visibility.contains("\"anchorId\":[\"" + anchorId + "\"]"), visibility);
        assertEquals(i, body.path("from").asInt());
      }
    }
  }

  @Test
  void searchEmbedsTheQueryAsAQueryNotADocument() throws Exception {
    // Providers that distinguish the two (Cohere on Bedrock: search_query vs search_document)
    // return a worse vector for a question embedded as a document, so the query path must not
    // fall back to embed(). The OpenSearch path has always used embedQuery.
    mockRestClientResponse(EMPTY_HITS_RESPONSE);

    vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    verify(mockEmbeddingClient).embedQuery("test query");
    verify(mockEmbeddingClient, never()).embed("test query");
  }

  /**
   * The 2-arg {@code updateEntityEmbeddings} overload must refuse ontology terms: the
   * release-aware writer needs the published release-snapshot body, and embedding from the mutable
   * working (draft) row would publish drafts into search with no publication check. Manual term
   * reindexing goes through the release-aware bulk writer (reindex). Mirrors the OpenSearch fix.
   */
  @Test
  void twoArgOverloadRefusesOntologyConceptWithoutWritingOrEmbedding() throws Exception {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent(
        "ontologyconcept", Entity.ONTOLOGY_CONCEPT);
    OntologyConcept term =
        new OntologyConcept()
            .withId(UUID.randomUUID())
            .withName("order")
            .withFullyQualifiedName("shop.order")
            .withDescription("A purchase")
            .withDeleted(false);

    Logger logger = (Logger) LoggerFactory.getLogger(AbstractVectorIndexService.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      vectorService.updateEntityEmbeddings(term, "entityIndex");

      verify(mockRestClient, never()).performRequest(any(Request.class));
      verify(mockEmbeddingClient, never()).embed(any(String.class));
      assertTrue(
          appender.list.stream()
              .anyMatch(
                  event ->
                      event.getLevel() == Level.WARN
                          && event.getFormattedMessage().contains("release-aware reindex path")),
          "must warn that term rebuilds go through the release-aware path");
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void testParentIdFallbackToDocIdIsWrittenIntoResultMap() throws Exception {
    // _source has no parentId; collectSearchHits falls back to the document _id for grouping.
    // The fallback must also be persisted into the hit map — SemanticSearchTool.cleanHit
    // (MCP consumer) does copyIfPresent("parentId"), so a missing key silently drops it
    // from MCP responses.
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 1},
            "hits": [
              {"_id": "doc-fallback-id", "_score": 0.9, "_source": {"chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    assertEquals(1, results.hits.size());
    Map<String, Object> hit = results.hits.get(0);
    assertEquals(
        "doc-fallback-id",
        hit.get("parentId"),
        "Result map must carry the fallback parentId (= _id) when _source has none");
  }

  @Test
  void testChunksWithoutParentIdGroupedByDocumentId() throws Exception {
    // Chunks without parentId in _source fall back to the document's _id field
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 3},
            "hits": [
              {"_score": 0.9, "_source": {"parentId": "p1", "chunkIndex": 0}},
              {"_id": "orphan-123", "_score": 0.8, "_source": {"chunkIndex": 0, "text": "orphan chunk"}},
              {"_score": 0.7, "_source": {"parentId": "p2", "chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    assertEquals(
        3, results.hits.size(), "Orphan chunk should be included, grouped by document _id");
  }

  @Test
  void testEmptyHitsResponseReturnsEmptyList() throws Exception {
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 0},
            "hits": []
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    assertNotNull(results);
    assertTrue(results.hits.isEmpty(), "Empty hits should return empty list");
  }

  @Test
  void testFromSkipsParentsNotChunks() throws Exception {
    // from=1 should skip 1 parent (p1), not 1 raw chunk
    // size=2, from=1 → requestedParents=4; 4 distinct parents in response exits loop after 1 page
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 4},
            "hits": [
              {"_score": 0.9, "_source": {"parentId": "p1", "chunkIndex": 0}},
              {"_score": 0.8, "_source": {"parentId": "p2", "chunkIndex": 0}},
              {"_score": 0.7, "_source": {"parentId": "p3", "chunkIndex": 0}},
              {"_score": 0.6, "_source": {"parentId": "p4", "chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 2, 1, 100, 0.0);

    assertEquals(2, results.hits.size(), "Should return 2 parents after skipping 1");
    assertEquals("p2", results.hits.get(0).get("parentId"));
    assertEquals("p3", results.hits.get(1).get("parentId"));
  }

  @Test
  void testHasMoreTrueWhenExtraParentFetched() throws Exception {
    // size=2, from=0 → requestedParents=3; 4 parents fetched → hasMore=true
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 4},
            "hits": [
              {"_score": 0.9, "_source": {"parentId": "p1", "chunkIndex": 0}},
              {"_score": 0.8, "_source": {"parentId": "p2", "chunkIndex": 0}},
              {"_score": 0.7, "_source": {"parentId": "p3", "chunkIndex": 0}},
              {"_score": 0.6, "_source": {"parentId": "p4", "chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 2, 0, 100, 0.0);

    assertEquals(2, results.hits.size());
    assertTrue(results.hasMore, "hasMore should be true when extra parent was fetched");
  }

  @Test
  void testHasMoreFalseWhenNoExtraParent() throws Exception {
    // size=10, from=0 → requestedParents=11; only 2 parents available → hasMore=false
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 2},
            "hits": [
              {"_score": 0.9, "_source": {"parentId": "p1", "chunkIndex": 0}},
              {"_score": 0.8, "_source": {"parentId": "p2", "chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    assertEquals(2, results.hits.size());
    assertFalse(results.hasMore, "hasMore should be false when fewer parents than requested");
  }

  @Test
  void testTotalHitsPopulatedFromResponse() throws Exception {
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 3},
            "hits": [
              {"_score": 0.9, "_source": {"parentId": "p1", "chunkIndex": 0}},
              {"_score": 0.8, "_source": {"parentId": "p2", "chunkIndex": 0}},
              {"_score": 0.7, "_source": {"parentId": "p3", "chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    assertEquals(Long.valueOf(3), results.totalHits);
  }

  @Test
  void testTotalHitsNullWhenMissingFromResponse() throws Exception {
    // No "total" field in first response; second call returns empty to terminate the loop
    String esResponse =
        """
        {
          "hits": {
            "hits": [
              {"_score": 0.9, "_source": {"parentId": "p1", "chunkIndex": 0}}
            ]
          }
        }
        """;

    mockRestClientResponseSequence(esResponse, EMPTY_HITS_RESPONSE);

    DTOs.VectorSearchResponse results =
        vectorService.search("test query", Map.of(), 10, 0, 100, 0.0);

    assertNull(results.totalHits, "totalHits should be null when not present in response");
  }

  @Test
  void testGetExistingFingerprintReturnsNullWhenNotFound() throws Exception {
    String esResponse = "{\"hits\":{\"total\":{\"value\":0},\"hits\":[]}}";

    mockRestClientResponse(esResponse);

    String fingerprint = vectorService.getExistingFingerprint("vector_search_index", "unknown-id");

    assertNull(fingerprint, "Should return null when no fingerprint found");
  }

  @Test
  void testGetExistingFingerprintReturnsValueWhenFound() throws Exception {
    String esResponse =
        """
        {
          "hits": {
            "total": {"value": 1},
            "hits": [
              {"_source": {"fingerprint": "abc123"}}
            ]
          }
        }
        """;

    mockRestClientResponse(esResponse);

    String fingerprint =
        vectorService.getExistingFingerprint("vector_search_index", "some-entity-id");

    assertEquals("abc123", fingerprint);
  }

  @Test
  void testGetExistingFingerprintsBatchReturnsEmptyForNullInput() {
    Map<String, String> result = vectorService.getExistingFingerprintsBatch("index", null);
    assertTrue(result.isEmpty());
  }

  @Test
  void testGetExistingFingerprintsBatchReturnsEmptyForEmptyInput() {
    Map<String, String> result =
        vectorService.getExistingFingerprintsBatch("index", java.util.List.of());
    assertTrue(result.isEmpty());
  }

  @Test
  void aClientErrorWithoutABodySurfacesItsStatus() throws Exception {
    // Some Elasticsearch endpoints answer 4xx with no entity at all.
    Response noBody = mock(Response.class);
    when(noBody.getStatusCode()).thenReturn(400);
    when(noBody.getEntity()).thenReturn(null);
    when(mockRestClient.performRequest(any(Request.class))).thenReturn(noBody);

    RuntimeException error =
        assertThrows(
            RuntimeException.class,
            () -> vectorService.executeGenericRequest("GET", "/_some/path", null));

    assertEquals("Elasticsearch generic request failed", error.getMessage());
    assertEquals(
        "Elasticsearch request failed with status 400: no body", error.getCause().getMessage());
  }

  @Test
  void aServerErrorThrownByTheClientSurfacesItsStatusAndBody() throws Exception {
    // Rest5Client returns 4xx responses but throws 5xx ones.
    ResponseException thrown = mock(ResponseException.class);
    Response unavailable = response(503, "{\"error\":\"unavailable\"}");
    when(thrown.getResponse()).thenReturn(unavailable);
    when(mockRestClient.performRequest(any(Request.class))).thenThrow(thrown);

    RuntimeException error =
        assertThrows(
            RuntimeException.class,
            () -> vectorService.executeGenericRequest("GET", "/_some/path", null));

    assertEquals(
        "Elasticsearch request failed with status 503: {\"error\":\"unavailable\"}",
        error.getCause().getMessage());
  }

  @Test
  void aNonIoClientFailureIsWrappedWithItsCause() throws Exception {
    final var cause = new IllegalStateException("search client is closed");
    when(mockRestClient.performRequest(any(Request.class))).thenThrow(cause);

    final var failure =
        assertThrowsExactly(
            RuntimeException.class,
            () -> vectorService.executeGenericRequest("GET", "/_some/path", null));

    assertEquals("Elasticsearch generic request failed", failure.getMessage());
    assertSame(cause, failure.getCause());
  }

  @Test
  void theChunkIndexMapsTheEmbeddingAsADenseVector() throws Exception {
    when(mockEmbeddingClient.getDimension()).thenReturn(3);
    Response noSuchIndex = response(404, "{\"status\":404}");
    answerByEndpointSuffix(Map.of("/_alias", noSuchIndex));

    vectorService.writeEntityChunks("parent-1", List.of(), null);

    JsonNode index = bodyOf(sentRequest("PUT", "/data_asset_embeddings_chunks"));
    JsonNode properties = index.path("mappings").path("properties");
    assertEquals(
        "{\"type\":\"dense_vector\",\"dims\":3,\"index\":true,\"similarity\":\"cosine\","
            + "\"index_options\":{\"type\":\"hnsw\",\"m\":48,\"ef_construction\":256}}",
        properties.path("embedding").toString(),
        "a new chunk index pins the OpenSearch HNSW options");
    assertEquals("{\"type\":\"keyword\"}", properties.path("parentId").toString());
    assertEquals("{\"dataAssetEmbeddings\":{}}", index.path("aliases").toString());
    assertFalse(
        index.has("settings"), "index.knn is an OpenSearch setting; Elasticsearch has none");
  }

  @Test
  void passagesOfOneParentComeFromAKnnSearchFilteredToItsChunks() throws Exception {
    Response chunkHits =
        response(
            200,
            "{\"hits\":{\"hits\":[{\"_source\":{\"textToLLMContext\":\"Retention is 30 days\"}}]}}");
    answerByEndpointSuffix(Map.of("/_search", chunkHits));

    List<String> passages = vectorService.searchChunksByParent("parent-1", "retention", 2, null);

    assertEquals(List.of("Retention is 30 days"), passages);
    JsonNode search = bodyOf(sentRequest("POST", "/data_asset_embeddings_chunks/_search"));
    JsonNode knn = search.path("knn");
    assertEquals(2, search.path("size").asInt());
    assertFalse(search.has("query"), "Elasticsearch takes knn as a top-level clause");
    assertEquals("embedding", knn.path("field").asText());
    assertEquals("[0.1,0.2,0.3]", knn.path("query_vector").toString());
    assertEquals(2, knn.path("k").asInt());
    assertEquals(100, knn.path("num_candidates").asInt());
    assertEquals(
        "[{\"term\":{\"deleted\":false}},{\"term\":{\"parentId\":\"parent-1\"}}]",
        knn.path("filter").path("bool").path("must").toString());
  }

  @Test
  void strictPassageSearchPropagatesSearchRequestFailure() throws Exception {
    answerByEndpointSuffix(Map.of("/_search", response(503, "{\"error\":\"unavailable\"}")));

    assertEquals(
        List.of(), vectorService.searchChunkHitsByParent("parent-1", "retention", 2, null));
    final var failure =
        assertThrows(
            UncheckedIOException.class,
            () -> vectorService.requireChunkHitsByParent("parent-1", "retention", 2, null));
    assertEquals(
        "Elasticsearch request failed with status 503: {\"error\":\"unavailable\"}",
        failure.getCause().getMessage());
  }

  @Test
  void strictPassageSearchReportsMemoryLookupFailure() throws Exception {
    String parent = UUID.randomUUID().toString();
    String hits =
        """
        {"hits":{"hits":[{"_source":{"entityType":"contextMemory","parentId":"%s",
        "textToLLMContext":"sample"}}]}}
        """
            .formatted(parent);
    answerByEndpointSuffix(Map.of("/_search", response(200, hits)));
    var outage = new IllegalStateException("memory store unavailable");

    try (MockedStatic<Entity> entities = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entities.when(() -> Entity.getEntityRepository(Entity.CONTEXT_MEMORY)).thenThrow(outage);
      var failure =
          assertThrows(
              IOException.class,
              () -> vectorService.requireChunkHitsByParent(parent, "sample", 2, null));
      assertSame(outage, failure.getCause());
      assertEquals(List.of(), vectorService.searchChunkHitsByParent(parent, "sample", 2, null));
    }
  }

  @Test
  void vectorSearchReportsMemoryLookupFailure() throws Exception {
    String hits =
        """
        {"hits":{"total":{"value":2},"hits":[{"_source":{"entityType":"contextMemory",
        "parentId":"%s"}}]}}
        """
            .formatted(UUID.randomUUID());
    answerByEndpointSuffix(Map.of("/_search", response(200, hits)));
    var outage = new IllegalStateException("memory store unavailable");

    try (MockedStatic<Entity> entities = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entities.when(() -> Entity.getEntityRepository(Entity.CONTEXT_MEMORY)).thenThrow(outage);
      var failure =
          assertThrows(
              RuntimeException.class, () -> vectorService.search("sample", Map.of(), 1, 0, 10, 0));
      assertEquals("Vector search failed", failure.getMessage());
      assertSame(outage, failure.getCause().getCause());
    }
    verify(mockRestClient, times(1)).performRequest(any(Request.class));
  }

  @Test
  void vectorSearchOmitsTheTotalAndKeepsHasMoreAfterRefilling() throws Exception {
    mockRestClientResponseSequence(
        """
        {"hits":{"total":{"value":3},"hits":[{"_source":{"entityType":"contextMemory",
        "parentId":"unknown"}}]}}
        """,
        """
        {"hits":{"total":{"value":3},"hits":[{"_source":{"parentId":"first"}},
        {"_source":{"parentId":"second"}}]}}
        """);

    var page = vectorService.search("sample", Map.of(), 1, 0, 10, 0);

    assertEquals("first", page.hits.getFirst().get("parentId"));
    assertTrue(page.hasMore);
    assertNull(page.totalHits);
  }

  @Test
  void strictPassageSearchPropagatesEmbeddingFailure() throws Exception {
    answerByEndpointSuffix(Map.of());
    final var failure = new EmbeddingUnavailableException("embedding circuit is open");
    when(mockEmbeddingClient.embedQuery("retention")).thenThrow(failure);

    assertEquals(
        List.of(), vectorService.searchChunkHitsByParent("parent-1", "retention", 2, null));
    assertSame(
        failure,
        assertThrows(
            EmbeddingUnavailableException.class,
            () -> vectorService.requireChunkHitsByParent("parent-1", "retention", 2, null)));
  }

  @Test
  void providerFailureIsAnEmbeddingOutageForStrictPassageSearch() throws Exception {
    answerByEndpointSuffix(Map.of());
    final var cause = new IllegalStateException("embedding provider failed");
    when(mockEmbeddingClient.embedQuery("retention")).thenThrow(cause);

    assertEquals(
        List.of(), vectorService.searchChunkHitsByParent("parent-1", "retention", 2, null));
    final var failure =
        assertThrows(
            EmbeddingUnavailableException.class,
            () -> vectorService.requireChunkHitsByParent("parent-1", "retention", 2, null));
    assertSame(cause, failure.getCause());
    assertTrue(failure.getMessage().contains(cause.getMessage()), failure.getMessage());
  }

  @Test
  void aSearchWithAThresholdNeverAsksForMoreThanKHitsPerPage() throws Exception {
    answerByEndpointSuffix(Map.of("/_search", response(200, EMPTY_HITS_RESPONSE)));

    vectorService.search("retention", Map.of(), 10, 0, 5, 0.5);

    JsonNode search = bodyOf(sentRequest("POST", "/dataAssetEmbeddings/_search"));
    assertEquals(5, search.path("size").asInt());
    assertEquals(5, search.path("knn").path("k").asInt());
  }

  @Test
  void anUnwritableChunkIndexStillRefreshesTheEntityDocEmbedding() throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(true);
    when(mockEmbeddingClient.getDimension()).thenReturn(3);
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("svc.db.schema.orders")
            .withDescription("Orders placed online")
            .withUpdatedAt(1L);
    String parentId = table.getId().toString();
    String fingerprint = VectorDocBuilder.computeFingerprintForEntity(table);
    answerByEndpointSuffix(
        Map.of(
            "/_alias", response(404, "{\"status\":404}"),
            "/data_asset_embeddings_chunks", response(503, "{\"error\":\"max shards\"}")));

    vectorService.backfillEntityChunks(table, null);
    vectorService.updateEntityEmbeddings(table, "table_search_index");

    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    assertTrue(
        sent.getAllValues().stream().noneMatch(r -> r.getEndpoint().endsWith("/_bulk")),
        "no chunk document may be written while the chunk index is missing");
    JsonNode update =
        bodyOf(
            sentRequest(
                "POST", "/table_search_index/_update/" + parentId + "?retry_on_conflict=3"));
    assertEquals(fingerprint, update.path("doc").path("fingerprint").asText());
    assertEquals("[0.1,0.2,0.3]", update.path("doc").path("embedding").toString());
  }

  @Test
  void anOntologyTermKeepsItsVectorOnItsTermDocumentAndWritesNoChunk() throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(true);
    when(mockEmbeddingClient.getDimension()).thenReturn(3);
    OntologyConcept concept =
        spy(
            new OntologyConcept()
                .withId(UUID.randomUUID())
                .withName("Customer")
                .withDescription("A person who buys"));
    doReturn(
            new EntityReference()
                .withId(concept.getId())
                .withName("Customer")
                .withType(Entity.ONTOLOGY_CONCEPT))
        .when(concept)
        .getEntityReference();
    String termIndex = "ontology_concept_search_index";
    String releaseBody = "Customer: A person who buys";
    answerByEndpointSuffix(Map.of());

    try (MockedStatic<OntologyTermSearch> terms =
        mockStatic(OntologyTermSearch.class, CALLS_REAL_METHODS)) {
      terms
          .when(() -> OntologyTermSearch.writeCurrentEmbedding(any(), any(), any()))
          .thenAnswer(
              invocation -> {
                invocation.<FailableRunnable<?>>getArgument(2).run();
                return null;
              });
      vectorService.updateEntityEmbeddingChunks(concept);
      vectorService.updateEntityEmbeddings(concept, termIndex, releaseBody);
    }

    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    assertTrue(
        sent.getAllValues().stream()
            .noneMatch(
                r -> r.getEndpoint().endsWith("/_bulk") || r.getEndpoint().contains("chunks")),
        "Elasticsearch keeps no ontology chunk index");
    JsonNode update =
        bodyOf(
            sentRequest(
                "POST", "/" + termIndex + "/_update/" + concept.getId() + "?retry_on_conflict=3"));
    assertEquals(
        VectorDocBuilder.computeFingerprintForEntity(concept, releaseBody),
        update.path("doc").path("fingerprint").asText());
  }

  @Test
  void aReindexRetryMergesTheEmbeddingIntoTheEntityDocAndReportsWhetherItWasWritten()
      throws Exception {
    String entityId = UUID.randomUUID().toString();
    Map<String, Object> fields = Map.of("fingerprint", "fp", "embedding", List.of(0.1, 0.2, 0.3));
    String update = "/table_search_index_staged/_update/" + entityId + "?retry_on_conflict=3";
    answerByEndpointSuffix(Map.of());

    assertTrue(vectorService.writeEntityEmbedding("table_search_index_staged", entityId, fields));
    JsonNode doc = bodyOf(sentRequest("POST", update)).path("doc");
    assertEquals("fp", doc.path("fingerprint").asText());
    assertEquals("[0.1,0.2,0.3]", doc.path("embedding").toString());

    answerByEndpointSuffix(
        Map.of(update, response(404, "{\"error\":{\"type\":\"document_missing_exception\"}}")));
    assertFalse(vectorService.writeEntityEmbedding("table_search_index_staged", entityId, fields));
  }

  static Stream<Arguments> rejectedChunkBulks() throws Exception {
    return Stream.of(
        Arguments.of("an HTTP failure", response(503, "{\"error\":\"unavailable\"}")),
        Arguments.of(
            "an item failure in a 200",
            response(
                200,
                "{\"errors\":true,\"items\":[{\"index\":{\"status\":429,\"error\":"
                    + "{\"type\":\"es_rejected_execution_exception\"}}}]}")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rejectedChunkBulks")
  void aRejectedChunkBulkStillRefreshesTheEntityDocAndTheNextUpdateRewritesTheChunks(
      String failure, Response rejectedBulk) throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(true);
    when(mockEmbeddingClient.getDimension()).thenReturn(3);
    Table table = orders();
    String parentId = table.getId().toString();
    String fingerprint = VectorDocBuilder.computeFingerprintForEntity(table);
    answerByEndpointSuffix(
        Map.of("/_alias", response(404, "{\"status\":404}"), "/_bulk", rejectedBulk));

    vectorService.updateEntityEmbeddings(table, "table_search_index");

    JsonNode update =
        bodyOf(
            sentRequest(
                "POST", "/table_search_index/_update/" + parentId + "?retry_on_conflict=3"));
    assertEquals(fingerprint, update.path("doc").path("fingerprint").asText());
    assertEquals("[0.1,0.2,0.3]", update.path("doc").path("embedding").toString());
    assertTrue(
        logged(Level.ERROR, "Failed to write chunks for " + parentId), "the failure is logged");

    clearInvocations(mockRestClient);
    answerByEndpointSuffix(
        Map.of(
            "/table_search_index/_search",
            response(
                200,
                "{\"hits\":{\"hits\":[{\"_source\":{\"fingerprint\":\"" + fingerprint + "\"}}]}}"),
            "/_bulk",
            response(200, "{\"errors\":false,\"items\":[]}")));

    vectorService.updateEntityEmbeddings(table, "table_search_index");

    assertTrue(
        bodyText(sentRequest("POST", "/_bulk")).contains(parentId + "_0"),
        "the next update rewrites the chunks although the entity doc is current");
    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    assertTrue(
        sent.getAllValues().stream().noneMatch(r -> r.getEndpoint().contains("/_update/")),
        "a current entity doc is not updated again");
  }

  @Test
  void aChunkRejectedBesideTheHeaderNeverMovesTheHeaderForward() throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(true);
    when(mockEmbeddingClient.getDimension()).thenReturn(3);
    Table table = orders().withDescription("Orders placed online. ".repeat(300));
    String parentId = table.getId().toString();
    assertTrue(
        VectorDocBuilder.fromEntity(table, mockEmbeddingClient).size() > 1,
        "the entity spans several chunks");
    Response ok =
        response(
            200,
            "{\"errors\":false,\"items\":[{\"index\":{\"status\":201,\"_seq_no\":1,"
                + "\"_primary_term\":1}}]}");
    Response noAlias = response(404, "{\"status\":404}");
    Response nothingStored = nothingStored();
    Response rejected =
        response(
            200,
            "{\"errors\":true,\"items\":[{\"index\":{\"status\":429,\"error\":"
                + "{\"type\":\"es_rejected_execution_exception\"}}}]}");
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(
            invocation -> {
              Request request = invocation.getArgument(0);
              Response answer = request.getEndpoint().endsWith("/_alias") ? noAlias : ok;
              if (request.getEndpoint().endsWith(MGET)) {
                answer = nothingStored;
              }
              if ("/_bulk".equals(request.getEndpoint())
                  && bodyText(request).contains("\"_id\":\"" + parentId + "_1\"")) {
                answer = rejected;
              }
              return answer;
            });

    vectorService.updateEntityEmbeddings(table, "table_search_index");

    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    List<String> bulks = new ArrayList<>();
    for (Request request : sent.getAllValues()) {
      if (request.getEndpoint().equals("/_bulk")) {
        bulks.add(bodyText(request));
      }
    }
    assertEquals(
        5, bulks.size(), "the reservation, then the rejected bulk, tried four times, stops it");
    assertTrue(bulks.getFirst().contains("\"_id\":\"" + parentId + "_0\""), bulks::toString);
    assertFalse(
        bulks.getFirst().contains("\"fingerprint\""),
        "the reservation raises the count without marking the set current");
    for (String rejectedBulk : bulks.subList(1, bulks.size())) {
      assertTrue(rejectedBulk.contains("\"_id\":\"" + parentId + "_1\""), bulks::toString);
      assertFalse(
          rejectedBulk.contains("\"_id\":\"" + parentId + "_0\""),
          "the header is not written beside the rejected chunk");
    }
  }

  @Test
  void aMissedChunkWriteNeverBlocksPromotion() throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(true);
    when(mockEmbeddingClient.getDimension()).thenReturn(3);
    Table table = orders();
    answerByEndpointContaining(
        freshInstallRules("/_bulk", response(503, "{\"error\":\"unavailable\"}")));
    String staged = vectorService.beginStagedChunkRecreate();
    assertNotNull(staged);

    boolean written =
        vectorService.writeEntityChunks(
            table.getId().toString(),
            VectorDocBuilder.fromEntity(table, mockEmbeddingClient),
            staged);
    promoteEveryEntityIndex(staged);

    assertFalse(written, "the caller is told about the miss, to count and retry it");
    assertEquals(1, sentCount("POST", "/_aliases"), "the generation goes live");
  }

  @Test
  void aProviderFailureWithNoLiveChunksStillPromotes() throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(true);
    when(mockEmbeddingClient.embed(any(String.class))).thenThrow(new IllegalStateException("429"));
    answerByEndpointContaining(freshInstallRules(LIVE_READ, nothingStored()));
    String staged = vectorService.beginStagedChunkRecreate();

    boolean written = vectorService.backfillEntityChunks(orders(), staged);
    promoteEveryEntityIndex(staged);

    assertFalse(written);
    assertEquals(1, sentCount("POST", "/_aliases"), "the generation goes live");
  }

  @Test
  void anOpenCircuitSkipsTheProviderCallAndReportsTheMiss() throws Exception {
    when(mockEmbeddingClient.isAvailable()).thenReturn(false);
    String staged = vectorService.getChunkIndexName() + "_g1";
    vectorService.latchParticipantStagedTarget(staged);
    answerByEndpointContaining(rules(LIVE_READ, nothingStored()));

    boolean written = vectorService.backfillEntityChunks(orders(), staged);

    assertFalse(written);
    verify(mockEmbeddingClient, never()).embed(any(String.class));
  }

  @Test
  void aTypeWhoseEntityIndexStayedLiveKeepsTheLiveChunks() throws Exception {
    answerByEndpointContaining(freshInstallRules());
    String staged = vectorService.beginStagedChunkRecreate();

    EmbeddedEntityTypes.ALL.forEach(
        type -> vectorService.markEntityTypeReindexed(type, !"table".equals(type), staged));

    assertEquals(0, sentCount("POST", "/_aliases"), "no alias swap");
    assertTrue(logged(Level.WARN, "the entity indexes of [table] kept their live index"));
    assertEquals(List.of(), startedCleanups, "an index that stays live needs no new sweep");
  }

  /**
   * A server that has not found the generation yet deletes an entity from the live index only. The
   * generation the run wrote still holds its chunks, so it is checked against the database before
   * the swap, and they are removed from it first.
   */
  @Test
  void aDeleteAServerSentOnlyToTheLiveIndexIsRemovedFromTheGenerationBeforeTheSwap()
      throws Exception {
    String deleted = UUID.randomUUID().toString();
    answerByEndpointContaining(
        freshInstallRules(MGET, chunkHeader(), "/_search", parentsOf(deleted)));
    ElasticSearchVectorService otherServer =
        new ElasticSearchVectorService(mockEsClient, mockEmbeddingClient, cleanup);
    otherServer.deleteEntityChunks(UUID.randomUUID().toString());
    String staged = vectorService.beginStagedChunkRecreate();
    clearInvocations(mockRestClient);

    otherServer.deleteEntityChunks(deleted);
    deletedEntities.add(deleted);
    promoteEveryEntityIndex(staged);

    assertChunkDeleteSentBeforeTheSwap(staged, deleted);
  }

  /** A delete that fails in the generation no longer keeps the live chunks: the check repairs it. */
  @Test
  void aDeleteThatFailedInTheGenerationIsRemovedBeforeTheSwap() throws Exception {
    String deleted = UUID.randomUUID().toString();
    AtomicBoolean stagedBulksFail = new AtomicBoolean(true);
    answerStagedBulksWith503While(
        stagedBulksFail, freshInstallRules(MGET, chunkHeader(), "/_search", parentsOf(deleted)));
    String staged = vectorService.beginStagedChunkRecreate();

    vectorService.deleteEntityChunks(deleted);
    deletedEntities.add(deleted);
    stagedBulksFail.set(false);
    clearInvocations(mockRestClient);
    promoteEveryEntityIndex(staged);

    assertChunkDeleteSentBeforeTheSwap(staged, deleted);
  }

  /**
   * A check that cannot finish does not hold the generation back: it goes live, one warning says
   * how far the check got, and the sweep that going live starts removes what it did not reach.
   */
  @Test
  void aGenerationThatCannotBeCheckedAgainstTheDatabaseGoesLiveAndIsSweptOnceLive()
      throws Exception {
    answerByEndpointContaining(
        freshInstallRules("/_search", response(503, "{\"error\":\"unavailable\"}")));
    String staged = vectorService.beginStagedChunkRecreate();

    promoteEveryEntityIndex(staged);

    assertEquals(1, sentCount("POST", "/_aliases"), "the generation goes live");
    assertTrue(logged(Level.WARN, "after 0 pages of parents"));
    assertTrue(logged(Level.WARN, "it goes live anyway"));
    assertEquals(1, startedCleanups.size(), "the sweep after the swap removes the rest");
  }

  /** Every server checks on a schedule, from its first start, whether the live index is swept. */
  @Test
  void aServerSchedulesOneCheckHoweverOftenItsCleanupsStart() {
    vectorService.startChunkIndexCleanup();
    vectorService.startChunkIndexCleanup();

    assertEquals(1, scheduledChecks.size());
    assertEquals(2, startedCleanups.size());
  }

  /**
   * A delete can still miss the generation between the check and the swap, so a generation starts
   * without the record of the sweep, and going live starts the cleanups that sweep it once more.
   */
  @Test
  void aGenerationStartsUnsweptAndGoingLiveStartsTheSweep() throws Exception {
    answerByEndpointContaining(freshInstallRules());
    String staged = vectorService.beginStagedChunkRecreate();

    promoteEveryEntityIndex(staged);

    JsonNode meta = bodyOf(sentRequest("PUT", "/" + staged)).path("mappings").path("_meta");
    assertTrue(meta.path("chunkSetsBounded").asBoolean(), meta::toString);
    assertTrue(meta.path("chunksOfDeletedEntitiesRemoved").isMissingNode(), meta::toString);
    assertEquals(1, sentCount("POST", "/_aliases"));
    assertEquals(1, startedCleanups.size(), "the promoted generation is swept once it is live");
  }

  private void assertChunkDeleteSentBeforeTheSwap(String staged, String parentId) throws Exception {
    List<Request> sent = sentRequests();
    int swap = indexOf(sent, "POST", "/_aliases", "");
    int delete =
        indexOf(
            sent, "POST", "/_bulk", "\"_index\":\"" + staged + "\",\"_id\":\"" + parentId + "_0\"");
    assertTrue(delete >= 0, "the generation's chunks of the deleted entity are deleted");
    assertTrue(swap > delete, "before the swap");
  }

  private static int indexOf(List<Request> sent, String method, String endpoint, String body)
      throws Exception {
    int found = -1;
    for (int i = 0; i < sent.size() && found < 0; i++) {
      Request request = sent.get(i);
      boolean matches =
          method.equals(request.getMethod())
              && endpoint.equals(request.getEndpoint())
              && (body.isEmpty() || bodyText(request).contains(body));
      found = matches ? i : -1;
    }
    return found;
  }

  private List<Request> sentRequests() throws Exception {
    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    return sent.getAllValues();
  }

  /** One page of the parents a chunk index holds, all tables. */
  private static Response parentsOf(String... parentIds) throws Exception {
    StringBuilder buckets = new StringBuilder();
    for (String parentId : parentIds) {
      buckets
          .append(buckets.isEmpty() ? "" : ",")
          .append("{\"key\":{\"parentId\":\"")
          .append(parentId)
          .append("\",\"entityType\":\"table\"},\"doc_count\":1}");
    }
    return response(200, "{\"aggregations\":{\"parents\":{\"buckets\":[" + buckets + "]}}}");
  }

  /** As {@link #answerByEndpointContaining}, with every bulk into a generation refused while set. */
  private void answerStagedBulksWith503While(AtomicBoolean failing, Map<String, Response> rules)
      throws Exception {
    Response unavailable = response(503, "{\"error\":\"unavailable\"}");
    Response ok = response(200, "{}");
    Response nothingStored = nothingStored();
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(
            invocation -> {
              Request request = invocation.getArgument(0);
              String endpoint = request.getEndpoint();
              boolean refused =
                  failing.get()
                      && endpoint.equals("/_bulk")
                      && bodyText(request).contains(vectorService.getChunkIndexName() + "_g");
              return refused
                  ? unavailable
                  : rules.entrySet().stream()
                      .filter(rule -> endpoint.contains(rule.getKey()))
                      .map(Map.Entry::getValue)
                      .findFirst()
                      .orElse(endpoint.endsWith(MGET) ? nothingStored : ok);
            });
  }

  @Test
  void anEmptyGenerationNeverReplacesANonEmptyLiveOne() throws Exception {
    String live = vectorService.getChunkIndexName();
    answerByEndpointContaining(
        rules(
            "/_aliases",
            response(200, "{}"),
            "/_alias",
            response(200, "{\"" + live + "\":{\"aliases\":{}}}"),
            "/" + live + "/_count",
            response(200, "{\"count\":5}"),
            "/_count",
            response(200, "{\"count\":0}")));
    String staged = vectorService.beginStagedChunkRecreate();

    promoteEveryEntityIndex(staged);

    assertEquals(0, sentCount("POST", "/_aliases"), "the live chunks stay");
    assertTrue(logged(Level.WARN, "holds no chunks while the live index does"));
  }

  @Test
  void aChunkCountThatCannotBeReadKeepsTheLiveChunks() throws Exception {
    answerByEndpointContaining(
        freshInstallRules("/_count", response(503, "{\"error\":\"unavailable\"}")));
    String staged = vectorService.beginStagedChunkRecreate();

    promoteEveryEntityIndex(staged);

    assertEquals(0, sentCount("POST", "/_aliases"), "the live chunks stay");
  }

  private static final String MGET = "/_mget";
  private static final String LIVE_READ = "/data_asset_embeddings_chunks/_mget";

  private void promoteEveryEntityIndex(String staged) {
    EmbeddedEntityTypes.ALL.forEach(
        type -> vectorService.markEntityTypeReindexed(type, true, staged));
  }

  /** No chunk index exists yet, and any staged generation counts one chunk. */
  private static Map<String, Response> freshInstallRules(Object... first) throws Exception {
    Map<String, Response> rules = rules(first);
    rules.putIfAbsent("/_aliases", response(200, "{}"));
    rules.putIfAbsent("/_alias", response(404, "{\"status\":404}"));
    rules.putIfAbsent("/_count", response(200, "{\"count\":1}"));
    return rules;
  }

  private static Map<String, Response> rules(Object... endpointAndResponse) {
    Map<String, Response> rules = new LinkedHashMap<>();
    for (int i = 0; i < endpointAndResponse.length; i += 2) {
      rules.put((String) endpointAndResponse[i], (Response) endpointAndResponse[i + 1]);
    }
    return rules;
  }

  private static Response chunkHeader() throws Exception {
    return response(
        200,
        "{\"docs\":[{\"found\":true,\"_source\":{\"fingerprint\":\"fp\",\"chunkCount\":1}},"
            + "{\"found\":false}]}");
  }

  /** A realtime read of a chunk index that does not exist yet. */
  private static Response missingIndex() throws Exception {
    String missing = "{\"error\":{\"type\":\"index_not_found_exception\"}}";
    return response(200, "{\"docs\":[" + missing + "," + missing + "]}");
  }

  /** A realtime read of a chunk set an index does not store. */
  private static Response nothingStored() throws Exception {
    return response(200, "{\"docs\":[{\"found\":false},{\"found\":false}]}");
  }

  private long sentCount(String method, String endpoint) throws Exception {
    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    return sent.getAllValues().stream()
        .filter(request -> method.equals(request.getMethod()))
        .filter(request -> endpoint.equals(request.getEndpoint()))
        .count();
  }

  /** Answers a request from the first rule its endpoint contains, and any other with 200 and {}. */
  private void answerByEndpointContaining(Map<String, Response> rules) throws Exception {
    Response ok = response(200, "{}");
    Response nothingStored = nothingStored();
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(
            invocation -> {
              String endpoint = invocation.<Request>getArgument(0).getEndpoint();
              return rules.entrySet().stream()
                  .filter(rule -> endpoint.contains(rule.getKey()))
                  .map(Map.Entry::getValue)
                  .findFirst()
                  .orElse(endpoint.endsWith(MGET) ? nothingStored : ok);
            });
  }

  private static Table orders() {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withFullyQualifiedName("svc.db.schema.orders")
        .withDescription("Orders placed online")
        .withUpdatedAt(1L);
  }

  private boolean logged(Level level, String text) {
    return serviceLog.list.stream()
        .anyMatch(event -> event.getLevel() == level && event.getFormattedMessage().contains(text));
  }

  private static String bodyText(Request request) throws Exception {
    try (InputStream content = request.getEntity().getContent()) {
      return new String(content.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /** Answers a request from the rule its endpoint ends with, and any other with 200 and {}. */
  private void answerByEndpointSuffix(Map<String, Response> responsesBySuffix) throws Exception {
    Response ok = response(200, "{}");
    Response nothingStored = nothingStored();
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(
            invocation -> {
              String endpoint = invocation.<Request>getArgument(0).getEndpoint();
              return responsesBySuffix.entrySet().stream()
                  .filter(rule -> endpoint.endsWith(rule.getKey()))
                  .map(Map.Entry::getValue)
                  .findFirst()
                  .orElse(endpoint.endsWith(MGET) ? nothingStored : ok);
            });
  }

  private static Response response(int status, String json) throws Exception {
    Response response = mock(Response.class);
    HttpEntity entity = mock(HttpEntity.class);
    when(response.getStatusCode()).thenReturn(status);
    when(response.getEntity()).thenReturn(entity);
    when(entity.getContent())
        .thenAnswer(inv -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    return response;
  }

  private Request sentRequest(String method, String endpoint) throws Exception {
    ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
    verify(mockRestClient, atLeastOnce()).performRequest(sent.capture());
    return sent.getAllValues().stream()
        .filter(request -> method.equals(request.getMethod()))
        .filter(request -> endpoint.equals(request.getEndpoint()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("No " + method + " " + endpoint + " was sent"));
  }

  private static JsonNode bodyOf(Request request) throws Exception {
    try (InputStream content = request.getEntity().getContent()) {
      return JsonUtils.readTree(new String(content.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  @Test
  void aConflictThatClearsIsResentAndLogsNothing() throws Exception {
    Response conflict = restResponse(409, VERSION_CONFLICT_BODY);
    Response updated = restResponse(200, "{\"result\":\"updated\"}");
    AtomicInteger attempts = new AtomicInteger();
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(call -> attempts.getAndIncrement() % 2 == 0 ? conflict : updated);

    List<ILoggingEvent> logged = writeEmbeddings();

    assertEquals(4, attempts.get());
    assertTrue(logged.stream().noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.WARN)));
  }

  @Test
  void aConflictThatNeverClearsIsAnErrorAfterThreeAttempts() throws Exception {
    Response conflict = restResponse(409, VERSION_CONFLICT_BODY);
    when(mockRestClient.performRequest(any(Request.class))).thenReturn(conflict);

    List<ILoggingEvent> logged = writeEmbeddings();

    verify(mockRestClient, times(6)).performRequest(any(Request.class));
    assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.ERROR));
  }

  @Test
  void aRejectedEmbeddingWriteIsAnErrorWithoutBeingResent() throws Exception {
    Response rejected =
        restResponse(400, "{\"error\":{\"type\":\"mapper_parsing_exception\"},\"status\":400}");
    when(mockRestClient.performRequest(any(Request.class))).thenReturn(rejected);

    List<ILoggingEvent> logged = writeEmbeddings();

    verify(mockRestClient, times(2)).performRequest(any(Request.class));
    assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.ERROR));
  }

  private static Response restResponse(int status, String json) throws Exception {
    Response response = mock(Response.class);
    HttpEntity entity = mock(HttpEntity.class);
    when(response.getStatusCode()).thenReturn(status);
    when(response.getEntity()).thenReturn(entity);
    when(entity.getContent())
        .thenAnswer(inv -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    return response;
  }

  private static final String VERSION_CONFLICT_BODY =
      "{\"error\":{\"root_cause\":[{\"type\":\"version_conflict_engine_exception\","
          + "\"reason\":\"[t1]: version conflict, required seqNo [5], primary term [1]. current"
          + " document has seqNo [6] and primary term [1]\"}],\"type\":"
          + "\"version_conflict_engine_exception\",\"reason\":\"[t1]: version conflict\"},"
          + "\"status\":409}";

  /** Only this test's thread: other test classes may log through the service concurrently. */
  private List<ILoggingEvent> writeEmbeddings() {
    Logger log = (Logger) LoggerFactory.getLogger(AbstractVectorIndexService.class);
    String thread = Thread.currentThread().getName();
    ListAppender<ILoggingEvent> logged = new ListAppender<>();
    logged.start();
    log.addAppender(logged);
    try {
      vectorService.partialUpdateEntity("table_search_index", "t1", Map.of("fingerprint", "f"));
      vectorService.clearEntityEmbedding("table_search_index", "t1");
    } finally {
      log.detachAppender(logged);
    }
    return logged.list.stream().filter(e -> thread.equals(e.getThreadName())).toList();
  }

  private void mockRestClientResponse(String responseJson) throws Exception {
    Response mockResponse = mock(Response.class);
    HttpEntity mockEntity = mock(HttpEntity.class);
    when(mockRestClient.performRequest(any(Request.class))).thenReturn(mockResponse);
    when(mockResponse.getEntity()).thenReturn(mockEntity);
    when(mockEntity.getContent())
        .thenAnswer(inv -> new ByteArrayInputStream(responseJson.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void testNumCandidatesMultiplierFromConfigIsApplied() throws Exception {
    int configuredMultiplier = 5;
    int k = 50;
    // num_candidates = max(50 * 5, 100) = 250
    int expectedNumCandidates = 250;

    ElasticSearchVectorService svc =
        new ElasticSearchVectorService(mockEsClient, mockEmbeddingClient, configuredMultiplier);

    List<String> capturedBodies = new java.util.ArrayList<>();
    Response mockResponse = mock(Response.class);
    HttpEntity mockEntity = mock(HttpEntity.class);
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(
            inv -> {
              Request req = inv.getArgument(0);
              org.apache.hc.core5.http.HttpEntity entity = req.getEntity();
              if (entity != null) {
                try (java.io.InputStream is = entity.getContent()) {
                  capturedBodies.add(new String(is.readAllBytes(), StandardCharsets.UTF_8));
                }
              }
              return mockResponse;
            });
    when(mockResponse.getEntity()).thenReturn(mockEntity);
    when(mockEntity.getContent())
        .thenAnswer(
            inv -> new ByteArrayInputStream(EMPTY_HITS_RESPONSE.getBytes(StandardCharsets.UTF_8)));

    svc.search("test query", Map.of(), 10, 0, k, 0.0);

    assertFalse(capturedBodies.isEmpty(), "Expected at least one request to be captured");
    String requestBody = capturedBodies.get(0);
    assertTrue(
        requestBody.contains("\"num_candidates\":" + expectedNumCandidates),
        "Expected num_candidates=" + expectedNumCandidates + " in: " + requestBody);
  }

  @Test
  void testNumCandidatesClampedToEngineMaxForHighK() throws Exception {
    // The REST resource and MCP tool both advertise MAX_K = 10,000. With the default
    // multiplier 2 the raw computation is 20,000, which Elasticsearch rejects with a 400.
    // The query builder must clamp num_candidates to 10,000 so the admitted k never
    // produces an invalid request.
    int k = 10_000;
    int expectedNumCandidates = VectorSearchQueryBuilder.ES_MAX_KNN_NUM_CANDIDATES;

    List<String> capturedBodies = new java.util.ArrayList<>();
    Response mockResponse = mock(Response.class);
    HttpEntity mockEntity = mock(HttpEntity.class);
    when(mockRestClient.performRequest(any(Request.class)))
        .thenAnswer(
            inv -> {
              Request req = inv.getArgument(0);
              org.apache.hc.core5.http.HttpEntity entity = req.getEntity();
              if (entity != null) {
                try (java.io.InputStream is = entity.getContent()) {
                  capturedBodies.add(new String(is.readAllBytes(), StandardCharsets.UTF_8));
                }
              }
              return mockResponse;
            });
    when(mockResponse.getStatusCode()).thenReturn(200);
    when(mockResponse.getEntity()).thenReturn(mockEntity);
    when(mockEntity.getContent())
        .thenAnswer(
            inv -> new ByteArrayInputStream(EMPTY_HITS_RESPONSE.getBytes(StandardCharsets.UTF_8)));

    vectorService.search("test query", Map.of(), 10, 0, k, 0.0);

    assertFalse(capturedBodies.isEmpty(), "Expected at least one request to be captured");
    String requestBody = capturedBodies.get(0);
    assertTrue(
        requestBody.contains("\"num_candidates\":" + expectedNumCandidates),
        "Expected num_candidates=" + expectedNumCandidates + " in: " + requestBody);
    assertFalse(
        requestBody.contains("\"num_candidates\":20000"),
        "num_candidates must not exceed the engine cap of 10,000: " + requestBody);
  }

  /** Returns each response in sequence; repeats the last one if more calls are made. */
  private void mockRestClientResponseSequence(String... responses) throws Exception {
    Response mockResponse = mock(Response.class);
    HttpEntity mockEntity = mock(HttpEntity.class);
    AtomicInteger callCount = new AtomicInteger(0);
    when(mockRestClient.performRequest(any(Request.class))).thenReturn(mockResponse);
    when(mockResponse.getEntity()).thenReturn(mockEntity);
    when(mockEntity.getContent())
        .thenAnswer(
            inv -> {
              int idx = Math.min(callCount.getAndIncrement(), responses.length - 1);
              return new ByteArrayInputStream(responses[idx].getBytes(StandardCharsets.UTF_8));
            });
  }
}
