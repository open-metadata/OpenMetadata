package org.openmetadata.it.alerts.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Response;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * A search cluster alias of one test's own, so the servers it starts keep their indexes apart from
 * every other test's and run; closing it deletes the indexes they made under it.
 */
final class OwnSearchAlias implements AutoCloseable {
  private final String alias;

  OwnSearchAlias(String purpose) {
    this.alias = purpose + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  String alias() {
    return alias;
  }

  // Deleted by name: a wildcard delete is refused where destructive actions require names.
  @Override
  public void close() throws IOException {
    try (Rest5Client client = TestSuiteBootstrap.createSearchClient()) {
      String indexes = indexesOf(client);
      if (!indexes.isEmpty()) {
        client.performRequest(new Request("DELETE", "/" + indexes));
      }
    }
  }

  private String indexesOf(Rest5Client client) throws IOException {
    Request list = new Request("GET", "/_cat/indices/" + alias + "_*");
    list.addParameter("format", "json");
    list.addParameter("h", "index");
    Response response = client.performRequest(list);
    JsonNode rows = JsonUtils.readTree(body(response));
    return StreamSupport.stream(rows.spliterator(), false)
        .map(row -> row.path("index").asText())
        .collect(Collectors.joining(","));
  }

  private static String body(Response response) {
    try {
      return new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
