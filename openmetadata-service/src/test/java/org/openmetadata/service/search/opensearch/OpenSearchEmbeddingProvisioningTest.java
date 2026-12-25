package org.openmetadata.service.search.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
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
import org.junit.jupiter.params.provider.CsvSource;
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
  private static final String KNN_INDEX =
      """
      {"settings":{"index":{"knn":"true"}},"mappings":{"properties":{"fingerprint":{"type":"keyword"}}}}
      """;
  private static final String ACK =
      """
      {"acknowledged":true,"shards_acknowledged":true,"index":"tables"}
      """;

  private record Call(String method, String path, String query, JsonNode body) {}

  private record Reply(int status, String body) {}

  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private String intendedFingerprint;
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

  private static Reply rejected(String type) {
    return new Reply(
        400,
        "{\"error\":{\"type\":\"%s\",\"reason\":\"unknown setting [index.knn.derived_source.enabled]\"},\"status\":400}"
            .formatted(type));
  }

  private static Reply ok(String body) {
    return new Reply(200, body);
  }

  private static final Reply CLOSED = new Reply(0, "");

  private void respond(Reply... replies) {
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            String body =
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            calls.add(
                new Call(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    String.valueOf(exchange.getRequestURI().getQuery()),
                    JsonUtils.readTree(body.isEmpty() ? "{}" : body)));
            Reply reply = replies[Math.min(calls.size(), replies.length) - 1];
            if (reply == CLOSED) {
              throw new IOException("connection closed");
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
  }

  private void respond(String... replies) {
    respond(
        java.util.Arrays.stream(replies)
            .map(OpenSearchEmbeddingProvisioningTest::ok)
            .toArray(Reply[]::new));
  }

  private JsonNode body(int index) {
    return calls.get(index).body();
  }

  private void provision(boolean template) throws IOException {
    try (var entity = mockStatic(Entity.class)) {
      SearchRepository repository = mock(SearchRepository.class);
      entity.when(Entity::getSearchRepository).thenReturn(repository);
      when(repository.isVectorEmbeddingEnabled()).thenReturn(true);
      if (template) {
        var manager = new OpenSearchGenericManager(client, client._transport());
        manager.createOrUpdateIndexTemplate("tables", "tables*", MAPPING);
        intendedFingerprint = manager.indexTemplateFingerprint("tables*", MAPPING);
      } else {
        EmbeddingClient provider = mock(EmbeddingClient.class);
        when(provider.getDimension()).thenReturn(384);
        when(repository.getEmbeddingClient()).thenReturn(provider);
        new OpenSearchIndexManager(client, "").createIndex("tables", MAPPING);
      }
    }
  }

  private static String target(boolean template) {
    return template ? "/_index_template/tables" : "/tables";
  }

  @ParameterizedTest
  @CsvSource({
    "true,illegal_argument_exception",
    "true,mapper_parsing_exception",
    "true,settings_exception",
    "false,illegal_argument_exception",
    "false,mapper_parsing_exception",
    "false,settings_exception"
  })
  void retriesRejectedVectorSettingsWithoutLosingEntityMappings(boolean template, String type)
      throws IOException {
    respond(rejected(type), ok(ACK));
    provision(template);
    assertThat(calls).hasSize(2);
    assertThat(calls)
        .allSatisfy(
            call -> {
              assertThat(call.method()).isEqualTo("PUT");
              assertThat(call.path()).isEqualTo(target(template));
            });
    String prefix = template ? "/template" : "";
    assertThat(body(0).at(prefix + "/settings/index/knn").asBoolean()).isTrue();
    assertThat(body(0).at(prefix + "/mappings/properties/embedding").isMissingNode())
        .isEqualTo(template);
    assertThat(body(1).at(prefix + "/mappings/properties/fingerprint/type").asText())
        .isEqualTo("keyword");
    assertThat(body(1).at(prefix + "/settings").toString()).doesNotContain("knn");
    assertThat(body(1).at(prefix + "/mappings").toString()).doesNotContain("knn", "embedding");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "true|400|resource_already_exists_exception",
        "true|403|security_exception",
        "true|500|cluster_block_exception",
        "false|400|resource_already_exists_exception",
        "false|403|security_exception",
        "false|500|cluster_block_exception"
      })
  void doesNotRetryFailuresThatAreNotRejectedVectorSettings(
      boolean template, int status, String type) {
    respond(
        new Reply(
            status,
            "{\"error\":{\"type\":\"%s\",\"reason\":\"not a vector problem\"},\"status\":%d}"
                .formatted(type, status)));
    if (template) {
      assertThatThrownBy(() -> provision(true)).isInstanceOf(IOException.class);
    } else {
      assertThatCode(() -> provision(false)).doesNotThrowAnyException();
    }
    assertThat(calls).hasSize(1);
  }

  @Test
  void keepsTheFingerprintOfTheIntendedTemplateWhenTheFallbackIsStored() throws IOException {
    respond(rejected("settings_exception"), ok(ACK));
    provision(true);
    assertThat(body(1).at("/_meta/openmetadataFingerprint").asText())
        .isEqualTo(body(0).at("/_meta/openmetadataFingerprint").asText())
        .isEqualTo(intendedFingerprint);
    assertThat(body(1).at("/_meta/vector_settings").asText()).isEqualTo("rejected");
    assertThat(body(0).at("/_meta/vector_settings").isMissingNode()).isTrue();
  }

  @Test
  void separatesUnacknowledgedAndRejectedRepairsFromLegacyIndexes() {
    respond(
        ok(
            """
      {"legacy":%s,"first":%s,"second":%s,
      "other":{"mappings":{"properties":{"name":{"type":"keyword"}}}}}
      """
                .formatted(MAPPING, KNN_INDEX, KNN_INDEX)),
        rejected("illegal_argument_exception"),
        ok("{\"acknowledged\":false}"));
    var mappings =
        new OpenSearchEmbeddingMappings(client, List.of("legacy", "first", "second", "other"), 384);
    assertThat(mappings.reconcile().orElseThrow())
        .contains("repairable in place [first, second]", "recreate reindex [legacy]")
        .doesNotContain("other");
    assertThat(calls).hasSize(3);
    assertThat(calls.getFirst().method()).isEqualTo("GET");
    assertThat(calls.getFirst().path()).isEqualTo("/legacy,first,second,other");
    assertThat(calls.getFirst().query())
        .contains("ignore_unavailable=true", "allow_no_indices=true")
        .contains(
            "filter_path=*.settings.index.knn,*.mappings.properties.fingerprint,*.mappings.properties.embedding");
    assertThat(calls.subList(1, 3))
        .extracting(Call::method, Call::path)
        .containsExactly(tuple("PUT", "/first/_mapping"), tuple("PUT", "/second/_mapping"));
  }

  @Test
  void batchesAbsentIndexesAndRepairsLaterGenerations() {
    respond("{}", "{}", "{\"late\":" + KNN_INDEX + "}", ACK, "{}");
    var mappings =
        new OpenSearchEmbeddingMappings(
            client, IntStream.range(0, 13).mapToObj(i -> "table" + i).toList(), 384);
    assertThat(mappings.reconcile()).isEmpty();
    assertThat(calls).hasSize(2);
    assertThat(mappings.reconcile()).isEmpty();
    assertThat(calls).hasSize(5);
    assertThat(calls.get(3).method()).isEqualTo("PUT");
    assertThat(calls.get(3).path()).isEqualTo("/late/_mapping");
    assertThat(body(3).at("/properties/embedding/dimension").asInt()).isEqualTo(384);
  }

  @ParameterizedTest
  @ValueSource(strings = {"invalid-json", "{\"tables\":"})
  void reportsMalformedInspectionRepliesWithoutAbortingInitialization(String reply) {
    respond(reply);
    assertThat(
            new OpenSearchEmbeddingMappings(client, List.of("tables"), 384)
                .reconcile()
                .orElseThrow())
        .contains("Could not inspect");
  }

  @Test
  void stopsAfterTheFirstTransportFailureSoAnUnresponsiveClusterCannotStallStartup() {
    respond(CLOSED);
    List<String> names = IntStream.range(0, 30).mapToObj(i -> "table" + i).toList();
    String report = new OpenSearchEmbeddingMappings(client, names, 384).reconcile().orElseThrow();
    assertThat(calls).hasSize(1);
    assertThat(report).contains("Could not inspect", "table0", "table29");
  }

  @Test
  void stopsRepairingAfterTheFirstTransportFailure() {
    respond(
        ok("{\"first\":%s,\"second\":%s,\"third\":%s}".formatted(KNN_INDEX, KNN_INDEX, KNN_INDEX)),
        CLOSED);
    String report =
        new OpenSearchEmbeddingMappings(client, List.of("first", "second", "third"), 384)
            .reconcile()
            .orElseThrow();
    assertThat(calls).hasSize(2);
    String attempted = calls.get(1).path().replace("/", "").replace("_mapping", "");
    assertThat(report).contains("repairable in place [" + attempted + "]");
    assertThat(report).contains("Could not inspect").doesNotContain("[first, second, third]");
    assertThat(List.of("first", "second", "third"))
        .filteredOn(name -> !name.equals(attempted))
        .allSatisfy(name -> assertThat(report).contains(name));
  }

  @Test
  void keepsRepairingOtherIndexesWhenOneRepairIsRejected() {
    respond(
        ok("{\"first\":%s,\"second\":%s}".formatted(KNN_INDEX, KNN_INDEX)),
        rejected("illegal_argument_exception"),
        ok(ACK));
    String report =
        new OpenSearchEmbeddingMappings(client, List.of("first", "second"), 384)
            .reconcile()
            .orElseThrow();
    assertThat(calls).hasSize(3);
    assertThat(report).contains("repairable in place [first]").doesNotContain("second");
  }

  @Test
  void reportsThePlainFallbackUntilRecreation() {
    respond("{\"tables\":" + MAPPING + "}");
    assertThat(
            new OpenSearchEmbeddingMappings(client, List.of("tables"), 384)
                .reconcile()
                .orElseThrow())
        .contains("recreate reindex [tables]");
    assertThat(calls).hasSize(1);
  }
}
