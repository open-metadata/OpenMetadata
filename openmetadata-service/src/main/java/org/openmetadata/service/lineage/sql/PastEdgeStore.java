package org.openmetadata.service.lineage.sql;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.HistoryDAO.EdgeChange;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/**
 * The edges as they were at an earlier time. The first change after that time says how an edge was
 * at it: one that then appeared was not there, and one that then went was. An edge that did not
 * change since is as it is now.
 */
public final class PastEdgeStore implements LineageEdgeStore {
  /** Reads the changes to the edges that leave some assets, first change first. */
  @FunctionalInterface
  public interface Changes {
    List<EdgeChange> since(Collection<Integer> nodes, LineageDirection direction, long time);
  }

  private record Fact(int fromKey, int toKey, int viaKey, int source) {
    static Fact of(final LineageEdge edge) {
      return new Fact(edge.fromKey(), edge.toKey(), edge.viaKey(), edge.source());
    }

    static Fact of(final EdgeChange change) {
      return new Fact(change.fromKey(), change.toKey(), change.viaKey(), change.source());
    }
  }

  private final LineageEdgeStore now;
  private final Changes changes;
  private final long time;

  public PastEdgeStore(final LineageEdgeStore now, final Changes changes, final long time) {
    this.now = now;
    this.changes = changes;
    this.time = time;
  }

  @Override
  public LineageStoreType type() {
    return now.type();
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> nodes, final LineageDirection direction, final int limit) {
    final Map<Fact, EdgeChange> first = new LinkedHashMap<>();
    changes
        .since(nodes, direction, time)
        .forEach(change -> first.putIfAbsent(Fact.of(change), change));
    final Stream<LineageEdge> stayed =
        now.expand(nodes, direction, limit).stream()
            .filter(edge -> !first.containsKey(Fact.of(edge)))
            .filter(edge -> edge.createdAt() <= time);
    final Stream<LineageEdge> went =
        first.values().stream().filter(change -> !change.added()).map(this::edge);
    return Stream.concat(stayed, went).limit(limit).toList();
  }

  // It has no row any more, so no key either. The number of its change stands in for one.
  private LineageEdge edge(final EdgeChange change) {
    return new LineageEdge(
        -change.historyId(),
        change.fromKey(),
        change.toKey(),
        change.viaKey(),
        change.source(),
        time,
        time);
  }
}
