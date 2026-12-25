package org.openmetadata.service.migration.utils.v220.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class LineageRowsTest {
  private static final long MEGABYTE = 1L << 20;

  @Test
  void smallRowsShareOnePage() {
    assertEquals(List.of(500), LineageRows.pageLengths(Collections.nCopies(500, 2_000L)));
  }

  @Test
  void aPageEndsBeforeTheRowThatWouldMakeItTooLarge() {
    assertEquals(
        List.of(2, 3),
        LineageRows.pageLengths(
            List.of(3 * MEGABYTE, 5 * MEGABYTE, MEGABYTE, 6 * MEGABYTE, MEGABYTE)));
  }

  @Test
  void aRowLargerThanAPageIsReadAlone() {
    assertEquals(List.of(1, 1, 1), LineageRows.pageLengths(List.of(10L, 90 * MEGABYTE, 10L)));
  }

  @Test
  void noRowsMakeNoPage() {
    assertEquals(List.of(), LineageRows.pageLengths(List.of()));
  }
}
