package org.openmetadata.it.tests.alerts;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** A local HTTP endpoint that records every request the alert pipeline sends to it. */
public final class RecordingReceiver implements AutoCloseable {

  public record Received(
      String path,
      String query,
      String method,
      String body,
      boolean signed,
      Map<String, String> headers) {}

  private static final String SIGNATURE_HEADER = "X-OM-Signature";
  private static final byte[] EMPTY_JSON = "{}".getBytes(StandardCharsets.UTF_8);

  private final HttpServer server;
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final Map<String, Integer> statusByPath = new ConcurrentHashMap<>();
  private final Map<String, byte[]> bodyByPath = new ConcurrentHashMap<>();
  private final Map<String, Duration> delayByPath = new ConcurrentHashMap<>();
  private final Map<String, Gate> gateByPath = new ConcurrentHashMap<>();
  private final AtomicInteger inFlight = new AtomicInteger();

  public RecordingReceiver() throws IOException {
    server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext("/", this::record);
    server.setExecutor(Executors.newCachedThreadPool());
    server.start();
  }

  public void answer(String path, int status) {
    statusByPath.put(path, status);
  }

  /** Answers {@code path} with this JSON body instead of an empty object. */
  public void answer(String path, String json) {
    bodyByPath.put(path, json.getBytes(StandardCharsets.UTF_8));
  }

  /** Makes the endpoint slow, so a test can act while a send is in flight. */
  public void delay(String path, Duration delay) {
    delayByPath.put(path, delay);
  }

  /**
   * Holds the first request to {@code path} until the gate opens, so a test acts while the send of
   * a turn the server runs is in flight. The gate opens by itself after {@link Gate#HELD_AT_MOST},
   * within a destination's default read timeout, so a test that fails never leaves a turn held.
   */
  public Gate hold(String path) {
    Gate gate = new Gate();
    gateByPath.put(path, gate);
    return gate;
  }

  /** A request held at the receiver: reached once it arrives, released once opened. */
  public static final class Gate implements AutoCloseable {
    public static final Duration HELD_AT_MOST = Duration.ofSeconds(10);
    private static final Duration REACHED_WITHIN = Duration.ofSeconds(90);
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch opened = new CountDownLatch(1);

    /** Whether a held request arrived within the time a server takes to list and run an alert. */
    public boolean awaitReached() throws InterruptedException {
      return reached.await(REACHED_WITHIN.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void open() {
      opened.countDown();
    }

    @Override
    public void close() {
      open();
    }

    private void holdOnce() {
      if (reached.getCount() > 0) {
        reached.countDown();
        try {
          opened.await(HELD_AT_MOST.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  public int inFlight() {
    return inFlight.get();
  }

  // The name, not 127.0.0.1: outgoing requests to a loopback address are refused by the server.
  public String url(String path) {
    return "http://localhost:" + port() + path;
  }

  public int port() {
    return server.getAddress().getPort();
  }

  public List<Received> received() {
    return List.copyOf(received);
  }

  private void record(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    boolean signed = exchange.getRequestHeaders().containsKey(SIGNATURE_HEADER);
    String query = exchange.getRequestURI().getQuery();
    received.add(
        new Received(path, query, exchange.getRequestMethod(), body, signed, headersOf(exchange)));
    waitIfSlow(path);
    Gate gate = gateByPath.get(path);
    if (gate != null) {
      gate.holdOnce();
    }
    byte[] answer = bodyByPath.getOrDefault(path, EMPTY_JSON);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(statusByPath.getOrDefault(path, 200), answer.length);
    exchange.getResponseBody().write(answer);
    exchange.close();
  }

  private static Map<String, String> headersOf(HttpExchange exchange) {
    Map<String, String> headers = new HashMap<>();
    exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, values.getFirst()));
    return Map.copyOf(headers);
  }

  private void waitIfSlow(String path) {
    Duration delay = delayByPath.getOrDefault(path, Duration.ZERO);
    if (!delay.isZero()) {
      inFlight.incrementAndGet();
      try {
        TimeUnit.MILLISECONDS.sleep(delay.toMillis());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        inFlight.decrementAndGet();
      }
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
