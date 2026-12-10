package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageSceneEdge;

class LineageSceneEdgesTest {
  private static final String WIDE_VIEW = "db.wide_view";
  private static final String FOCUS = "db.focus";
  private static final String NEIGHBOUR = "db.neighbour";

  @Test
  void fieldSceneCapsTotalFieldEdges() {
    List<LineageSceneEdge> edges = columnEdges(WIDE_VIEW, FOCUS, 500);

    assertEquals(120, LineageSceneEdges.limitFieldEdges(edges, 200).size());
    assertEquals(50, LineageSceneEdges.limitFieldEdges(edges, 50).size());
  }

  @Test
  void wideAssetPairDoesNotCrowdOutNeighbours() {
    List<LineageSceneEdge> neighbourEdges = columnEdges(FOCUS, NEIGHBOUR, 5);
    List<LineageSceneEdge> edges =
        Stream.concat(columnEdges(WIDE_VIEW, FOCUS, 150).stream(), neighbourEdges.stream())
            .toList();

    List<LineageSceneEdge> visible = LineageSceneEdges.limitFieldEdges(edges, 200);

    assertEquals(120, visible.size());
    assertTrue(visible.containsAll(neighbourEdges));
  }

  private static List<LineageSceneEdge> columnEdges(String fromNode, String toNode, int count) {
    return IntStream.range(0, count)
        .mapToObj(
            index ->
                new LineageSceneEdge()
                    .withId(fromNode + "->" + toNode + index)
                    .withFrom(fromNode + "::field::" + fromNode + ".c" + index)
                    .withTo(toNode + "::field::" + toNode + ".c" + index)
                    .withBand(LineageBand.FIELD))
        .toList();
  }
}
