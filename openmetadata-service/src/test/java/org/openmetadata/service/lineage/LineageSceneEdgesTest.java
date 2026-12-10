package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageSceneEdge;

class LineageSceneEdgesTest {
  @Test
  void fieldSceneCapsTotalFieldEdges() {
    List<LineageSceneEdge> edges =
        IntStream.range(0, 500)
            .mapToObj(
                index ->
                    new LineageSceneEdge()
                        .withId("edge" + index)
                        .withFrom("db.src::field::db.src.c" + index)
                        .withTo("db.view::field::db.view.c" + index)
                        .withBand(LineageBand.FIELD))
            .toList();

    assertEquals(120, LineageSceneEdges.limitFieldEdges(edges, 200).size());
    assertEquals(50, LineageSceneEdges.limitFieldEdges(edges, 50).size());
  }
}
