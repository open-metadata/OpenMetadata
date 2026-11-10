package org.openmetadata.sdk.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;

/** Bodies that are bytes and not JSON, against a real local HTTP server. */
class RawBodyTest {
  private static final String CONTENT_TYPE = "Content-Type";
  private static final String ECHO = "/v1/echo";

  /** Not valid UTF-8, so reading it as text would change it. */
  private static final byte[] NOT_TEXT = {(byte) 0xFF, (byte) 0xFE, 0x00, (byte) 0xC3, 0x28};

  private HttpServer server;
  private final List<String> requestContentTypes = new CopyOnWriteArrayList<>();

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/api" + ECHO, this::echo);
    server.createContext("/api/v1/missing", RawBodyTest::notFound);
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void aByteBody_isSentAsItIsAndTheResponseBytesComeBackAsSent() {
    RequestOptions asXml = RequestOptions.builder().header(CONTENT_TYPE, "application/xml").build();

    byte[] echoed = client().executeForBytes(HttpMethod.PUT, ECHO, NOT_TEXT, asXml);

    assertArrayEquals(NOT_TEXT, echoed);
    assertEquals(List.of("application/xml"), requestContentTypes);
  }

  @Test
  void aByteBodyWithoutAContentType_isSentAsAnOctetStream() {
    byte[] echoed = client().executeForBytes(HttpMethod.PUT, ECHO, NOT_TEXT, null);

    assertArrayEquals(NOT_TEXT, echoed);
    assertEquals(List.of("application/octet-stream"), requestContentTypes);
  }

  @Test
  void anErrorStatus_isThrownWithTheServersMessage() {
    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class,
            () -> client().executeForBytes(HttpMethod.GET, "/v1/missing", null, null));

    assertEquals(404, missing.getStatusCode());
    assertEquals("nothing here", missing.getMessage());
  }

  private OpenMetadataHttpClient client() {
    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
    return new OpenMetadataHttpClient(OpenMetadataConfig.builder().baseUrl(baseUrl).build());
  }

  private void echo(HttpExchange exchange) throws IOException {
    requestContentTypes.add(exchange.getRequestHeaders().getFirst(CONTENT_TYPE));
    send(exchange, 200, exchange.getRequestBody().readAllBytes());
  }

  private static void notFound(HttpExchange exchange) throws IOException {
    String body = "{\"code\":404,\"message\":\"nothing here\"}";
    exchange.getResponseHeaders().add(CONTENT_TYPE, "application/json");
    send(exchange, 404, body.getBytes(StandardCharsets.UTF_8));
  }

  private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
    exchange.sendResponseHeaders(status, body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }
}
