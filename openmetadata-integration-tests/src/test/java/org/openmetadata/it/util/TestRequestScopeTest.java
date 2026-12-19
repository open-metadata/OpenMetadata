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

  @Test
  void nestedScopesShareIdAndClearOnlyAfterLastCloses() {
    assertNull(TestRequestScope.currentId());
    assertEquals(Map.of(), TestRequestScope.currentHeaders());

    final TestRequestScope.Scope outer = TestRequestScope.open();
    final TestRequestScope.Scope inner = TestRequestScope.open();
    assertNotNull(outer.id());
    assertEquals(outer.id(), inner.id());
    assertEquals(
        Map.of(TestRequestScope.HEADER_NAME, outer.id()), TestRequestScope.currentHeaders());

    // Closing inner twice must not drop outer's active correlation ID.
    inner.close();
    inner.close();
    assertEquals(outer.id(), TestRequestScope.currentId());

    outer.close();
    outer.close();
    assertNull(TestRequestScope.currentId());
    assertEquals(Map.of(), TestRequestScope.currentHeaders());
  }

  @Test
  void concurrentThreadsGetDistinctCorrelationIds() throws Exception {
    final AtomicReference<String> peerId = new AtomicReference<>();
    try (var local = TestRequestScope.open()) {
      final Thread peer =
          new Thread(
              () -> {
                try (var other = TestRequestScope.open()) {
                  peerId.set(other.id());
                }
              });
      peer.start();
      peer.join();
      assertNotNull(peerId.get());
      assertNotEquals(local.id(), peerId.get());
    }
  }

  @Test
  void applyHeaderAndMatchesCurrentRequestFollowActiveScope() {
    try (var scope = TestRequestScope.open()) {
      final HttpRequest request =
          TestRequestScope.applyHeader(HttpRequest.newBuilder(URI.create("http://localhost/test")))
              .GET()
              .build();
      assertEquals(
          scope.id(), request.headers().firstValue(TestRequestScope.HEADER_NAME).orElse(null));

      assertFalse(TestRequestScope.matchesCurrentRequest(scope.id()));
      RequestLatencyContext.startRequest("/v1/test", "GET", "/v1/test", scope.id());
      try {
        assertTrue(TestRequestScope.matchesCurrentRequest(scope.id()));
        assertFalse(TestRequestScope.matchesCurrentRequest("different-id"));
      } finally {
        RequestLatencyContext.clearContext();
      }
    }
  }
}
