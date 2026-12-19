package org.openmetadata.sdk.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.config.OpenMetadataConfig;

/** Verifies per-request dynamic header providers against a real local HTTP server. */
class HeaderProviderTest {

  private static final String HEADER = "X-OM-Test-Id";
  private HttpServer server;
  private final AtomicReference<String> observedHeader = new AtomicReference<>();

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/ping",
        exchange -> {
          observedHeader.set(exchange.getRequestHeaders().getFirst(HEADER));
          respond(exchange, 200, "{\"ok\":true}");
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void evaluatesHeaderProviderPerRequest() {
    final AtomicReference<String> currentId = new AtomicReference<>();
    final OpenMetadataHttpClient client =
        new OpenMetadataHttpClient(
            OpenMetadataConfig.builder()
                .serverUrl(baseUrl())
                .headerProvider(
                    () -> currentId.get() == null ? Map.of() : Map.of(HEADER, currentId.get()))
                .build());

    client.executeForString(HttpMethod.GET, "/v1/ping", null);
    assertNull(observedHeader.get(), "omits header when provider returns empty map");

    currentId.set("corr-1");
    client.executeForString(HttpMethod.GET, "/v1/ping", null);
    assertEquals("corr-1", observedHeader.get());

    currentId.set("corr-2");
    client.executeForString(HttpMethod.GET, "/v1/ping", null);
    assertEquals("corr-2", observedHeader.get());

    currentId.set(null);
    client.executeForString(HttpMethod.GET, "/v1/ping", null);
    assertNull(observedHeader.get(), "dynamic header must not stick once provider omits it");
  }

  @Test
  void ignoresNullMapsAndNullEntriesFromHeaderProvider() {
    final Map<String, String> withNulls = new HashMap<>();
    withNulls.put(null, "ignored");
    withNulls.put(HEADER, null);
    final OpenMetadataHttpClient client =
        new OpenMetadataHttpClient(
            OpenMetadataConfig.builder()
                .serverUrl(baseUrl())
                .headerProvider(() -> null)
                .headerProvider(() -> withNulls)
                .build());

    client.executeForString(HttpMethod.GET, "/v1/ping", null);
    assertNull(observedHeader.get());
  }

  @Test
  void rejectsNullHeaderProvider() {
    assertThrows(
        IllegalArgumentException.class,
        () -> OpenMetadataConfig.builder().serverUrl(baseUrl()).headerProvider(null));
  }

  private String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
  }

  private static void respond(final HttpExchange exchange, final int status, final String body)
      throws IOException {
    final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
