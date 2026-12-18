package org.openmetadata.it.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Thin JSON client for the search engine's read-only introspection surface (works against ES and
 * OpenSearch). Exposes only the typed operations assertions need: {@code count}, {@code search},
 * {@code document}, {@code alias}, {@code mapping}, {@code indices}, {@code exists}.
 *
 * <p><b>Embedded mode</b> talks directly to {@code searchHost:searchPort} via {@link
 * java.net.http.HttpClient}, so the harness has no dependency on a specific ES/OpenSearch client
 * version. <b>External mode</b> (a remote cluster where {@code :9200} isn't reachable) routes the
 * same operations through the server's authenticated, typed {@code /v1/test-support/search}
 * endpoints — there is no raw-path passthrough, so the server only ever runs these read-only ops.
 */
public final class SearchClient {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final String TEST_SUPPORT = "/v1/test-support/search";

  private final ServerHandle server;
  private final HttpClient http;
  private final URI base;

  public SearchClient(final ServerHandle server) {
    this.server = server;
    if (server.isExternal()) {
      this.http = null;
      this.base = null;
    } else {
      // ES/OpenSearch expose HTTP/1.1-only REST over cleartext, but the JDK client defaults to
      // HTTP_2 and attempts an h2c upgrade on every request. A slow, large exchange has been seen
      // to leave that connection desynchronised, surfacing as an unreadable
      // "Frame type(34) ... exceeds MAX_FRAME_SIZE" rather than the real problem.
      this.http =
          HttpClient.newBuilder()
              .connectTimeout(TIMEOUT)
              .version(HttpClient.Version.HTTP_1_1)
              .build();
      this.base =
          URI.create(
              server.searchScheme() + "://" + server.searchHost() + ":" + server.searchPort());
    }
  }

  /** Doc count for an index/alias. */
  public JsonNode count(final String index) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyGet(TEST_SUPPORT + "/count?index=" + encode(index)));
    } else {
      result = engineGet("/" + index + "/_count");
    }
    return result;
  }

  /** Doc count for an index/alias matching the given query body. */
  public JsonNode count(final String index, final String query) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyPost(TEST_SUPPORT + "/count?index=" + encode(index), query));
    } else {
      result = enginePost("/" + index + "/_count", query);
    }
    return result;
  }

  /** Search an index/alias with the given query body. */
  public JsonNode search(final String index, final String query) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyPost(TEST_SUPPORT + "/search?index=" + encode(index), query));
    } else {
      result = enginePost("/" + index + "/_search", query);
    }
    return result;
  }

  /** Backing-index map for an alias (each top-level key is a backing index). */
  public JsonNode alias(final String name) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyGet(TEST_SUPPORT + "/alias?name=" + encode(name)));
    } else {
      result = engineGet("/_alias/" + name);
    }
    return result;
  }

  public JsonNode get(final String path) {
    requireEmbedded("GET " + path);
    return execute(request(path).GET().build());
  }

  public JsonNode post(final String path, final String jsonBody) {
    requireEmbedded("POST " + path);
    return execute(
        request(path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
            .build());
  }

  public JsonNode put(final String path, final String jsonBody) {
    requireEmbedded("PUT " + path);
    return execute(
        request(path)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(jsonBody))
            .build());
  }

  public void delete(final String path) {
    requireEmbedded("DELETE " + path);
    try {
      final HttpResponse<String> response =
          http.send(request(path).DELETE().build(), HttpResponse.BodyHandlers.ofString());
      final int status = response.statusCode();
      final boolean success = (status >= 200 && status < 300) || status == 404;
      if (!success) {
        throw new SearchClientException(
            "HTTP " + status + " from DELETE " + path + ": " + response.body());
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SearchClientException("DELETE " + path + " interrupted", e);
    } catch (final IOException e) {
      throw new SearchClientException("DELETE " + path + " failed", e);
    }
  }

  /** Mapping JSON for an index/alias. */
  public JsonNode mapping(final String index) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyGet(TEST_SUPPORT + "/mapping?index=" + encode(index)));
    } else {
      result = engineGet("/" + index + "/_mapping");
    }
    return result;
  }

  /** Index names matching the pattern (a JSON array from {@code _cat/indices}). */
  public JsonNode indices(final String pattern) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyGet(TEST_SUPPORT + "/indices?pattern=" + encode(pattern)));
    } else {
      result = engineGet("/_cat/indices/" + pattern + "?format=json&h=index");
    }
    return result;
  }

  /** A document by id, read in real time, with its {@code _version} and {@code _seq_no}. */
  public JsonNode document(final String index, final UUID id) {
    final JsonNode result;
    if (server.isExternal()) {
      result = parse(proxyGet(TEST_SUPPORT + "/doc?index=" + encode(index) + "&id=" + id));
    } else {
      result = engineGet("/" + index + "/_doc/" + id);
    }
    return result;
  }

  /** Whether an index (or alias) with the given name exists. */
  public boolean indexExists(final String name) {
    return server.isExternal() ? existsViaServer("index", name) : headExists("/" + name);
  }

  /** Whether an alias with the given name exists. */
  public boolean aliasExists(final String name) {
    return server.isExternal() ? existsViaServer("alias", name) : headExists("/_alias/" + name);
  }

  private boolean existsViaServer(final String kind, final String name) {
    return parse(proxyGet(TEST_SUPPORT + "/exists?" + kind + "=" + encode(name)))
        .path("exists")
        .asBoolean();
  }

  private String proxyGet(final String path) {
    return proxy(HttpMethod.GET, path, null);
  }

  private String proxyPost(final String path, final String body) {
    return proxy(HttpMethod.POST, path, body);
  }

  private String proxy(final HttpMethod method, final String path, final String body) {
    try {
      return server.sdk().getHttpClient().executeForString(method, path, body);
    } catch (final RuntimeException e) {
      throw new SearchClientException(method + " " + path + " via test-support endpoint failed", e);
    }
  }

  private static String encode(final String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static JsonNode parse(final String body) {
    try {
      return MAPPER.readTree(body);
    } catch (final IOException e) {
      throw new SearchClientException("Failed to parse search response: " + body, e);
    }
  }

  private JsonNode engineGet(final String path) {
    return execute(request(path).GET().build());
  }

  private JsonNode enginePost(final String path, final String jsonBody) {
    return execute(
        request(path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
            .build());
  }

  private boolean headExists(final String path) {
    try {
      final HttpResponse<Void> response =
          http.send(
              request(path).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
              HttpResponse.BodyHandlers.discarding());
      return response.statusCode() >= 200 && response.statusCode() < 300;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SearchClientException("HEAD " + path + " interrupted", e);
    } catch (final IOException e) {
      throw new SearchClientException("HEAD " + path + " failed", e);
    }
  }

  /**
   * The raw {@link #get}/{@link #post}/{@link #put}/{@link #delete} helpers talk straight to the
   * engine over {@code base}/{@code http}, which are null in external mode (there is no raw-path
   * passthrough — only the typed read-only proxy). Fail fast with a clear message instead of a bare
   * NPE so an external-mode run is self-explanatory.
   */
  private void requireEmbedded(final String operation) {
    if (server.isExternal()) {
      throw new SearchClientException(
          operation
              + " requires direct engine access, which is unavailable in external mode "
              + "(the test-support proxy exposes only read-only introspection).");
    }
  }

  /**
   * {@link #TIMEOUT} was only ever a connect timeout, so an exchange that stalled after the
   * handshake ran unbounded -- one shape-canary GET was observed hanging for 80s before it failed.
   * Every request is built here so it carries a response deadline too.
   */
  private HttpRequest.Builder request(final String path) {
    return HttpRequest.newBuilder(base.resolve(path)).timeout(TIMEOUT);
  }

  private JsonNode execute(final HttpRequest request) {
    try {
      final HttpResponse<String> response =
          http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() >= 400) {
        throw new SearchClientException(
            "HTTP " + response.statusCode() + " from " + request.uri() + ": " + response.body());
      }
      return MAPPER.readTree(response.body());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SearchClientException(request.method() + " " + request.uri() + " interrupted", e);
    } catch (final IOException e) {
      throw new SearchClientException(request.method() + " " + request.uri() + " failed", e);
    }
  }

  public static final class SearchClientException extends RuntimeException {
    public SearchClientException(final String message) {
      super(message);
    }

    public SearchClientException(final String message, final Throwable cause) {
      super(message, cause);
    }
  }
}
