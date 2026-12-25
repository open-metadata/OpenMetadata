package org.openmetadata.service.lineage.analysis;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.partitioningBy;
import static java.util.stream.Collectors.toMap;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.OverviewGroup;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.read.EdgeDetails;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.MergedEdge;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.JoinedPair;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageNodeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/**
 * How services, domains or data products depend on each other, as a lineage of its own: the walker
 * goes from group to group as it goes from asset to asset. The keys of its nodes are its own, and
 * say nothing about the keys of assets.
 *
 * <p>A counted edge stands for a number of edges between assets. One that someone drew between two
 * groups keeps what was said of it, and carries that number too if there is one.
 */
public final class GroupLineage implements LineageEdgeStore, LineageNodeStore, EdgeDetails {
  private static final int NO_PIPELINE = 0;

  private final CountedOverview overview;
  private final EdgeDetails stored;
  private final Map<Integer, LineageNode> nodes;
  private final Map<UUID, LineageNode> byEntity;
  private final Map<Integer, List<LineageEdge>> leaving;
  private final Map<Integer, List<LineageEdge>> entering;

  GroupLineage(final CountedOverview overview, final EdgeDetails stored) {
    this.overview = overview;
    this.stored = stored;
    this.nodes = nodesOf(overview.groups());
    this.byEntity = nodes.values().stream().collect(toMap(LineageNode::entityId, identity()));
    final List<LineageEdge> edges =
        edgesOf(overview).stream()
            .filter(edge -> nodes.containsKey(edge.fromKey()) && nodes.containsKey(edge.toKey()))
            .toList();
    this.leaving = edges.stream().collect(groupingBy(LineageEdge::fromKey));
    this.entering = edges.stream().collect(groupingBy(LineageEdge::toKey));
  }

  // Key 0 stands for an asset without lineage, so the first group has key 1.
  private static int keyOf(final int group) {
    return group + 1;
  }

  // The service of an asset can be gone while the asset is not. Nothing can be shown of it.
  private static Map<Integer, LineageNode> nodesOf(final List<OverviewGroup> groups) {
    return IntStream.range(0, groups.size())
        .filter(group -> groups.get(group).getEntity() != null)
        .mapToObj(group -> LineageNode.of(keyOf(group), groups.get(group).getEntity()))
        .collect(toMap(LineageNode::nodeKey, identity()));
  }

  private static List<LineageEdge> edgesOf(final CountedOverview overview) {
    final Map<GroupPair, LineageEdge> drawn = drawn(overview.drawn());
    final List<LineageEdge> edges = new ArrayList<>();
    for (final GroupPair pair : overview.pairs().keySet()) {
      final LineageEdge counted = counted(pair, -(edges.size() + 1L));
      edges.add(drawn.getOrDefault(pair, counted));
    }
    return edges;
  }

  /** It was there at any time asked for: the count left out the asset edges that were not. */
  private static LineageEdge counted(final GroupPair pair, final long edgeKey) {
    return new LineageEdge(
        edgeKey,
        keyOf(pair.from()),
        keyOf(pair.to()),
        NO_PIPELINE,
        LineageSource.UNATTRIBUTED.code(),
        0,
        Long.MAX_VALUE);
  }

  private static Map<GroupPair, LineageEdge> drawn(final Map<GroupPair, JoinedPair> pairs) {
    final Map<JoinedPair, MergedEdge> stored =
        EdgeDetailsReader.merge(
                pairs.isEmpty()
                    ? List.of()
                    : Entity.getCollectionDAO()
                        .lineageEdgeDAO()
                        .leaving(
                            pairs.values().stream().map(JoinedPair::fromKey).distinct().toList(),
                            Integer.MAX_VALUE))
            .stream()
            .collect(
                toMap(
                    edge -> new JoinedPair(edge.fromKey(), edge.toKey(), NO_PIPELINE), identity()));
    final Map<GroupPair, LineageEdge> drawn = new HashMap<>();
    pairs.forEach(
        (pair, joined) ->
            Optional.ofNullable(
                    stored.get(new JoinedPair(joined.fromKey(), joined.toKey(), NO_PIPELINE)))
                .ifPresent(edge -> drawn.put(pair, between(pair, edge.primary()))));
    return drawn;
  }

  private static LineageEdge between(final GroupPair pair, final LineageEdge edge) {
    return new LineageEdge(
        edge.edgeKey(),
        keyOf(pair.from()),
        keyOf(pair.to()),
        NO_PIPELINE,
        edge.source(),
        edge.createdAt(),
        edge.lastSeenAt());
  }

  @Override
  public LineageStoreType type() {
    return LineageStoreType.COUNTED;
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> nodeKeys, final LineageDirection direction, final int limit) {
    final Map<Integer, List<LineageEdge>> edges =
        direction == LineageDirection.DOWNSTREAM ? leaving : entering;
    return nodeKeys.stream()
        .flatMap(node -> edges.getOrDefault(node, List.of()).stream())
        .limit(limit)
        .toList();
  }

  @Override
  public Map<Integer, LineageNode> read(final Collection<Integer> nodeKeys) {
    return nodeKeys.stream()
        .distinct()
        .filter(nodes::containsKey)
        .collect(toMap(identity(), nodes::get));
  }

  @Override
  public Optional<LineageNode> find(final UUID assetId) {
    return Optional.ofNullable(byEntity.get(assetId));
  }

  @Override
  public List<Integer> keysOf(final Collection<UUID> assetIds) {
    return assetIds.stream()
        .filter(byEntity::containsKey)
        .map(group -> byEntity.get(group).nodeKey())
        .toList();
  }

  /** Every edge into these groups. */
  public List<MergedEdge> into(final Collection<UUID> groups) {
    return EdgeDetailsReader.merge(
        expand(keysOf(groups), LineageDirection.UPSTREAM, Integer.MAX_VALUE));
  }

  public Map<Integer, LineageNode> groups() {
    return nodes;
  }

  @Override
  public Map<MergedEdge, LineageDetails> read(
      final List<MergedEdge> edges,
      final Map<Integer, LineageNode> named,
      final boolean withColumns) {
    final Map<Boolean, List<MergedEdge>> isDrawn =
        edges.stream().collect(partitioningBy(edge -> edge.primary().edgeKey() > 0));
    final Map<MergedEdge, LineageDetails> details =
        new HashMap<>(stored.read(isDrawn.get(true), named, withColumns));
    isDrawn
        .get(false)
        .forEach(
            edge ->
                details.put(
                    edge, new LineageDetails().withSource(LineageDetails.Source.CHILD_ASSETS)));
    details.forEach((edge, detail) -> detail.setAssetEdges(assetEdges(edge)));
    return details;
  }

  private Integer assetEdges(final MergedEdge edge) {
    return overview.assetEdges().get(new GroupPair(edge.fromKey() - 1, edge.toKey() - 1));
  }

  @Override
  public long countMappings(final Collection<Long> edgeKeys) {
    return 0;
  }
}
