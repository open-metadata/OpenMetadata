package org.openmetadata.service.lineage.read;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageSource;

/** Which of several reasons for one edge a reader is shown. */
class MergedEdgeTest {
  private static final LineageEdge OLD_VIEW = fact(1, LineageSource.VIEW, 100, 200);
  private static final LineageEdge NEW_PIPELINE = fact(2, LineageSource.PIPELINE, 150, 300);
  private static final LineageEdge PERSON = fact(3, LineageSource.MANUAL, 50, 60);
  private static final LineageEdge BOT = fact(4, LineageSource.UNATTRIBUTED, 400, 900);

  @Test
  void whatAPersonDrew_comesFirstHoweverOldItIs() {
    assertEquals(PERSON, merged(OLD_VIEW, BOT, PERSON, NEW_PIPELINE).primary());
  }

  @Test
  void withoutAPerson_theConnectorSeenLastComesFirst() {
    assertEquals(NEW_PIPELINE, merged(BOT, OLD_VIEW, NEW_PIPELINE).primary());
  }

  @Test
  void theEdge_isAsOldAsItsFirstReason_andAsFreshAsItsLast() {
    final MergedEdge edge = merged(OLD_VIEW, NEW_PIPELINE);

    assertEquals(100, edge.createdAt());
    assertEquals(300, edge.updatedAt());
  }

  private static MergedEdge merged(final LineageEdge... facts) {
    return new MergedEdge(1, 2, List.of(facts));
  }

  private static LineageEdge fact(
      final long key, final LineageSource source, final long created, final long seen) {
    return new LineageEdge(key, 1, 2, 0, source.code(), created, seen);
  }
}
