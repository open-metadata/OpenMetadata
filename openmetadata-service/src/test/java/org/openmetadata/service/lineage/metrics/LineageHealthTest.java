package org.openmetadata.service.lineage.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.config.LineageConfiguration;

/** When each lineage flag is raised, and when it clears. */
class LineageHealthTest {
  private static final Duration FAST = Duration.ofMillis(10);

  private final AtomicLong now = new AtomicLong(Duration.ofDays(20_000).toMillis());
  private final LineageHealth health = new LineageHealth(new LineageConfiguration(), now::get);

  @Test
  void failingReads_areFlagged_untilFiveMinutesPassWithoutThem() {
    reads(98, false, FAST);
    reads(2, true, FAST);

    assertEquals(List.of(LineageFlag.READS_FAILING), health.raised());
    assertEquals(2, LineageFlag.READS_FAILING.levelIn(health));

    pass(Duration.ofMinutes(5));

    assertEquals(List.of(), health.raised());
  }

  @Test
  void oneFailureInAHundredReads_isNotFlagged() {
    reads(99, false, FAST);
    reads(1, true, FAST);

    assertEquals(List.of(), health.raised());
  }

  @Test
  void aFewRequests_areNeverFlagged() {
    reads(19, true, Duration.ofSeconds(9));

    assertEquals(List.of(), health.raised());
  }

  @Test
  void slowReads_areFlaggedOnceMoreThanOneInTwentyIsSlow() {
    reads(95, false, FAST);
    reads(5, false, Duration.ofMillis(501));
    assertEquals(List.of(), health.raised());

    reads(1, false, Duration.ofMillis(501));
    assertEquals(List.of(LineageFlag.READS_SLOW), health.raised());
    assertEquals(1, LineageFlag.READS_SLOW.levelIn(health));
  }

  @Test
  void writes_areJudgedApartFromReads_byTheirOwnLimit() {
    for (int i = 0; i < 20; i++) {
      health.recordWrite(true, Duration.ofMillis(2_001), 1);
    }

    assertEquals(List.of(LineageFlag.WRITES_FAILING, LineageFlag.WRITES_SLOW), health.raised());
  }

  @Test
  void aLargeBatch_isSlowOnlyWhenItsEdgesAre() {
    for (int i = 0; i < 20; i++) {
      health.recordWrite(false, Duration.ofSeconds(10), 200);
    }
    assertEquals(List.of(), health.raised());

    for (int i = 0; i < 20; i++) {
      health.recordWrite(false, Duration.ofSeconds(10), 2);
    }
    assertEquals(List.of(LineageFlag.WRITES_SLOW), health.raised());
  }

  @Test
  void requestsSpreadOverMinutes_countTogether() {
    for (int minute = 0; minute < 5; minute++) {
      reads(4, true, FAST);
      pass(minute < 4 ? Duration.ofMinutes(1) : Duration.ZERO);
    }

    assertEquals(List.of(LineageFlag.READS_FAILING), health.raised());
  }

  @Test
  void answersCutShort_areFlaggedOnceMoreThanOneInTwentyIs() {
    for (int i = 0; i < 95; i++) {
      health.recordWalk(false);
    }
    for (int i = 0; i < 6; i++) {
      health.recordWalk(true);
    }

    assertEquals(List.of(LineageFlag.ANSWERS_CUT_SHORT), health.raised());
  }

  @Test
  void aCacheThatWasWrong_isAWarning_andCriticalTheSecondTimeInADay() {
    health.recordMismatch();
    assertEquals(1, LineageFlag.CACHE_MISSED_A_CHANGE.levelIn(health));

    pass(Duration.ofHours(20));
    health.recordMismatch();
    assertEquals(2, LineageFlag.CACHE_MISSED_A_CHANGE.levelIn(health));

    pass(Duration.ofHours(24));
    assertEquals(0, LineageFlag.CACHE_MISSED_A_CHANGE.levelIn(health));
  }

  @Test
  void aCacheThatMissesMostLookups_isTooSmallOnlyWhenItIsFull() {
    health.recordLookups(4_000, 6_001, false);
    assertEquals(List.of(), health.raised(), "it still has room");

    health.recordLookups(0, 1, true);
    assertEquals(List.of(LineageFlag.CACHE_TOO_SMALL), health.raised());
  }

  @Test
  void refusedEdges_areCountedForEachSource() {
    for (int i = 0; i < 100; i++) {
      health.recordReported(LineageDetails.Source.VIEW_LINEAGE, false);
      health.recordReported(LineageDetails.Source.DBT_LINEAGE, i < 11);
    }

    assertEquals(List.of(LineageFlag.EDGES_REJECTED), health.raised());
  }

  @Test
  void aSourceThatRemovesMoreThanItReports_isFlagged() {
    for (int i = 0; i < 100; i++) {
      health.recordReported(LineageDetails.Source.VIEW_LINEAGE, false);
      health.recordRemoved(LineageDetails.Source.VIEW_LINEAGE);
    }
    assertEquals(List.of(), health.raised(), "it reported as much as it removed");

    health.recordRemoved(LineageDetails.Source.VIEW_LINEAGE);
    assertEquals(List.of(LineageFlag.LARGE_REMOVAL), health.raised());
  }

  @Test
  void copiesThatFailForMinutes_areFlagged_andOneThatFailedOnceIsNot() {
    health.recordFailedCopy();
    assertEquals(List.of(), health.raised(), "it is made again");

    pass(Duration.ofMinutes(6));
    health.recordFailedCopy();
    assertEquals(List.of(LineageFlag.COPIES_FAILING), health.raised());
  }

  private void reads(final int count, final boolean failed, final Duration took) {
    for (int i = 0; i < count; i++) {
      health.recordRead(failed, took);
    }
  }

  private void pass(final Duration time) {
    now.addAndGet(time.toMillis());
  }
}
