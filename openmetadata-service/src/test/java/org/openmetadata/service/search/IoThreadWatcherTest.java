package org.openmetadata.service.search;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.hc.client5.http.async.methods.SimpleHttpRequest;
import org.apache.hc.client5.http.async.methods.SimpleHttpResponse;
import org.apache.hc.client5.http.async.methods.SimpleRequestProducer;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.client5.http.impl.async.HttpAsyncClients;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.nio.entity.BasicAsyncEntityConsumer;
import org.apache.hc.core5.http.nio.support.AbstractAsyncResponseConsumer;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.reactor.IOReactorConfig;
import org.apache.hc.core5.reactor.IOReactorShutdownException;
import org.apache.hc.core5.reactor.IOReactorStatus;
import org.apache.hc.core5.util.TimeValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.opensearch.OpenSearchClient;

class IoThreadWatcherTest {
  private HttpServer server;
  private String url;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          final byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void reportsTheIoThreadAnOutOfMemoryErrorKilled() throws Exception {
    final IoThreadWatcher watcher = new IoThreadWatcher("test-dispatch");
    try (CloseableHttpAsyncClient client = singleIoThreadClient(watcher)) {
      client.start();
      assertEquals(200, get(client).getCode());

      sendRequestWhoseResponseThrows(client, new OutOfMemoryError("Java heap space"));

      await()
          .dontCatchUncaughtExceptions()
          .atMost(Duration.ofSeconds(10))
          .until(watcher::hasDeadThread);
      // The client's own status changes only once a new connection reaches the dead thread.
      assertEquals(IOReactorStatus.ACTIVE, client.getStatus());
      final ExecutionException failure = assertThrows(ExecutionException.class, () -> get(client));
      assertInstanceOf(IOReactorShutdownException.class, failure.getCause());
      assertNotEquals(IOReactorStatus.ACTIVE, client.getStatus());
    }
  }

  @Test
  void closingTheClientIsNotADeath() throws Exception {
    final IoThreadWatcher watcher = new IoThreadWatcher("test-dispatch");
    final CloseableHttpAsyncClient client = singleIoThreadClient(watcher);
    client.start();
    assertEquals(200, get(client).getCode());

    client.close(CloseMode.GRACEFUL);
    client.awaitShutdown(TimeValue.ofSeconds(10));

    assertFalse(watcher.hasDeadThread());
  }

  @Test
  void createsNamedDaemonThreads() {
    final Thread thread = new IoThreadWatcher("test-dispatch").threadFactory().newThread(() -> {});

    assertTrue(thread.isDaemon());
    assertEquals("test-dispatch-1", thread.getName());
  }

  // If a client library upgrade stops using our thread factory, the health check can never fail.
  // These two tests catch that.
  @Test
  void openSearchClientRunsItsIoOnWatchedThreads() {
    final Set<Thread> before = Thread.getAllStackTraces().keySet();
    final OpenSearchClient client = new OpenSearchClient(searchConfiguration());
    try {
      awaitNewThreadNamed("opensearch-io-", before);
    } finally {
      client.close();
    }
  }

  @Test
  void elasticSearchClientRunsItsIoOnWatchedThreads() throws IOException {
    final Set<Thread> before = Thread.getAllStackTraces().keySet();
    final ElasticSearchClient client = new ElasticSearchClient(searchConfiguration());
    try {
      awaitNewThreadNamed("elasticsearch-io-", before);
    } finally {
      ((Rest5Client) client.getLowLevelClient()).close();
    }
  }

  private ElasticSearchConfiguration searchConfiguration() {
    return new ElasticSearchConfiguration()
        .withHost("127.0.0.1")
        .withPort(server.getAddress().getPort())
        .withScheme("http")
        .withConnectionTimeoutSecs(5)
        .withSocketTimeoutSecs(5)
        .withConnectionRequestTimeoutSecs(5)
        .withMaxConnTotal(5)
        .withMaxConnPerRoute(5);
  }

  private static void awaitNewThreadNamed(final String prefix, final Set<Thread> before) {
    await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () ->
                Thread.getAllStackTraces().keySet().stream()
                    .anyMatch(
                        thread -> thread.getName().startsWith(prefix) && !before.contains(thread)));
  }

  // The error the test throws must end on the client's thread: a default handler (Awaitility sets
  // one while waiting) would hand an OutOfMemoryError to JUnit, which aborts the whole test run.
  private static CloseableHttpAsyncClient singleIoThreadClient(final IoThreadWatcher watcher) {
    return HttpAsyncClients.custom()
        .setIOReactorConfig(IOReactorConfig.custom().setIoThreadCount(1).build())
        .setThreadFactory(task -> swallowingUncaught(watcher.threadFactory().newThread(task)))
        .build();
  }

  private static Thread swallowingUncaught(final Thread thread) {
    thread.setUncaughtExceptionHandler((ignoredThread, ignoredError) -> {});
    return thread;
  }

  private SimpleHttpResponse get(final CloseableHttpAsyncClient client) throws Exception {
    return client.execute(SimpleHttpRequest.create("GET", url), null).get(5, TimeUnit.SECONDS);
  }

  // Throws on the client's I/O thread, outside any guard in the response path.
  private void sendRequestWhoseResponseThrows(
      final CloseableHttpAsyncClient client, final Error error) {
    client.execute(
        SimpleRequestProducer.create(SimpleHttpRequest.create("GET", url)),
        new AbstractAsyncResponseConsumer<Void, byte[]>(new BasicAsyncEntityConsumer()) {
          @Override
          protected Void buildResult(
              final HttpResponse response, final byte[] entity, final ContentType type) {
            throw error;
          }

          @Override
          public void informationResponse(final HttpResponse response, final HttpContext context) {
            // No interim responses in this test.
          }
        },
        null);
  }
}
