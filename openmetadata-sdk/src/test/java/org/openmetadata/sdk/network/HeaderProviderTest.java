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
  private static final String LOCALHOST = "127.0.0.1";
  private static final String API_PREFIX = "/api";
  private static final String PING_PATH = "/v1/ping";
  private static final String OK_BODY = "{\"ok\":true}";
  private static final String FIRST_CORRELATION_ID = "corr-1";
  private static final String SECOND_CORRELATION_ID = "corr-2";
  private static final String IGNORED_VALUE = "ignored";

  private HttpServer server;
  private final AtomicReference<String> observedHeader = new AtomicReference<>();

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(LOCALHOST, 0), 0);
    server.createContext(
        API_PREFIX + PING_PATH,
        exchange -> {
          observedHeader.set(exchange.getRequestHeaders().getFirst(HEADER));
          respond(exchange, 200, OK_BODY);
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void omitsHeaderWhenProviderReturnsEmptyMap() {
    final OpenMetadataHttpClient client = clientWithDynamicHeader(new AtomicReference<>());

    client.executeForString(HttpMethod.GET, PING_PATH, null);
    assertNull(observedHeader.get(), "omits header when provider returns empty map");
  }

  @Test
  void evaluatesHeaderProviderFreshlyForEachRequest() {
    final AtomicReference<String> currentId = new AtomicReference<>(FIRST_CORRELATION_ID);
    final OpenMetadataHttpClient client = clientWithDynamicHeader(currentId);

    client.executeForString(HttpMethod.GET, PING_PATH, null);
    assertEquals(FIRST_CORRELATION_ID, observedHeader.get());

    currentId.set(SECOND_CORRELATION_ID);
    client.executeForString(HttpMethod.GET, PING_PATH, null);
    assertEquals(SECOND_CORRELATION_ID, observedHeader.get());
  }

  @Test
  void doesNotRetainPreviousHeaderOnceProviderOmitsIt() {
    final AtomicReference<String> currentId = new AtomicReference<>(FIRST_CORRELATION_ID);
    final OpenMetadataHttpClient client = clientWithDynamicHeader(currentId);

    client.executeForString(HttpMethod.GET, PING_PATH, null);
    assertEquals(FIRST_CORRELATION_ID, observedHeader.get());

    currentId.set(null);
    client.executeForString(HttpMethod.GET, PING_PATH, null);
    assertNull(observedHeader.get(), "dynamic header must not stick once provider omits it");
  }

  @Test
  void ignoresNullMapsAndNullEntriesFromHeaderProvider() {
    final Map<String, String> withNulls = new HashMap<>();
    withNulls.put(null, IGNORED_VALUE);
    withNulls.put(HEADER, null);
    final OpenMetadataHttpClient client =
        new OpenMetadataHttpClient(
            OpenMetadataConfig.builder()
                .serverUrl(baseUrl())
                .headerProvider(() -> null)
                .headerProvider(() -> withNulls)
                .build());

    client.executeForString(HttpMethod.GET, PING_PATH, null);
    assertNull(observedHeader.get());
  }

  @Test
  void rejectsNullHeaderProvider() {
    assertThrows(
        IllegalArgumentException.class,
        () -> OpenMetadataConfig.builder().serverUrl(baseUrl()).headerProvider(null));
  }

  private OpenMetadataHttpClient clientWithDynamicHeader(final AtomicReference<String> currentId) {
    return new OpenMetadataHttpClient(
        OpenMetadataConfig.builder()
            .serverUrl(baseUrl())
            .headerProvider(
                () -> currentId.get() == null ? Map.of() : Map.of(HEADER, currentId.get()))
            .build());
  }

  private String baseUrl() {
    return "http://" + LOCALHOST + ":" + server.getAddress().getPort() + API_PREFIX;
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
