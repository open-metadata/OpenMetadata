package org.openmetadata.service.apps.bundles.searchIndex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import org.apache.hc.core5.util.Deadline;
import org.apache.hc.core5.util.DeadlineTimeoutException;
import org.junit.jupiter.api.Test;

class BulkRetryPolicyTest {

  @Test
  void backoffDoublesFromTheInitialDelayUpToTheCap() {
    BulkRetryPolicy policy = new BulkRetryPolicy(5, 1_000, 10_000);

    assertEquals(1_000, policy.backoffMillis(0));
    assertEquals(2_000, policy.backoffMillis(1));
    assertEquals(4_000, policy.backoffMillis(2));
    assertEquals(8_000, policy.backoffMillis(3));
    assertEquals(10_000, policy.backoffMillis(4));
    assertEquals(10_000, policy.backoffMillis(1_000), "large attempt numbers must not overflow");
  }

  @Test
  void liveWritesKeepTheirShortBackoffAndGiveUpWithinTenSeconds() {
    assertEquals(3, BulkRetryPolicy.LIVE.maxRetries());
    assertEquals(100, BulkRetryPolicy.LIVE.backoffMillis(0));
    assertEquals(400, BulkRetryPolicy.LIVE.backoffMillis(2));
    assertEquals(10_000, BulkRetryPolicy.LIVE.maxLifetimeMillis());
  }

  @Test
  void retriesStopOnceTheRetryBudgetIsSpent() {
    BulkRetryPolicy policy = new BulkRetryPolicy(3, 100, 1_000);
    RuntimeException rejection = new RuntimeException("es_rejected_execution_exception");

    assertTrue(policy.shouldRetry(2, rejection));
    assertFalse(policy.shouldRetry(3, rejection));
  }

  @Test
  void waitingForAPooledConnectionIsRetriedEvenThoughItsMessageSaysOnlyOverdue() {
    DeadlineTimeoutException poolWait =
        DeadlineTimeoutException.from(
            Deadline.fromUnixMilliseconds(System.currentTimeMillis() - 100));

    assertFalse(poolWait.getMessage().toLowerCase(Locale.ROOT).contains("timeout"));
    assertTrue(BulkRetryPolicy.LIVE.shouldRetry(0, poolWait));
    assertTrue(BulkRetryPolicy.LIVE.shouldRetry(0, new CompletionException(poolWait)));
  }

  @Test
  void clusterPushbackIsRetriedButRejectedDocumentsAreNot() {
    BulkRetryPolicy policy = BulkRetryPolicy.LIVE;

    assertTrue(policy.shouldRetry(0, new RuntimeException("[es_rejected_execution_exception]")));
    assertTrue(policy.shouldRetry(0, new RuntimeException("status 429 too_many_requests")));
    assertTrue(policy.shouldRetry(0, new RuntimeException("Read timeout")));
    assertTrue(policy.shouldRetry(0, new RuntimeException("Request entity too large")));
    assertTrue(policy.shouldRetry(0, new RuntimeException("circuit_breaking_exception")));
    assertTrue(policy.shouldRetry(0, new RuntimeException((String) null)));
    assertFalse(policy.shouldRetry(0, new RuntimeException("mapper_parsing_exception")));
  }

  @Test
  void anItemRejectedForIndexingCapacityIsWorthReSendingButABadDocumentIsNot() {
    assertTrue(
        BulkRetryPolicy.isCapacityRejection(
            429,
            "rejected execution of primary operation [coordinating_and_primary_bytes=170375573,"
                + " replica_bytes=335672130, all_bytes=506047703, primary_operation_bytes=11466,"
                + " max_coordinating_and_primary_bytes=429496729]"));
    assertTrue(BulkRetryPolicy.isCapacityRejection(503, "no shard available"));
    assertTrue(BulkRetryPolicy.isCapacityRejection(200, "es_rejected_execution_exception"));
    assertTrue(BulkRetryPolicy.isCapacityRejection(500, "circuit_breaking_exception"));

    assertFalse(
        BulkRetryPolicy.isCapacityRejection(
            400, "can't merge a non object mapping [topicConfig.a.b] with an object mapping"));
    assertFalse(BulkRetryPolicy.isCapacityRejection(409, "version_conflict_engine_exception"));
    assertFalse(BulkRetryPolicy.isCapacityRejection(404, "document_missing_exception"));
    assertFalse(BulkRetryPolicy.isCapacityRejection(400, null));
  }

  @Test
  void aDiskOrManualWriteBlockIsNeitherACapacityRejectionNorRetried() {
    String floodStage =
        "index [table_search_index_rebuild_1765000000000] blocked by: [TOO_MANY_REQUESTS/12/disk"
            + " usage exceeded flood-stage watermark, index has read-only-allow-delete block];";
    String manualReadOnly =
        "index [table_search_index] blocked by: [FORBIDDEN/12/index read-only / allow delete"
            + " (api)];";
    String manualWrite = "index [table_search_index] blocked by: [FORBIDDEN/8/index write (api)];";
    String clusterReadOnly = "blocked by: [FORBIDDEN/6/cluster read-only (api)];";

    assertTrue(BulkRetryPolicy.isClusterWriteBlock(floodStage));
    assertTrue(BulkRetryPolicy.isClusterWriteBlock(manualReadOnly));
    assertTrue(BulkRetryPolicy.isClusterWriteBlock(manualWrite));
    assertTrue(BulkRetryPolicy.isClusterWriteBlock(clusterReadOnly));
    assertFalse(BulkRetryPolicy.isCapacityRejection(429, floodStage));
    assertFalse(BulkRetryPolicy.isCapacityRejection(403, manualReadOnly));
    assertFalse(
        BulkRetryPolicy.LIVE.shouldRetry(
            0, new RuntimeException("Request failed: [cluster_block_exception] " + floodStage)));
  }

  @Test
  void aBlockReportedInANestedCauseIsFoundAndNamedByItsReason() {
    String clusterReadOnly = "blocked by: [FORBIDDEN/6/cluster read-only (api)];";
    RuntimeException transportFailure =
        new RuntimeException(
            "Too Many Requests, read timeout",
            new IllegalStateException(
                "method [POST], URI [/_bulk], status line [HTTP/1.1 403 Forbidden]\n"
                    + "{\"error\":{\"type\":\"cluster_block_exception\",\"reason\":\""
                    + clusterReadOnly
                    + "\"},\"status\":403}"));

    assertEquals(Optional.of(clusterReadOnly), BulkRetryPolicy.clusterWriteBlock(transportFailure));
    assertFalse(BulkRetryPolicy.LIVE.shouldRetry(0, transportFailure));
    assertEquals(
        Optional.empty(), BulkRetryPolicy.clusterWriteBlock(new RuntimeException("Read timeout")));
  }

  @Test
  void aBlockTheClusterLiftsByItselfIsStillRetried() {
    String noMaster = "blocked by: [SERVICE_UNAVAILABLE/2/no master];";

    assertFalse(BulkRetryPolicy.isClusterWriteBlock(noMaster));
    assertTrue(BulkRetryPolicy.isCapacityRejection(503, noMaster));
    assertTrue(
        BulkRetryPolicy.LIVE.shouldRetry(
            0, new RuntimeException("[cluster_block_exception] " + noMaster + " timeout")));
    assertFalse(BulkRetryPolicy.isClusterWriteBlock(null));
    assertTrue(
        BulkRetryPolicy.isCapacityRejection(
            429, "rejected execution of primary operation [coordinating_and_primary_bytes=1]"));
  }

  @Test
  void aBulkGivesUpTwoMinutesAfterItsFirstSendUnlessToldOtherwise() {
    assertEquals(120_000, new BulkRetryPolicy(3, 1_000, 10_000).maxLifetimeMillis());
    assertEquals(500, new BulkRetryPolicy(3, 1_000, 10_000, 500).maxLifetimeMillis());
    assertEquals(0, new BulkRetryPolicy(3, 1_000, 10_000, -5).maxLifetimeMillis());
  }

  @Test
  void nonsensicalSettingsAreNormalisedInsteadOfBreakingTheSink() {
    BulkRetryPolicy negative = new BulkRetryPolicy(-1, -5, -10);
    assertEquals(new BulkRetryPolicy(0, 0, 0), negative);

    BulkRetryPolicy capBelowInitial = new BulkRetryPolicy(3, 1_000, 10);
    assertEquals(1_000, capBelowInitial.maxBackoffMillis());
    assertEquals(1_000, capBelowInitial.backoffMillis(3));
  }
}
