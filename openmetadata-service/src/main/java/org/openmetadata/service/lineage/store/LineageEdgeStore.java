package org.openmetadata.service.lineage.store;

import java.util.Collection;
import java.util.List;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;

/** Reads one hop of a lineage. One implementation for each place edges are read from. */
public interface LineageEdgeStore {
  LineageStoreType type();

  /**
   * The edges that leave these nodes in {@code direction}, at most {@code limit} and in no order. A
   * full answer of {@code limit} edges may have left some out.
   */
  List<LineageEdge> expand(Collection<Integer> nodes, LineageDirection direction, int limit);
}
