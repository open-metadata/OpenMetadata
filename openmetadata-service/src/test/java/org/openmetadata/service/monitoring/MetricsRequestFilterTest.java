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

  @AfterEach
  void clearContext() {
    RequestLatencyContext.clearContext();
  }

  @Test
  void capturesCorrelationIdHeaderAndPropagatesAcrossWrappedTasks() throws Exception {
    final MetricsRequestFilter filter = new MetricsRequestFilter(mock(OpenMetadataMetrics.class));
    final ContainerRequestContext requestContext = mock(ContainerRequestContext.class);
    final ContainerResponseContext responseContext = mock(ContainerResponseContext.class);
    final UriInfo uriInfo = mock(UriInfo.class);
    when(requestContext.getUriInfo()).thenReturn(uriInfo);
    when(uriInfo.getPath()).thenReturn("v1/tables");
    when(requestContext.getMethod()).thenReturn("GET");
    when(requestContext.getHeaderString(RequestLatencyContext.CORRELATION_ID_HEADER))
        .thenReturn("corr-test-42");

    filter.filter(requestContext);
    assertNotNull(RequestLatencyContext.getContext());
    assertEquals("corr-test-42", RequestLatencyContext.getContext().getCorrelationId());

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
    assertEquals("corr-test-42", workerCorrelationId.get());
    assertNull(afterWorker.get(), "wrapped worker must clear RequestLatencyContext on exit");

    filter.filter(requestContext, responseContext);
    assertNull(RequestLatencyContext.getContext());
  }

  @Test
  void recordsNullCorrelationIdWhenHeaderIsAbsent() {
    final MetricsRequestFilter filter = new MetricsRequestFilter(mock(OpenMetadataMetrics.class));
    final ContainerRequestContext requestContext = mock(ContainerRequestContext.class);
    final ContainerResponseContext responseContext = mock(ContainerResponseContext.class);
    final UriInfo uriInfo = mock(UriInfo.class);
    when(requestContext.getUriInfo()).thenReturn(uriInfo);
    when(uriInfo.getPath()).thenReturn("v1/tables");
    when(requestContext.getMethod()).thenReturn("GET");

    filter.filter(requestContext);
    assertNotNull(RequestLatencyContext.getContext());
    assertNull(RequestLatencyContext.getContext().getCorrelationId());

    filter.filter(requestContext, responseContext);
    assertNull(RequestLatencyContext.getContext());
  }
}
