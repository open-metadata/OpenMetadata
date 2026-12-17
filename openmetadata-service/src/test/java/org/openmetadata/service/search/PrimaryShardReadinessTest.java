package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PrimaryShardReadinessTest {

  private static final Duration WAIT = Duration.ofSeconds(30);

  @Test
  void onlyADefiniteAnswerStopsTheReindex() {
    assertEquals(
        Optional.of("index health was red after 30 s"),
        PrimaryShardReadiness.notReadyReason(false, true, "red", WAIT));
    assertTrue(PrimaryShardReadiness.notReadyReason(true, false, "yellow", WAIT).isPresent());
    assertEquals(
        Optional.empty(), PrimaryShardReadiness.notReadyReason(false, false, "yellow", WAIT));
  }

  /** Health needs the cluster-level monitor privilege, which some deployments do not grant. */
  @Test
  void aClusterThatWillNotAnswerDoesNotStopTheReindex() {
    assertEquals(
        Optional.empty(),
        PrimaryShardReadiness.unanswered("t_rebuild_1", new IOException("403 security_exception")));
  }
}
