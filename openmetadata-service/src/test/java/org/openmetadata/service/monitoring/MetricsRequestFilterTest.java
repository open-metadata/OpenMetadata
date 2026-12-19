package org.openmetadata.service.monitoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Verifies request correlation ID capture in {@link MetricsRequestFilter} and context propagation. */
class MetricsRequestFilterTest {

  private static final String TEST_PATH = "v1/tables";
  private static final String HTTP_GET = "GET";
  private static final String CORRELATION_ID = "corr-test-42";

  @AfterEach
  void clearContext() {
    RequestLatencyContext.clearContext();
  }

  @Test
  void capturesCorrelationIdHeaderIntoRequestContext() {
    final MetricsRequestFilter filter = createFilter();
    filter.filter(requestWithCorrelationId(CORRELATION_ID));

    assertNotNull(RequestLatencyContext.getContext());
    assertEquals(CORRELATION_ID, RequestLatencyContext.getContext().getCorrelationId());
  }

  @Test
  void propagatesCorrelationIdToWrappedWorkerAndClearsOnExit() throws Exception {
    final MetricsRequestFilter filter = createFilter();
    filter.filter(requestWithCorrelationId(CORRELATION_ID));

    final WorkerObservation observation = runWrappedOnWorker();
    assertEquals(CORRELATION_ID, observation.correlationId());
    assertNull(
        observation.contextAfterExit(), "wrapped worker must clear RequestLatencyContext on exit");
  }

  @Test
  void clearsRequestContextOnResponse() {
    final MetricsRequestFilter filter = createFilter();
    final ContainerRequestContext requestContext = requestWithCorrelationId(CORRELATION_ID);
    filter.filter(requestContext);

    filter.filter(requestContext, mock(ContainerResponseContext.class));
    assertNull(RequestLatencyContext.getContext());
  }

  @Test
  void recordsNullCorrelationIdWhenHeaderIsAbsent() {
    final MetricsRequestFilter filter = createFilter();
    final ContainerRequestContext requestContext = requestWithCorrelationId(null);

    filter.filter(requestContext);
    assertNotNull(RequestLatencyContext.getContext());
    assertNull(RequestLatencyContext.getContext().getCorrelationId());

    filter.filter(requestContext, mock(ContainerResponseContext.class));
    assertNull(RequestLatencyContext.getContext());
  }

  private static MetricsRequestFilter createFilter() {
    return new MetricsRequestFilter(mock(OpenMetadataMetrics.class));
  }

  private static ContainerRequestContext requestWithCorrelationId(final String correlationId) {
    final ContainerRequestContext requestContext = mock(ContainerRequestContext.class);
    final UriInfo uriInfo = mock(UriInfo.class);
    when(requestContext.getUriInfo()).thenReturn(uriInfo);
    when(uriInfo.getPath()).thenReturn(TEST_PATH);
    when(requestContext.getMethod()).thenReturn(HTTP_GET);
    if (correlationId != null) {
      when(requestContext.getHeaderString(RequestLatencyContext.CORRELATION_ID_HEADER))
          .thenReturn(correlationId);
    }
    return requestContext;
  }

  private static WorkerObservation runWrappedOnWorker() throws InterruptedException {
    final AtomicReference<String> workerCorrelationId = new AtomicReference<>();
    final AtomicReference<RequestLatencyContext.RequestContext> afterWorker =
        new AtomicReference<>();
    final Runnable wrapped =
        RequestLatencyContext.wrapWithContext(
            () -> workerCorrelationId.set(RequestLatencyContext.getContext().getCorrelationId()));
    final Thread worker =
        new Thread(
            () -> {
              wrapped.run();
              afterWorker.set(RequestLatencyContext.getContext());
            });
    worker.start();
    worker.join();
    return new WorkerObservation(workerCorrelationId.get(), afterWorker.get());
  }

  private record WorkerObservation(
      String correlationId, RequestLatencyContext.RequestContext contextAfterExit) {}
}
