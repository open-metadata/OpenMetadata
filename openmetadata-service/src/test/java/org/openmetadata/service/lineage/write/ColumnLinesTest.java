package org.openmetadata.service.lineage.write;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.lineage.write.ColumnLines.Line;

/** What an edge says of its columns once its source reported some more of them. */
class ColumnLinesTest {
  private static final Line<String> A_TO_X = new Line<>("x", Set.of("a"), null);
  private static final Line<String> A_TO_X_UPPER = new Line<>("x", Set.of("a"), "upper");
  private static final Line<String> A_AND_B_TO_X = new Line<>("x", Set.of("a", "b"), null);
  private static final Line<String> B_TO_Y = new Line<>("y", Set.of("b"), null);

  @Test
  void columnsThatWereNotReportedAgain_stay() {
    assertEquals(List.of(A_TO_X, B_TO_Y), ColumnLines.join(List.of(A_TO_X), List.of(B_TO_Y)));
  }

  @Test
  void aFunction_isNotLostToAReportWithoutOne() {
    assertEquals(List.of(A_TO_X_UPPER), ColumnLines.join(List.of(A_TO_X_UPPER), List.of(A_TO_X)));
  }

  @Test
  void aLineWithoutAFunction_goesOnceAllOfItIsReportedWithOne() {
    final Line<String> bToX = new Line<>("x", Set.of("b"), "lower");

    assertEquals(
        List.of(A_TO_X_UPPER, bToX),
        ColumnLines.join(List.of(A_AND_B_TO_X), List.of(A_TO_X_UPPER, bToX)));
    assertEquals(
        List.of(A_AND_B_TO_X, A_TO_X_UPPER),
        ColumnLines.join(List.of(A_AND_B_TO_X), List.of(A_TO_X_UPPER)),
        "nothing says how b makes it");
  }
}
