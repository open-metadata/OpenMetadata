package org.openmetadata.service.lineage.metrics;

import java.util.Collection;
import java.util.List;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/** Times each hop another store reads, so that no store has to. */
public final class MeasuredEdgeStore implements LineageEdgeStore {
  private final LineageEdgeStore store;

  public MeasuredEdgeStore(final LineageEdgeStore store) {
    this.store = store;
  }

  @Override
  public LineageStoreType type() {
    return store.type();
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> nodes, final LineageDirection direction, final int limit) {
    return LineageMetrics.timeHop(type(), () -> store.expand(nodes, direction, limit));
  }
}
