package org.openmetadata.it.util;

import java.net.http.HttpRequest;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.openmetadata.service.monitoring.RequestLatencyContext;

/**
 * Re-entrant thread-local correlation ID for HTTP-driven SQL counters and failure probes.
 *
 * <p>Opening a scope binds an {@code X-OM-Test-Id} value to the calling test thread so outbound SDK
 * and raw HTTP requests carry it to the embedded server, where {@code MetricsRequestFilter} stores
 * it on {@link RequestLatencyContext.RequestContext}
 * (ADR:2026-12-19-x-om-test-id-scopes-test-sql-instrumentation-only). Nested scopes on the same
 * thread reuse the same ID so multiple counters/probes inside one {@code try}-with-resources block
 * observe the same requests, while concurrent test threads get distinct IDs and never cross-count
 * or steal each other's failure injections.
 */
public final class TestRequestScope {
  public static final String HEADER_NAME = RequestLatencyContext.CORRELATION_ID_HEADER;
  private static final ThreadLocal<ActiveScope> ACTIVE = new ThreadLocal<>();

  private TestRequestScope() {}

  /**
   * Opens a correlation scope on the calling thread, reusing any already-active scope on this
   * thread so nested counters/probes observe the same outbound requests.
   */
  public static Scope open() {
    ActiveScope active = ACTIVE.get();
    if (active == null) {
      active = new ActiveScope(UUID.randomUUID().toString());
      ACTIVE.set(active);
    } else {
      active.refCount.incrementAndGet();
    }
    return new Scope(active);
  }

  /** Returns the active correlation ID for the calling thread, or {@code null} if none is open. */
  public static String currentId() {
    final ActiveScope active = ACTIVE.get();
    return active != null ? active.id : null;
  }

  /** Dynamic header map for {@code OpenMetadataConfig.Builder#headerProvider}. */
  public static Map<String, String> currentHeaders() {
    final String id = currentId();
    return id != null ? Map.of(HEADER_NAME, id) : Map.of();
  }

  /** Attaches the active correlation header to a raw {@link HttpRequest.Builder}, if any. */
  public static HttpRequest.Builder applyHeader(final HttpRequest.Builder builder) {
    final String id = currentId();
    if (id != null) {
      builder.header(HEADER_NAME, id);
    }
    return builder;
  }

  /** Returns {@code true} when the server thread is serving a request matching {@code scopeId}. */
  public static boolean matchesCurrentRequest(final String scopeId) {
    final RequestLatencyContext.RequestContext request = RequestLatencyContext.getContext();
    return scopeId != null && request != null && scopeId.equals(request.getCorrelationId());
  }

  private static final class ActiveScope {
    private final String id;
    private final AtomicInteger refCount = new AtomicInteger(1);

    private ActiveScope(final String id) {
      this.id = id;
    }
  }

  public static final class Scope implements AutoCloseable {
    private final ActiveScope active;
    private final AtomicBoolean closed = new AtomicBoolean();

    private Scope(final ActiveScope active) {
      this.active = active;
    }

    public String id() {
      return active.id;
    }

    @Override
    public void close() {
      if (closed.compareAndSet(false, true) && active.refCount.decrementAndGet() == 0) {
        if (ACTIVE.get() == active) {
          ACTIVE.remove();
        }
      }
    }
  }
}
