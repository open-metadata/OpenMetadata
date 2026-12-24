package org.openmetadata.service.lineage.analysis;

import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.JoinedPair;

/** Goes through every asset and every edge once, and counts how their groups depend on each other. */
final class OverviewCounter {
  private static final int ROWS_PER_PAGE = 20_000;

  private final OverviewBy by;
  private final OverviewGrouping grouping;
  private final NodeGrouper grouper;
  private final BitSet groupsThemselves = new BitSet();
  private final Map<GroupPair, Integer> assetEdges = new HashMap<>();
  private final Map<GroupPair, JoinedPair> drawn = new HashMap<>();

  OverviewCounter(final OverviewBy by, final OverviewGrouping grouping, final NodeGrouper grouper) {
    this.by = by;
    this.grouping = grouping;
    this.grouper = grouper;
  }

  /** {@code pairsAfter} pages through the edges to count, a page after the pair it is given. */
  static CountedOverview count(
      final OverviewBy by, final Function<JoinedPair, List<JoinedPair>> pairsAfter) {
    final OverviewGrouping grouping = new OverviewGrouping();
    return new OverviewCounter(by, grouping, NodeGrouper.by(by, grouping))
        .count(OverviewCounter::nodesAfter, pairsAfter);
  }

  CountedOverview count(
      final IntFunction<List<LineageNode>> nodesAfter,
      final Function<JoinedPair, List<JoinedPair>> pairsAfter) {
    goThroughAssets(nodesAfter);
    goThroughEdges(pairsAfter);
    return new CountedOverview(
        by, grouping.groups(), assetEdges, drawn, System.currentTimeMillis());
  }

  private void goThroughAssets(final IntFunction<List<LineageNode>> nodesAfter) {
    List<LineageNode> page = nodesAfter.apply(0);
    while (!page.isEmpty()) {
      page.stream().filter(node -> !node.deleted()).forEach(this::group);
      page = nodesAfter.apply(page.getLast().nodeKey());
    }
  }

  private void group(final LineageNode node) {
    if (grouper.isGroup(node.entityType())) {
      groupsThemselves.set(node.nodeKey());
      grouping.putGroup(node.nodeKey(), grouper.groupsOf(node));
    } else {
      grouping.put(node.nodeKey(), grouper.groupsOf(node));
    }
  }

  private static List<LineageNode> nodesAfter(final int nodeKey) {
    return Entity.getCollectionDAO().lineageNodeDAO().after(nodeKey, ROWS_PER_PAGE);
  }

  static List<JoinedPair> allPairsAfter(final JoinedPair last) {
    return Entity.getCollectionDAO().lineageEdgeDAO().pairsAfter(last, ROWS_PER_PAGE);
  }

  static List<JoinedPair> pairsSeenAfter(
      final JoinedPair last, final long seenFrom, final long seenTo) {
    return Entity.getCollectionDAO()
        .lineageEdgeDAO()
        .pairsSeenAfter(last, seenFrom, seenTo, ROWS_PER_PAGE);
  }

  // The rows of one pair of assets, a row for each pipeline, follow each other.
  private void goThroughEdges(final Function<JoinedPair, List<JoinedPair>> pairsAfter) {
    final Routes routes = new Routes(new HashSet<>(), new HashSet<>());
    JoinedPair last = JoinedPair.FIRST;
    List<JoinedPair> page = pairsAfter.apply(last);
    while (!page.isEmpty()) {
      for (final JoinedPair pair : page) {
        if (!pair.joinsTheSameAs(last)) {
          add(routes);
        }
        follow(pair, routes);
        last = pair;
      }
      page = pairsAfter.apply(last);
    }
    add(routes);
  }

  /**
   * The groups that one pair of assets joins. Through a pipeline that is the group of the first with
   * the group of the pipeline, and that with the group of the second.
   */
  private record Routes(Set<GroupPair> direct, Set<GroupPair> throughPipelines) {
    /** Data that flows through a pipeline is not also drawn as if it did not. */
    Set<GroupPair> taken() {
      return throughPipelines.isEmpty() ? direct : throughPipelines;
    }

    void clear() {
      direct.clear();
      throughPipelines.clear();
    }
  }

  /** A pair of assets counts once for each pair of groups it joins, however many edges it has. */
  private void add(final Routes routes) {
    routes.taken().forEach(pair -> assetEdges.merge(pair, 1, Integer::sum));
    routes.clear();
  }

  private void follow(final JoinedPair pair, final Routes routes) {
    final int[] from = grouping.of(pair.fromKey());
    final int[] to = grouping.of(pair.toKey());
    final int[] pipeline =
        by == OverviewBy.SERVICE ? grouping.of(pair.viaKey()) : OverviewGrouping.NO_GROUP;
    if (groupsThemselves.get(pair.fromKey()) && groupsThemselves.get(pair.toKey())) {
      GroupPair.between(from, to).forEach(groups -> drawn.put(groups, pair));
    } else if (pipeline.length == 0 || from.length == 0 || to.length == 0) {
      routes.direct().addAll(GroupPair.between(from, to));
    } else {
      routes.throughPipelines().addAll(GroupPair.between(from, pipeline));
      routes.throughPipelines().addAll(GroupPair.between(pipeline, to));
    }
  }
}
