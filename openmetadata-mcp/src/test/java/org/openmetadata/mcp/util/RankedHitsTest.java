package org.openmetadata.mcp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RankedHitsTest {

  @Test
  void keepsTheVisibleHitsWithTheirRank() {
    List<Map<String, Object>> ranked =
        List.of(Map.of("name", "a"), Map.of("name", "hidden"), Map.of("name", "b"));

    List<RankedHits.Kept> kept = RankedHits.keep(ranked, hit -> !"hidden".equals(hit.get("name")));

    assertEquals(List.of(0, 2), kept.stream().map(RankedHits.Kept::rank).toList());
    assertEquals(Map.of("name", "b"), kept.get(1).hit());
  }

  /**
   * When the response budget returns fewer visible hits than there were, the next page must start
   * right after the last one returned: dropped hits before it are behind the cursor, those after it
   * are not.
   */
  @Test
  void aBudgetCutResumesRightAfterTheLastVisibleHitReturned() {
    List<RankedHits.Kept> visible =
        List.of(
            new RankedHits.Kept(Map.of(), 0),
            new RankedHits.Kept(Map.of(), 2),
            new RankedHits.Kept(Map.of(), 3));

    assertEquals(3, RankedHits.consumedThrough(5, visible, 2));
    assertEquals(5, RankedHits.consumedThrough(5, visible, 3));
    assertEquals(0, RankedHits.consumedThrough(5, visible, 0));
    assertEquals(5, RankedHits.consumedThrough(5, List.of(), 0));
  }
}
