package org.openmetadata.mcp.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The hits of one ranked page that a caller may see, and how far the cursor moves past them. A
 * vector index applies no access policy, so a tool drops the hits a caller may not see after the
 * search; the cursor still moves past them, or the next page would hand them back.
 */
public final class RankedHits {
  private RankedHits() {}

  /** A hit the caller may see, with its position among every hit the page ranked. */
  public record Kept(Map<String, Object> hit, int rank) {}

  /** The hits of {@code ranked} that {@code isVisible} keeps, in rank order. */
  public static List<Kept> keep(
      List<Map<String, Object>> ranked, Predicate<Map<String, Object>> isVisible) {
    List<Kept> kept = new ArrayList<>();
    for (int rank = 0; rank < ranked.size(); rank++) {
      if (isVisible.test(ranked.get(rank))) {
        kept.add(new Kept(ranked.get(rank), rank));
      }
    }
    return kept;
  }

  /**
   * Ranked hits this page used up: all of them, unless the response budget returned fewer visible
   * hits than there were - then the ones up to the last visible hit returned, the dropped hits
   * before it included.
   */
  public static int consumedThrough(int rankedCount, List<Kept> visible, int returned) {
    int consumed = rankedCount;
    if (returned < visible.size()) {
      consumed = returned == 0 ? 0 : visible.get(returned - 1).rank() + 1;
    }
    return consumed;
  }
}
