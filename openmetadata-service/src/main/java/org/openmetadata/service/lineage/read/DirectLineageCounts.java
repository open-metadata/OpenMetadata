package org.openmetadata.service.lineage.read;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NeighbourCount;

/**
 * Answers for many assets at once what each is joined to directly, for rankings and coverage
 * reports. A walk from each would ask the same of the database thousands of times.
 */
public final class DirectLineageCounts {
  /** Assets asked about in one query. */
  private static final int CHUNK = 1_000;

  /** How many assets lead to one, and how many it leads to. */
  public record Counts(int upstream, int downstream) {
    public static final Counts NONE = new Counts(0, 0);
  }

  /** Two assets an edge joins. */
  public record Joined(UUID fromId, UUID toId) {}

  private final LineageReads reads;

  public DirectLineageCounts(final LineageReads reads) {
    this.reads = reads;
  }

  /** The counts of these assets as the server sees them. One without lineage has none. */
  public Map<UUID, Counts> of(final Collection<UUID> assetIds) {
    final Map<UUID, Counts> counts = new HashMap<>();
    for (final List<LineageNode> chunk : nodesOf(assetIds)) {
      final List<Integer> keys = chunk.stream().map(LineageNode::nodeKey).toList();
      final Map<Integer, Integer> upstream = byNode(edges().countEntering(keys));
      final Map<Integer, Integer> downstream = byNode(edges().countLeaving(keys));
      chunk.forEach(
          node ->
              counts.put(
                  node.entityId(),
                  new Counts(
                      upstream.getOrDefault(node.nodeKey(), 0),
                      downstream.getOrDefault(node.nodeKey(), 0))));
    }
    return counts;
  }

  /** The counts of these assets, of neighbours the caller can see. */
  public Map<UUID, Counts> of(final Collection<UUID> assetIds, final WalkVisibility visibility) {
    final Map<UUID, Counts> counts = new HashMap<>();
    for (final List<LineageNode> chunk : nodesOf(assetIds)) {
      final Map<Integer, Integer> upstream =
          visibleNeighbours(chunk, LineageDirection.UPSTREAM, visibility);
      final Map<Integer, Integer> downstream =
          visibleNeighbours(chunk, LineageDirection.DOWNSTREAM, visibility);
      chunk.forEach(
          node ->
              counts.put(
                  node.entityId(),
                  new Counts(
                      upstream.getOrDefault(node.nodeKey(), 0),
                      downstream.getOrDefault(node.nodeKey(), 0))));
    }
    return counts;
  }

  /** The pairs among these assets that an edge joins. */
  public Set<Joined> among(final Collection<UUID> assetIds) {
    final Map<Integer, LineageNode> nodes =
        nodesOf(assetIds).stream()
            .flatMap(List::stream)
            .collect(toMap(LineageNode::nodeKey, identity()));
    return reads
        .edges()
        .expand(nodes.keySet(), LineageDirection.DOWNSTREAM, reads.budget().maxEdges())
        .stream()
        .filter(edge -> nodes.containsKey(edge.toKey()))
        .map(
            edge ->
                new Joined(
                    nodes.get(edge.fromKey()).entityId(), nodes.get(edge.toKey()).entityId()))
        .collect(toSet());
  }

  /**
   * Whether every edge into an asset says how it comes about: by SQL, a pipeline, a description or
   * column mappings. An asset nothing leads to is left out.
   */
  public Map<UUID, Boolean> explained(final Collection<UUID> assetIds) {
    final Map<UUID, Boolean> explained = new HashMap<>();
    for (final List<LineageNode> chunk : nodesOf(assetIds)) {
      final Map<Integer, UUID> ids =
          chunk.stream().collect(toMap(LineageNode::nodeKey, LineageNode::entityId));
      edges()
          .explained(List.copyOf(ids.keySet()))
          .forEach(node -> explained.put(ids.get(node.nodeKey()), node.explained() == 1));
    }
    return explained;
  }

  private Map<Integer, Integer> visibleNeighbours(
      final List<LineageNode> nodes,
      final LineageDirection direction,
      final WalkVisibility visibility) {
    final List<LineageEdge> leaving =
        reads
            .edges()
            .expand(
                nodes.stream().map(LineageNode::nodeKey).toList(),
                direction,
                reads.budget().maxEdges());
    final Set<Integer> visible =
        visibility
            .among(leaving.stream().map(edge -> edge.far(direction)).collect(toSet()))
            .visible()
            .keySet();
    final Map<Integer, Set<Integer>> neighbours =
        leaving.stream()
            .filter(edge -> visible.contains(edge.far(direction)))
            .collect(
                groupingBy(
                    edge -> edge.near(direction), mapping(edge -> edge.far(direction), toSet())));
    return neighbours.entrySet().stream()
        .collect(toMap(Map.Entry::getKey, node -> node.getValue().size()));
  }

  /** Without empty chunks: assets that never had lineage have no node, and a query needs one. */
  private static List<List<LineageNode>> nodesOf(final Collection<UUID> assetIds) {
    final List<String> ids = assetIds.stream().distinct().map(UUID::toString).toList();
    final List<List<LineageNode>> nodes = new ArrayList<>();
    for (int start = 0; start < ids.size(); start += CHUNK) {
      nodes.add(
          Entity.getCollectionDAO()
              .lineageNodeDAO()
              .readAssets(ids.subList(start, Math.min(start + CHUNK, ids.size()))));
    }
    nodes.removeIf(List::isEmpty);
    return nodes;
  }

  private static Map<Integer, Integer> byNode(final List<NeighbourCount> counts) {
    return counts.stream().collect(toMap(NeighbourCount::nodeKey, NeighbourCount::neighbours));
  }

  private static EdgeDAO edges() {
    return Entity.getCollectionDAO().lineageEdgeDAO();
  }
}
