package org.openmetadata.service.lineage.read;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.service.lineage.read.DrawnGraph.seesAllBut;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageTruncation;

/** What a walk reaches, at which depth, and where it stops. */
class LineageWalkerTest {
  private static final WalkBudget AMPLE = new WalkBudget(1_000, 1_000, Duration.ofSeconds(1));

  @Test
  void anAssetReachedOverAShortAndALongWay_isAtItsShallowestDepth() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(2, 3), pair(3, 4), pair(1, 4));

    final Walk walk = walk(graph, down(1).build());

    assertEquals(Map.of(1, 0, 2, 1, 4, 1, 3, 2), walk.depths());
    assertEquals(4, walk.edges().size(), "the long way is still drawn");
  }

  @Test
  void aLoop_endsWhereItBegan() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(2, 3), pair(3, 1));

    final Walk walk = walk(graph, down(1).build());

    assertEquals(Map.of(1, 0, 2, 1, 3, 2), walk.depths());
    assertEquals(Optional.empty(), walk.truncation());
  }

  @Test
  void walkingUpstream_followsEdgesAgainstTheirDirection() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(2, 3), pair(3, 4));

    final Walk walk = walk(graph, down(3).direction(LineageDirection.UPSTREAM).maxDepth(1).build());

    assertEquals(Map.of(3, 0, 2, 1), walk.depths());
  }

  @Test
  void whatLiesBehindAHiddenAsset_isLeftOut_andTheAssetIsCounted() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(2, 3), pair(1, 4));

    final Walk walk = walk(graph, down(1).visibility(seesAllBut(2)).build());

    assertEquals(Map.of(1, 0, 4, 1), walk.depths());
    assertEquals(1, walk.hidden());
    assertEquals(List.of(DrawnGraph.edge(1, 4)), walk.edges());
  }

  @Test
  void aBoundary_isReachedAndNotLeft() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(2, 3));

    final Walk walk = walk(graph, down(1).boundary(node -> node.nodeKey() == 2).build());

    assertEquals(Map.of(1, 0, 2, 1), walk.depths());
  }

  @Test
  void ends_areTheAssetsNothingWasFoundBehind() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(1, 3), pair(3, 4));

    assertEquals(Set.of(2, 4), walk(graph, down(1).build()).ends());
  }

  @Test
  void aStartWithALaterDepth_countsFromThere() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(5, 6));

    final Walk walk = walk(graph, down(1).starts(Map.of(1, 0, 5, 1)).build());

    assertEquals(Map.of(1, 0, 2, 1, 5, 1, 6, 2), walk.depths());
  }

  @Test
  void aWalkWithNoStartAtItsRoot_waitsForTheLaterOnes() {
    final DrawnGraph graph = DrawnGraph.of(pair(5, 6));

    final Walk walk = walk(graph, down(5).starts(Map.of(5, 2)).build());

    assertEquals(Map.of(5, 2, 6, 3), walk.depths());
  }

  @Test
  void moreAssetsThanTheBudget_stopTheWalkAndSaySo() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(1, 3), pair(1, 4));
    final WalkBudget threeAssets = new WalkBudget(3, 1_000, Duration.ofSeconds(1));

    final Walk walk = walk(graph, down(1).budget(threeAssets).build());

    assertEquals(3, walk.depths().size());
    assertEquals(Optional.of(LineageTruncation.NODE_LIMIT), walk.truncation());
  }

  @Test
  void moreStartsThanTheBudget_areCutShortAndNotRefused() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(3, 4));
    final WalkBudget oneAsset = new WalkBudget(1, 1_000, Duration.ofSeconds(1));

    final Walk walk = walk(graph, down(1).starts(Map.of(1, 0, 3, 0)).budget(oneAsset).build());

    assertEquals(Optional.of(LineageTruncation.NODE_LIMIT), walk.truncation());
  }

  @Test
  void moreEdgesThanTheBudget_stopTheWalkAndSaySo() {
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(1, 3), pair(1, 4));
    final WalkBudget twoEdges = new WalkBudget(1_000, 2, Duration.ofSeconds(1));

    final Walk walk = walk(graph, down(1).budget(twoEdges).build());

    assertEquals(Optional.of(LineageTruncation.EDGE_LIMIT), walk.truncation());
  }

  @Test
  void moreTimeThanTheBudget_stopsTheWalkAndSaysSo() {
    final AtomicLong clock = new AtomicLong();
    final DrawnGraph graph = DrawnGraph.of(pair(1, 2), pair(2, 3));

    final Walk walk =
        new LineageWalker(
                graph,
                new LargeWalks(1).turn(false),
                () -> clock.addAndGet(Duration.ofMillis(600).toNanos()))
            .walk(down(1).build());

    assertEquals(Map.of(1, 0, 2, 1), walk.depths());
    assertEquals(Optional.of(LineageTruncation.TIME_LIMIT), walk.truncation());
  }

  @Test
  void aLargeWalk_givesWhatItHasWhenNoPlaceGetsFree() {
    final DrawnGraph graph = new DrawnGraph();
    for (int child = 2; child < 5_100; child++) {
      graph.join(1, child);
    }
    graph.join(2, 6_000);
    final LargeWalks onePlace = new LargeWalks(1);
    final WalkBudget budget = new WalkBudget(50_000, 50_000, Duration.ofMillis(1));
    onePlace.turn(false).take(Duration.ZERO);

    final Walk walk =
        new LineageWalker(graph, onePlace.turn(false), () -> 0)
            .walk(down(1).budget(budget).build());

    assertEquals(Optional.of(LineageTruncation.BUSY), walk.truncation());
    assertEquals(5_099, walk.depths().size());
  }

  private static Walk walk(final DrawnGraph graph, final WalkRequest request) {
    return new LineageWalker(graph, new LargeWalks(1).turn(false), () -> 0).walk(request);
  }

  private static WalkRequest.WalkRequestBuilder down(final int root) {
    return WalkRequest.from(List.of(root))
        .direction(LineageDirection.DOWNSTREAM)
        .visibility(seesAllBut())
        .budget(AMPLE);
  }

  private static int[] pair(final int from, final int to) {
    return new int[] {from, to};
  }
}
