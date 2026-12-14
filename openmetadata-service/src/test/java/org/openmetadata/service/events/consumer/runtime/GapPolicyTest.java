package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.runtime.port.ScanPage.ScannedRow;

class GapPolicyTest {
  private static final Duration WAIT = Duration.ofSeconds(30);
  private final GapPolicy gaps = new GapPolicy(WAIT);

  @Test
  void contiguousRowsAreAdmitted() {
    assertEquals(List.of(11L, 12L, 13L), offsets(gaps.admit(10, rows(11, 12, 13), 0)));
  }

  @Test
  void theScanStopsAtAGap() {
    GapPolicy.Admitted admitted = gaps.admit(10, rows(11, 12, 14), 0);
    assertEquals(List.of(11L, 12L), offsets(admitted));
    assertFalse(admitted.steppedOver(), "stepped over a gap that just opened");
  }

  @Test
  void aGapIsWaitedAtUntilTheWaitIsOver() {
    gaps.admit(12, rows(14), 0);
    assertEquals(List.of(), offsets(gaps.admit(12, rows(14), WAIT.toNanos() - 1)));
  }

  @Test
  void aGapOpenLongerThanTheWaitIsSteppedOver() {
    gaps.admit(12, rows(14), 0);
    GapPolicy.Admitted admitted = gaps.admit(12, rows(14, 15), WAIT.toNanos());
    assertEquals(List.of(14L, 15L), offsets(admitted));
    assertTrue(admitted.steppedOver(), "the gap was not reported as stepped over");
  }

  @Test
  void aGapThatFillsIsReadInOrder() {
    gaps.admit(12, rows(14), 0);
    assertEquals(List.of(13L, 14L, 15L), offsets(gaps.admit(12, rows(13, 14, 15), 1)));
  }

  private static List<ScannedRow> rows(long... offsets) {
    return Arrays.stream(offsets).mapToObj(o -> new ScannedRow(o, "table", 0, 1)).toList();
  }

  private static List<Long> offsets(GapPolicy.Admitted admitted) {
    return admitted.rows().stream().map(ScannedRow::offset).toList();
  }
}
