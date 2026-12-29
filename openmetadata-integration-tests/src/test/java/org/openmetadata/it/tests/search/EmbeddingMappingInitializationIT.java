package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.Mockito.mockStatic;
import static org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration.SearchType.OPENSEARCH;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.configuration.LLMConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.NaturalLanguageSearchConfiguration;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.events.lifecycle.handlers.SearchIndexHandler;
import org.openmetadata.service.search.DefaultRecreateHandler;
import org.openmetadata.service.search.EntityReindexContext;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.opensearch.OpenSearchEmbeddingMappings;
import org.openmetadata.service.search.vector.ChunkIndexCleanup;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.VectorEmbeddingHandler;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

/**
 * Starting the embedding client adds the embedding mappings to indexes created before it.
 *
 * <p>Serial: the test puts its own search repository, vector service and lifecycle handlers in
 * place of the server's for the whole process, so every other class's requests would use them
 * while it runs. It creates only indexes under its own cluster alias and does not reset the shared
 * cluster, so it gates merges rather than joining the nightly search-cluster suite.
 */
@Execution(ExecutionMode.SAME_THREAD)
@Tag(TestLane.SERIAL)
class EmbeddingMappingInitializationIT {
  private static final int DIMENSION = 384;

  @Test
  void initializesMappingsOnIndexesCreatedBeforeTheEmbeddingClient() throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Needs direct access to the search cluster");
    ServerHandle server = OssTestServer.defaultHandle();
    URI cluster =
        URI.create(server.searchScheme() + "://" + server.searchHost() + ":" + server.searchPort());
    SearchRepository previous = Entity.getSearchRepository();
    var configuration =
        JsonUtils.deepCopy(previous.getSearchConfiguration(), ElasticSearchConfiguration.class)
            .withClusterAlias("embedding_it_" + UUID.randomUUID().toString().substring(0, 8))
            .withNaturalLanguageSearch(
                new NaturalLanguageSearchConfiguration().withSemanticSearchEnabled(true));
    var dispatcher = EntityLifecycleEventDispatcher.getInstance();
    var handlers = dispatcher.getHandlers();
    boolean openSearch = configuration.getSearchType() == OPENSEARCH;
    Class<?> vectorServiceClass =
        openSearch ? OpenSearchVectorService.class : ElasticSearchVectorService.class;
    Object previousVectorService = FieldUtils.readStaticField(vectorServiceClass, "instance", true);
    var repository = new FixedEmbeddingRepository(configuration);
    String emptyIndex = indexName(repository, Entity.TABLE);
    String populatedIndex = indexName(repository, Entity.DATABASE);
    String legacyIndex = indexName(repository, Entity.TOPIC);
    String canonicalAlias = indexName(repository, Entity.DATABASE_SCHEMA);
    String unmappedPopulatedIndex = canonicalAlias + "_rebuild_probe";
    String wrongDimension = indexName(repository, Entity.DASHBOARD);
    String staged = legacyIndex + "_rebuild_probe";
    try (HttpClient http = HttpClient.newHttpClient();
        var cleanup = mockStatic(ChunkIndexCleanup.class)) {
      cleanup
          .when(ChunkIndexCleanup::forCluster)
          .thenReturn(new ChunkIndexCleanup(null, () -> null, work -> {}, (period, work) -> {}));
      Entity.setSearchRepository(repository);
      repository.createIndex(repository.getIndexMapping(Entity.TABLE));
      repository.updateIndex(repository.getIndexMapping(Entity.DATABASE));
      repository
          .getSearchClient()
          .createIndex(
              unmappedPopulatedIndex,
              repository.readIndexMapping(repository.getIndexMapping(Entity.DATABASE_SCHEMA)));
      repository.getSearchClient().addAliases(unmappedPopulatedIndex, Set.of(canonicalAlias));
      send(
          http,
          cluster,
          "PUT",
          "/" + legacyIndex,
          "{\"mappings\":{\"properties\":{\"fingerprint\":{\"type\":\"keyword\"}}}}");
      assertThat(repository.getEmbeddingClient()).isNull();
      JsonNode emptyBefore = embeddingMapping(http, cluster, emptyIndex);
      assertThat(emptyBefore.isMissingNode()).isTrue();
      send(
          http,
          cluster,
          "PUT",
          "/" + populatedIndex + "/_doc/1",
          JsonUtils.pojoToJson(Map.of("embedding", Collections.nCopies(DIMENSION, 1.0))));
      send(http, cluster, "PUT", "/" + canonicalAlias + "/_doc/1", "{\"name\":\"stored\"}");
      JsonNode populatedBefore = embeddingMapping(http, cluster, populatedIndex);

      if (openSearch) {
        send(
            http,
            cluster,
            "PUT",
            "/" + wrongDimension,
            """
          {"settings":{"index":{"knn":true}},"mappings":{"properties":{
            "fingerprint":{"type":"keyword"},"embedding":{"type":"knn_vector","dimension":512}}}}
          """);
      }
      repository.initializeVectorSearchService();
      var initialized = repository.getVectorIndexService();
      repository.initializeVectorSearchService();
      assertThat(repository.getVectorIndexService()).isSameAs(initialized);

      assertThat(repository.getVectorIndexService()).isNotNull();
      if (openSearch) {
        assertKnn(embeddingMapping(http, cluster, emptyIndex));
        assertKnn(embeddingMapping(http, cluster, unmappedPopulatedIndex));
        assertThat(populatedBefore.path("type").asText()).isEqualTo("float");
        assertThat(repository.reconcileEmbeddingMappings())
            .hasValueSatisfying(
                message ->
                    assertThat(message)
                        .contains(populatedIndex, legacyIndex, wrongDimension)
                        .doesNotContain(emptyIndex, unmappedPopulatedIndex));
        assertThat(embeddingMapping(http, cluster, wrongDimension).path("dimension").asInt())
            .isEqualTo(512);
        assertSearchable(http, cluster, emptyIndex);
      } else {
        assertThat(populatedBefore.path("type").asText()).isEqualTo("dense_vector");
        assertThat(populatedBefore.path("dims").asInt()).isEqualTo(DIMENSION);
        assertThat(embeddingMapping(http, cluster, emptyIndex)).isEqualTo(emptyBefore);
        assertThat(embeddingMapping(http, cluster, unmappedPopulatedIndex).isMissingNode())
            .isTrue();
        assertThat(repository.reconcileEmbeddingMappings()).isEmpty();
      }
      assertThat(embeddingMapping(http, cluster, legacyIndex).isMissingNode()).isTrue();
      assertThat(embeddingMapping(http, cluster, populatedIndex)).isEqualTo(populatedBefore);
      assertThat(
              send(http, cluster, "GET", "/" + populatedIndex + "/_doc/1", null)
                  .path("found")
                  .asBoolean())
          .isTrue();
      assertThat(
              send(http, cluster, "GET", "/" + canonicalAlias + "/_doc/1", null)
                  .path("found")
                  .asBoolean())
          .isTrue();
      if (openSearch) {
        assertStagedPromotion(http, cluster, legacyIndex, staged);
        for (String index : List.of(populatedIndex, wrongDimension)) {
          send(http, cluster, "DELETE", "/" + index, null);
          send(http, cluster, "PUT", "/" + index, reservedMapping());
        }
        assertConcurrentRepair(repository, populatedIndex);
        assertThat(repository.reconcileEmbeddingMappings()).isEmpty();
        assertKnn(embeddingMapping(http, cluster, populatedIndex));
        assertKnn(embeddingMapping(http, cluster, wrongDimension));
      }
    } finally {
      for (String index :
          List.of(
              emptyIndex,
              populatedIndex,
              unmappedPopulatedIndex,
              staged,
              wrongDimension,
              legacyIndex)) {
        repository.getSearchClient().deleteIndex(index);
      }
      repository.getSearchClient().close();
      dispatcher.getHandlers().stream()
          .filter(
              handler ->
                  handler instanceof SearchIndexHandler
                      || handler instanceof VectorEmbeddingHandler)
          .forEach(handler -> dispatcher.unregisterHandler(handler.getHandlerName()));
      handlers.forEach(dispatcher::replaceHandler);
      FieldUtils.writeStaticField(vectorServiceClass, "instance", previousVectorService, true);
      Entity.setSearchRepository(previous);
    }
  }

  private static void assertConcurrentRepair(SearchRepository repository, String index)
      throws Exception {
    var client = ((OpenSearchClient) repository.getSearchClient()).getNewClient();
    var first = new OpenSearchEmbeddingMappings(client, List.of(index), DIMENSION);
    var second = new OpenSearchEmbeddingMappings(client, List.of(index), DIMENSION);
    try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
      var left = tasks.submit(first::reconcile);
      var right = tasks.submit(second::reconcile);
      assertThat(left.get()).isEmpty();
      assertThat(right.get()).isEmpty();
    }
  }

  private static void assertStagedPromotion(
      HttpClient http, URI cluster, String legacyIndex, String staged) throws Exception {
    send(http, cluster, "PUT", "/" + staged, reservedMapping());
    var context =
        EntityReindexContext.builder()
            .entityType(Entity.TOPIC)
            .canonicalIndex(legacyIndex)
            .stagedIndex(staged)
            .build();
    assertThat(new DefaultRecreateHandler().promoteEntityIndex(context, true)).isTrue();
    assertKnn(embeddingMapping(http, cluster, staged));
    assertThat(send(http, cluster, "GET", "/_alias/" + legacyIndex, null).has(staged)).isTrue();
  }

  private static String reservedMapping() {
    return """
        {"settings":{"index":{"knn":true}},"mappings":{"properties":{"fingerprint":{"type":"keyword"}}}}
        """;
  }

  private static void assertSearchable(HttpClient http, URI cluster, String index)
      throws Exception {
    var vector = Collections.nCopies(DIMENSION, 1.0);
    send(
        http,
        cluster,
        "PUT",
        "/" + index + "/_doc/probe?refresh=true",
        JsonUtils.pojoToJson(Map.of("embedding", vector)));
    var query =
        Map.of("query", Map.of("knn", Map.of("embedding", Map.of("vector", vector, "k", 1))));
    var result = send(http, cluster, "POST", "/" + index + "/_search", JsonUtils.pojoToJson(query));
    assertThat(result.at("/_shards/failed").asInt(-1)).isZero();
    assertThat(result.at("/hits/hits/0/_id").asText()).isEqualTo("probe");
  }

  private static String indexName(SearchRepository repository, String entityType) {
    IndexMapping mapping = repository.getIndexMapping(entityType);
    return mapping.getIndexName(repository.getClusterAlias());
  }

  private static void assertKnn(JsonNode mapping) {
    assertThat(mapping.path("type").asText()).isEqualTo("knn_vector");
    assertThat(mapping.path("dimension").asInt()).isEqualTo(DIMENSION);
  }

  private static JsonNode embeddingMapping(HttpClient http, URI cluster, String index)
      throws IOException, InterruptedException {
    return send(http, cluster, "GET", "/" + index + "/_mapping", null)
        .path(index)
        .path("mappings")
        .path("properties")
        .path("embedding");
  }

  private static JsonNode send(
      HttpClient http, URI cluster, String method, String path, String body)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(cluster.resolve(path))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json");
    request.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as("%s %s", method, path).isBetween(200, 299);
    return JsonUtils.readTree(response.body());
  }

  private static final class FixedEmbeddingRepository extends SearchRepository {
    private FixedEmbeddingRepository(ElasticSearchConfiguration configuration) {
      super(configuration, 4);
    }

    @Override
    protected EmbeddingClient createEmbeddingClient(LLMConfiguration configuration) {
      return new EmbeddingClient() {
        @Override
        protected float[] doEmbed(String text) {
          float[] embedding = new float[DIMENSION];
          embedding[0] = 1.0f;
          return embedding;
        }

        @Override
        public int getDimension() {
          return DIMENSION;
        }

        @Override
        public String getModelId() {
          return "fixed-embedding";
        }
      };
    }
  }
}
