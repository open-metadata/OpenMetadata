package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.pollinterval.FixedPollInterval;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.TestNamespace.EntityRoot;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

class NamespaceCleanupTest {

  @Test
  @DisplayName("Cleanup checks the cascade immediately instead of sleeping through a poll delay")
  void cascadePollIsNotFixed() {
    // Awaitility derives the poll *delay* — the wait before the very first check — from the poll
    // interval when that interval is a FixedPollInterval and no delay is set explicitly (see
    // ConditionFactory#pollInterval). Under a flat 5s interval every namespace cleanup therefore
    // idled 5s before it ever asked whether the cascade was done: 5265 cleanups x ~5s in a single
    // parallel lane, which is what pushed the lane past its 65m budget.
    assertFalse(
        NamespaceCleanup.CASCADE_POLL instanceof FixedPollInterval,
        "A fixed poll interval makes Awaitility sleep one full interval before the first check");

    Duration firstInterval = NamespaceCleanup.CASCADE_POLL.next(1, Duration.ofSeconds(30));
    assertTrue(
        firstInterval.compareTo(Duration.ofMillis(500)) <= 0,
        "First poll must land in well under a second, was " + firstInterval);
  }

  @Test
  @DisplayName("Cascade polling backs off so a long delete is not hammered")
  void cascadePollBacksOffUpToTheCap() {
    Duration first = NamespaceCleanup.CASCADE_POLL.next(1, Duration.ZERO);
    Duration second = NamespaceCleanup.CASCADE_POLL.next(2, first);

    assertTrue(second.compareTo(first) > 0, "Interval should grow between polls");
    assertEquals(
        NamespaceCleanup.MAX_CASCADE_POLL,
        NamespaceCleanup.CASCADE_POLL.next(9, NamespaceCleanup.MAX_CASCADE_POLL),
        "Backoff must stop at the cap so a 15-minute cascade stays cheap");
  }

  @Test
  @DisplayName("Tracking a type cleanup cannot delete fails instead of leaving the entity behind")
  void trackingATypeWithNoDeleteRouteFails() {
    final TestNamespace namespace = new TestNamespace("NamespaceCleanupTest");

    final IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> namespace.trackRoot("noSuchEntityType", UUID.randomUUID()));

    assertTrue(
        refused.getMessage().contains("'noSuchEntityType'"),
        "The failure should name the untracked type, was: " + refused.getMessage());
    assertEquals(
        List.of(), namespace.trackedRoots(), "A refused root should not be tracked for cleanup");
  }

  @Test
  @DisplayName("Sync cleanup deletes roots directly without issuing polling GETs")
  void syncCleanupDeletesDirectlyWithoutPolling() {
    final HttpClient http = mock(HttpClient.class);
    final UUID id = UUID.randomUUID();
    final String expectedPath =
        "/v1/services/databaseServices/" + id + "?hardDelete=true&recursive=true";

    NamespaceCleanup.deleteNonEmptyRoots(
        List.of(new EntityRoot(Entity.DATABASE_SERVICE, id)), http, false);

    verify(http).execute(HttpMethod.DELETE, expectedPath, null, Object.class);
    verify(http, never()).execute(eq(HttpMethod.GET), any(), any(), eq(Object.class));
  }

  @Test
  @DisplayName("Async cleanup uses /async/ endpoint and polls until 404")
  void asyncCleanupUsesAsyncRouteAndAwaitsGone() {
    final HttpClient http = mock(HttpClient.class);
    final UUID id = UUID.randomUUID();
    final String deletePath =
        "/v1/services/databaseServices/async/" + id + "?hardDelete=true&recursive=true";
    final String getPath = "/v1/services/databaseServices/" + id + "?include=all";
    when(http.execute(HttpMethod.GET, getPath, null, Object.class))
        .thenThrow(new OpenMetadataException("Not found", 404));

    NamespaceCleanup.deleteNonEmptyRoots(
        List.of(new EntityRoot(Entity.DATABASE_SERVICE, id)), http, true);

    verify(http).execute(HttpMethod.DELETE, deletePath, null, Object.class);
    verify(http).execute(HttpMethod.GET, getPath, null, Object.class);
  }

  @Test
  @DisplayName("Context files always await 404 because hard delete runs asynchronously on /{id}")
  void contextFileHardDeleteAwaitsGoneInSyncMode() {
    final HttpClient http = mock(HttpClient.class);
    final UUID id = UUID.randomUUID();
    final String deletePath =
        "/v1/contextCenter/drive/files/" + id + "?hardDelete=true&recursive=true";
    final String getPath = "/v1/contextCenter/drive/files/" + id + "?include=all";
    when(http.execute(HttpMethod.GET, getPath, null, Object.class))
        .thenThrow(new OpenMetadataException("Not found", 404));

    NamespaceCleanup.deleteNonEmptyRoots(
        List.of(new EntityRoot(Entity.CONTEXT_FILE, id)), http, false);

    verify(http).execute(HttpMethod.DELETE, deletePath, null, Object.class);
    verify(http).execute(HttpMethod.GET, getPath, null, Object.class);
  }
}
