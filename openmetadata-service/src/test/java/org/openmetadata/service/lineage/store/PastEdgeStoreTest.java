package org.openmetadata.service.lineage.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.read.DrawnGraph;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.HistoryDAO.EdgeChange;

/** Which edges there were at an earlier time. Every edge drawn here was created before it. */
class PastEdgeStoreTest {
  private static final long THEN = 1_000;

  @Test
  void anEdgeThatDidNotChange_wasThere() {
    assertEquals(Set.of(2), before(DrawnGraph.of(new int[] {1, 2})));
  }

  @Test
  void anEdgeThatAppearedSince_wasNotThere() {
    assertEquals(Set.of(), before(DrawnGraph.of(new int[] {1, 2}), appeared(1, 2)));
  }

  @Test
  void anEdgeThatWentSince_wasThere() {
    assertEquals(Set.of(2), before(new DrawnGraph(), went(1, 2)));
  }

  @Test
  void ofSeveralChanges_theFirstSaysHowItWas() {
    assertEquals(
        Set.of(2), before(DrawnGraph.of(new int[] {1, 2}), went(1, 2), appeared(1, 2)), "it went");
    assertEquals(Set.of(), before(new DrawnGraph(), appeared(1, 2), went(1, 2)), "it appeared");
  }

  private static Set<Integer> before(final DrawnGraph now, final EdgeChange... changes) {
    return new PastEdgeStore(now, (nodes, direction, time) -> List.of(changes), THEN)
        .expand(List.of(1), LineageDirection.DOWNSTREAM, 100).stream()
            .map(edge -> edge.toKey())
            .collect(Collectors.toSet());
  }

  private static EdgeChange appeared(final int from, final int to) {
    return new EdgeChange(1, from, to, 0, LineageSource.VIEW.code(), true);
  }

  private static EdgeChange went(final int from, final int to) {
    return new EdgeChange(2, from, to, 0, LineageSource.VIEW.code(), false);
  }
}
