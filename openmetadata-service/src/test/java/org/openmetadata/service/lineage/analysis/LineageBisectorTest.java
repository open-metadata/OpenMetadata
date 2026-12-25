package org.openmetadata.service.lineage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Which assets can still be the cause, and which to check next. */
class LineageBisectorTest {
  /** 1 to 2 to 3 and so on to 8, where the fault was seen. */
  private final LineageBisector chain =
      new LineageBisector(
          List.of(8, 7, 6, 5, 4, 3, 2, 1),
          Map.of(
              8,
              List.of(7),
              7,
              List.of(6),
              6,
              List.of(5),
              5,
              List.of(4),
              4,
              List.of(3),
              3,
              List.of(2),
              2,
              List.of(1)));

  @Test
  void theNextCheck_splitsWhatIsLeftInHalf() {
    final LineageBisector.Suspects suspects = chain.suspects(Set.of(8), Set.of());

    assertEquals(List.of(8, 7, 6, 5, 4, 3, 2, 1), suspects.assets());
    assertEquals(4, suspects.next());
  }

  @Test
  void aGoodAsset_clearsItselfAndWhatFeedsIt() {
    assertEquals(List.of(8, 7, 6, 5), chain.suspects(Set.of(8), Set.of(4)).assets());
  }

  @Test
  void aBadAsset_leavesItselfAndWhatFeedsIt() {
    assertEquals(List.of(4, 3, 2, 1), chain.suspects(Set.of(8, 4), Set.of()).assets());
  }

  @Test
  void theLastSuspect_isTheCause() {
    final LineageBisector.Suspects suspects = chain.suspects(Set.of(8, 5), Set.of(4));

    assertEquals(List.of(5), suspects.assets());
    assertNull(suspects.next(), "there is nothing left to check");
  }

  @Test
  void twoFaultsWithOneCause_leaveWhatFeedsBoth() {
    final LineageBisector fork =
        new LineageBisector(
            List.of(5, 4, 3, 2, 1),
            Map.of(5, List.of(3, 4), 4, List.of(2), 3, List.of(2), 2, List.of(1)));

    assertEquals(List.of(2, 1), fork.suspects(Set.of(5, 3, 4), Set.of()).assets());
  }
}
