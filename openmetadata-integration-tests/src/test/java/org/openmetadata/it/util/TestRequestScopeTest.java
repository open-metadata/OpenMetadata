package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.monitoring.RequestLatencyContext;

/** Pins re-entrant scoping, idempotent close, and thread isolation for {@link TestRequestScope}. */
class TestRequestScopeTest {

  private static final URI TEST_URI = URI.create("http://localhost/test");
  private static final String TEST_PATH = "/v1/test";
  private static final String HTTP_GET = "GET";
  private static final String DIFFERENT_ID = "different-id";

  @Test
  void reportsEmptyStateBeforeOpeningScope() {
    assertNull(TestRequestScope.currentId());
    assertEquals(Map.of(), TestRequestScope.currentHeaders());
  }

  @Test
  void nestedScopesShareIdAndExposeHeader() {
    try (var outer = TestRequestScope.open();
        var inner = TestRequestScope.open()) {
      assertNotNull(outer.id());
      assertEquals(outer.id(), inner.id());
      assertEquals(
          Map.of(TestRequestScope.HEADER_NAME, outer.id()), TestRequestScope.currentHeaders());
    }
    assertNull(TestRequestScope.currentId());
    assertEquals(Map.of(), TestRequestScope.currentHeaders());
  }

  @Test
  void idempotentInnerClosePreservesOuterScope() {
    final TestRequestScope.Scope outer = TestRequestScope.open();
    final TestRequestScope.Scope inner = TestRequestScope.open();

    // Closing inner twice must not drop outer's active correlation ID.
    inner.close();
    inner.close();
    assertEquals(outer.id(), TestRequestScope.currentId());

    outer.close();
    outer.close();
    assertNull(TestRequestScope.currentId());
  }

  @Test
  void concurrentThreadsGetDistinctCorrelationIds() throws Exception {
    try (var local = TestRequestScope.open()) {
      final String peerId = openScopeIdOnNewThread();
      assertNotNull(peerId);
      assertNotEquals(local.id(), peerId);
    }
  }

  @Test
  void applyHeaderAttachesActiveScopeCorrelationId() {
    try (var scope = TestRequestScope.open()) {
      final HttpRequest request =
          TestRequestScope.applyHeader(HttpRequest.newBuilder(TEST_URI)).GET().build();
      assertEquals(
          scope.id(), request.headers().firstValue(TestRequestScope.HEADER_NAME).orElse(null));
    }
  }

  @Test
  void matchesCurrentRequestOnlyForMatchingCorrelationId() {
    try (var scope = TestRequestScope.open()) {
      assertFalse(TestRequestScope.matchesCurrentRequest(scope.id()));
      RequestLatencyContext.startRequest(TEST_PATH, HTTP_GET, TEST_PATH, scope.id());
      try {
        assertTrue(TestRequestScope.matchesCurrentRequest(scope.id()));
        assertFalse(TestRequestScope.matchesCurrentRequest(DIFFERENT_ID));
      } finally {
        RequestLatencyContext.clearContext();
      }
    }
  }

  private static String openScopeIdOnNewThread() throws InterruptedException {
    final AtomicReference<String> peerId = new AtomicReference<>();
    final Thread peer =
        new Thread(
            () -> {
              try (var other = TestRequestScope.open()) {
                peerId.set(other.id());
              }
            });
    peer.start();
    peer.join();
    return peerId.get();
  }
}
