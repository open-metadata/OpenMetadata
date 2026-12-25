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

/**
 * Reads column mappings as edges between columns, so the walk that follows assets follows columns
 * too. The ends of its edges are column keys; everything else is that of the edge between the
 * assets.
 */
public final class SqlColumnEdgeStore implements LineageEdgeStore {
  @Override
  public LineageStoreType type() {
    return LineageStoreType.SQL;
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> columns, final LineageDirection direction, final int limit) {
    final EdgeDAO edges = Entity.getCollectionDAO().lineageEdgeDAO();
    final List<LineageEdge> found = new ArrayList<>();
    for (final List<Integer> chunk : chunks(columns)) {
      final int left = limit - found.size();
      if (left > 0) {
        found.addAll(
            direction == LineageDirection.DOWNSTREAM
                ? edges.leavingColumns(chunk, left)
                : edges.enteringColumns(chunk, left));
      }
    }
    return found;
  }
}
