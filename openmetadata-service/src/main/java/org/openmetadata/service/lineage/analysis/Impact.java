package org.openmetadata.service.lineage.analysis;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * Everything a change gets to. {@code reached} leaves out the changed assets themselves. {@code
 * edges} are those the change travels along, between assets; {@code columnEdges} are the column
 * mappings it travels along, between columns. {@code unmapped} counts the followed edges that record
 * no columns.
 */
public record Impact(
    Map<Integer, ReachedAsset> reached,
    Map<Integer, LineageNode> nodes,
    List<LineageEdge> edges,
    List<LineageEdge> columnEdges,
    int unmapped,
    int hidden,
    Optional<LineageTruncation> truncation) {
  static final Impact NONE =
      new Impact(Map.of(), Map.of(), List.of(), List.of(), 0, 0, Optional.empty());

  static Impact along(final List<LineageEdge> edges) {
    return new Impact(Map.of(), Map.of(), edges, List.of(), 0, 0, Optional.empty());
  }

  Impact and(final Impact other) {
    final Map<Integer, ReachedAsset> all = new HashMap<>(reached);
    other.reached.forEach((node, asset) -> all.merge(node, asset, ReachedAsset::and));
    final Map<Integer, LineageNode> named = new HashMap<>(nodes);
    named.putAll(other.nodes);
    return new Impact(
        all,
        named,
        joined(edges, other.edges),
        joined(columnEdges, other.columnEdges),
        unmapped + other.unmapped,
        hidden + other.hidden,
        truncation.or(other::truncation));
  }

  /** The same, known to be incomplete. */
  Impact cutBy(final LineageTruncation limit) {
    return new Impact(
        reached,
        nodes,
        edges,
        columnEdges,
        unmapped,
        hidden,
        truncation.or(() -> Optional.of(limit)));
  }

  /** Only these of the reached assets. The edges stay: they say how the assets are reached. */
  public Impact only(final Collection<Integer> kept) {
    final Map<Integer, ReachedAsset> left = new HashMap<>(reached);
    left.keySet().retainAll(kept instanceof Set<Integer> ? kept : new HashSet<>(kept));
    return new Impact(left, nodes, edges, columnEdges, unmapped, hidden, truncation);
  }

  // One edge can lead to an asset both for certain and possibly.
  private static List<LineageEdge> joined(
      final List<LineageEdge> first, final List<LineageEdge> second) {
    final Set<LineageEdge> all = new LinkedHashSet<>(first);
    all.addAll(second);
    return List.copyOf(all);
  }
}
