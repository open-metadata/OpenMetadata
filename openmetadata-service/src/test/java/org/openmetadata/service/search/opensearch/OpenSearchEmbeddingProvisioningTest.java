package org.openmetadata.service.search.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.apache.hc.core5.http.HttpHost;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;

class OpenSearchEmbeddingProvisioningTest {
  private static final String MAPPING =
      """
      {"mappings":{"properties":{"fingerprint":{"type":"keyword"}}}}
      """;
  private static final String REJECTION =
      """
      {"error":{"type":"illegal_argument_exception","reason":"unknown setting [index.knn.derived_source.enabled]"},"status":400}
      """;
  private static final String ACK =
      """
      {"acknowledged":true,"shards_acknowledged":true,"index":"tables"}
      """;
  private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
  private HttpServer server;
  private OpenSearchClient client;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.start();
    client =
        new OpenSearchClient(
            ApacheHttpClient5TransportBuilder.builder(
                    new HttpHost("http", "127.0.0.1", server.getAddress().getPort()))
                .build());
  }

  @AfterEach
  void stop() throws IOException {
    server.stop(0);
    client._transport().close();
  }

  private void respond(String... replies) {
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            String body =
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(JsonUtils.readTree(body.isEmpty() ? "{}" : body));
            String reply = replies[Math.min(requests.size(), replies.length) - 1];
            if (reply.isEmpty()) {
              throw new IOException("connection closed");
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.equals(REJECTION) ? 400 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void retriesRejectedVectorSettingsWithoutLosingEntityMappings(boolean template)
      throws IOException {
    respond(REJECTION, ACK);
    try (var entity = mockStatic(Entity.class)) {
      SearchRepository repository = mock(SearchRepository.class);
      entity.when(Entity::getSearchRepository).thenReturn(repository);
      when(repository.isVectorEmbeddingEnabled()).thenReturn(true);
      if (template) {
        new OpenSearchGenericManager(client, client._transport())
            .createOrUpdateIndexTemplate("tables", "tables*", MAPPING);
      } else {
        EmbeddingClient provider = mock(EmbeddingClient.class);
        when(provider.getDimension()).thenReturn(384);
        when(repository.getEmbeddingClient()).thenReturn(provider);
        new OpenSearchIndexManager(client, "").createIndex("tables", MAPPING);
      }
    }
    assertThat(requests).hasSize(2);
    String prefix = template ? "/template" : "";
    assertThat(requests.getFirst().at(prefix + "/settings/index/knn").asBoolean()).isTrue();
    assertThat(requests.getFirst().at(prefix + "/mappings/properties/embedding").isMissingNode())
        .isEqualTo(template);
    assertThat(requests.getLast().at(prefix + "/mappings/properties/fingerprint/type").asText())
        .isEqualTo("keyword");
    assertThat(requests.getLast().toString()).doesNotContain("knn", "embedding");
  }

  @Test
  void separatesUnacknowledgedAndRejectedRepairsFromLegacyIndexes() {
    respond(
        """
      {"legacy":%s,"first":{"settings":{"index":{"knn":true}},"mappings":{"properties":{"fingerprint":{"type":"keyword"}}}},
      "second":{"settings":{"index":{"knn":true}},"mappings":{"properties":{"fingerprint":{"type":"keyword"}}}},
      "other":{"mappings":{"properties":{"name":{"type":"keyword"}}}}}
      """
            .formatted(MAPPING),
        REJECTION,
        "{\"acknowledged\":false}");
    var mappings =
        new OpenSearchEmbeddingMappings(client, List.of("legacy", "first", "second", "other"), 384);
    assertThat(mappings.reconcile().orElseThrow())
        .contains("repairable in place [first, second]", "recreate reindex [legacy]")
        .doesNotContain("other");
    assertThat(requests).hasSize(3);
  }

  @Test
  void batchesAbsentIndexesAndRepairsLaterGenerations() {
    respond(
        "{}",
        "{}",
        """
      {"late":{"settings":{"index":{"knn":true}},"mappings":{"properties":{"fingerprint":{"type":"keyword"}}}}}
      """,
        ACK,
        "{}");
    var mappings =
        new OpenSearchEmbeddingMappings(
            client, IntStream.range(0, 13).mapToObj(i -> "table" + i).toList(), 384);
    assertThat(mappings.reconcile()).isEmpty();
    assertThat(requests).hasSize(2);
    assertThat(mappings.reconcile()).isEmpty();
    assertThat(requests).hasSize(5);
    assertThat(requests.get(3).at("/properties/embedding/dimension").asInt()).isEqualTo(384);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "invalid-json"})
  void reportsInspectionFailuresWithoutAbortingInitialization(String reply) {
    respond(reply);
    assertThat(
            new OpenSearchEmbeddingMappings(client, List.of("tables"), 384)
                .reconcile()
                .orElseThrow())
        .contains("Could not inspect");
  }

  @Test
  void reportsThePlainFallbackUntilRecreation() {
    respond("{\"tables\":" + MAPPING + "}");
    assertThat(
            new OpenSearchEmbeddingMappings(client, List.of("tables"), 384)
                .reconcile()
                .orElseThrow())
        .contains("recreate reindex [tables]");
    assertThat(requests).hasSize(1);
  }
}
