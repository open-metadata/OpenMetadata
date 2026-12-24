package org.openmetadata.service.lineage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.read.DrawnGraph;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;

/** The ways to an asset, and in which order they come. */
class PathFinderTest {
  @Test
  void theShortestWay_comesFirst() {
    final PathFinder.Paths paths =
        finder(DrawnGraph.of(pair(1, 2), pair(2, 4), pair(1, 3), pair(3, 5), pair(5, 4)), 1)
            .to(4, 5);

    assertEquals(List.of(List.of("1-2", "2-4"), List.of("1-3", "3-5", "5-4")), shown(paths));
    assertFalse(paths.more(), "there are only two");
  }

  @Test
  void aLoopOnTheWay_isNotGoneRound() {
    final PathFinder.Paths paths =
        finder(DrawnGraph.of(pair(1, 2), pair(2, 3), pair(3, 2), pair(3, 4)), 1).to(4, 5);

    assertEquals(List.of(List.of("1-2", "2-3", "3-4")), shown(paths));
  }

  @Test
  void moreWaysThanWereAskedFor_areSaidToExist() {
    final PathFinder.Paths paths =
        finder(DrawnGraph.of(pair(1, 2), pair(2, 4), pair(1, 3), pair(3, 4)), 1).to(4, 1);

    assertEquals(1, paths.found().size());
    assertTrue(paths.more(), "the way over 3 was left out");
  }

  @Test
  void aGraphWithBillionsOfWays_isAnsweredWithoutListingThem() {
    final DrawnGraph ladder = new DrawnGraph();
    for (int rung = 1; rung < 121; rung += 3) {
      ladder.join(rung, rung + 1);
      ladder.join(rung, rung + 2);
      ladder.join(rung + 1, rung + 3);
      ladder.join(rung + 2, rung + 3);
    }

    final PathFinder.Paths paths = finder(ladder, 1).to(121, 3);

    assertEquals(List.of(80, 80, 80), paths.found().stream().map(List::size).toList());
    assertTrue(paths.more(), "there are 2 to the power of 40");
  }

  @Test
  void anAssetThatIsNotReached_hasNoWays() {
    assertEquals(List.of(), finder(DrawnGraph.of(pair(1, 2)), 1).to(9, 5).found());
  }

  private static PathFinder finder(final DrawnGraph graph, final int start) {
    final List<LineageEdge> edges = graph.edges();
    return new PathFinder(
        EdgeDetailsReader.merge(edges), Set.of(start), LineageDirection.DOWNSTREAM);
  }

  private static List<List<String>> shown(final PathFinder.Paths paths) {
    return paths.found().stream()
        .map(path -> path.stream().map(edge -> edge.fromKey() + "-" + edge.toKey()).toList())
        .toList();
  }

  private static int[] pair(final int from, final int to) {
    return new int[] {from, to};
  }
}
