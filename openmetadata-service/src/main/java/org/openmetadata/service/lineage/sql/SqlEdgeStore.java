package org.openmetadata.service.lineage.sql;

import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeDAO;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/** Reads edges between assets from the lineage tables. */
public final class SqlEdgeStore implements LineageEdgeStore {
  @Override
  public LineageStoreType type() {
    return LineageStoreType.SQL;
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> nodes, final LineageDirection direction, final int limit) {
    final List<LineageEdge> found = new ArrayList<>();
    for (final List<Integer> chunk : chunks(nodes)) {
      final int left = limit - found.size();
      if (left > 0) {
        found.addAll(hop(chunk, direction, left));
      }
    }
    return found;
  }

  private static List<LineageEdge> hop(
      final List<Integer> nodes, final LineageDirection direction, final int limit) {
    final EdgeDAO edges = Entity.getCollectionDAO().lineageEdgeDAO();
    return direction == LineageDirection.DOWNSTREAM
        ? edges.leaving(nodes, limit)
        : edges.entering(nodes, limit);
  }
}
