package org.openmetadata.service.lineage.sql;

import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.HistoryDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.HistoryDAO.EdgeChange;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewEdge;

/** Notes when an edge appears or goes, in the transaction that stores or deletes it. */
public final class EdgeHistory {
  /** Many connectors delete what they reported and report it again in the same run. */
  private static final long SAME_RUN_MS = TimeUnit.HOURS.toMillis(1);

  /** The edge was not stored before. One that was gone for a moment only was never away. */
  void appeared(final NewEdge edge, final long now) {
    final List<Long> gone = history().goneSince(edge, now - SAME_RUN_MS);
    if (gone.isEmpty()) {
      history().appeared(edge, now);
    } else {
      history().forget(gone);
    }
  }

  /** Call it before the edges are deleted. */
  void gone(final List<Long> edgeKeys, final long now) {
    history().gone(edgeKeys, now);
  }

  /** What changed after {@code time} on the edges that leave these assets, first change first. */
  public List<EdgeChange> since(
      final Collection<Integer> nodes, final LineageDirection direction, final long time) {
    final List<EdgeChange> changes = new ArrayList<>();
    for (final List<Integer> chunk : chunks(nodes)) {
      changes.addAll(
          direction == LineageDirection.DOWNSTREAM
              ? history().leavingSince(chunk, time)
              : history().enteringSince(chunk, time));
    }
    return changes;
  }

  public void deleteBefore(final long time, final int limit) {
    history().deleteBefore(time, limit);
  }

  private static HistoryDAO history() {
    return Entity.getCollectionDAO().lineageHistoryDAO();
  }
}
