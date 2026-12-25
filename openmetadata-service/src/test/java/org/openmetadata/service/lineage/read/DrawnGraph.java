package org.openmetadata.service.lineage.read;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/** A small lineage in memory. It counts the hops that are read from it. */
public final class DrawnGraph implements LineageEdgeStore {
  private final List<LineageEdge> edges = new ArrayList<>();
  private int hopsRead;

  /** A graph with an edge from the first to the second of each pair. */
  public static DrawnGraph of(final int[]... pairs) {
    final DrawnGraph graph = new DrawnGraph();
    for (final int[] pair : pairs) {
      graph.join(pair[0], pair[1]);
    }
    return graph;
  }

  public void join(final int from, final int to) {
    edges.add(edge(from, to));
  }

  public void part(final int from, final int to) {
    edges.removeIf(edge -> edge.fromKey() == from && edge.toKey() == to);
  }

  public static LineageEdge edge(final int from, final int to) {
    return new LineageEdge(from * 100_000L + to, from, to, 0, LineageSource.VIEW.code(), 1, 1);
  }

  public int hopsRead() {
    return hopsRead;
  }

  public List<LineageEdge> edges() {
    return edges;
  }

  @Override
  public LineageStoreType type() {
    return LineageStoreType.SQL;
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> nodes, final LineageDirection direction, final int limit) {
    hopsRead++;
    return edges.stream()
        .filter(edge -> nodes.contains(edge.near(direction)))
        .limit(limit)
        .toList();
  }

  public static LineageNode node(final int key) {
    return LineageNode.of(
        key,
        new EntityReference()
            .withId(new UUID(0, key))
            .withType("table")
            .withFullyQualifiedName("service.database.schema.table" + key));
  }

  /** A caller who may see everything but {@code hidden}. */
  static WalkVisibility seesAllBut(final Integer... hidden) {
    return keys -> {
      final List<Integer> visible =
          keys.stream().filter(key -> !List.of(hidden).contains(key)).toList();
      return new WalkVisibility.Seen(
          visible.stream().collect(Collectors.toMap(Function.identity(), DrawnGraph::node)),
          keys.size() - visible.size());
    };
  }
}
