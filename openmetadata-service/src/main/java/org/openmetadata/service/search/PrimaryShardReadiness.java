package org.openmetadata.service.search;

import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * How both search engines' answer to "are this index's primary shards allocated?" becomes a
 * reason to stop. Only a definite answer stops a reindex: the wait timed out, or the index is red.
 * A cluster that will not answer (no {@code monitor} privilege on {@code _cluster/health}, a managed
 * endpoint) is not a reason to refuse a run that worked before the check existed.
 * ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes
 */
@Slf4j
public final class PrimaryShardReadiness {
  private PrimaryShardReadiness() {}

  /** Why the primaries are not allocated, from the cluster's answer; empty when they are. */
  public static Optional<String> notReadyReason(
      boolean timedOut, boolean red, String status, Duration timeout) {
    return timedOut || red
        ? Optional.of(String.format("index health was %s after %d s", status, timeout.toSeconds()))
        : Optional.empty();
  }

  /** The cluster did not answer; the run goes on without the readiness check. */
  public static Optional<String> unanswered(String indexName, Exception failure) {
    LOG.warn(
        "Could not read the health of index {}; going on without waiting for its primary shards: {}",
        indexName,
        failure.getMessage());
    return Optional.empty();
  }
}
