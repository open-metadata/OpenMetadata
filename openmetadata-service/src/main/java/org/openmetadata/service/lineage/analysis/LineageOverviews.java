package org.openmetadata.service.lineage.analysis;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.api.lineage.LineageOverview;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.OverviewEdge;
import org.openmetadata.schema.api.lineage.OverviewGroup;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.JoinedPair;

/**
 * Counts how groups of assets depend on each other by going through every edge once. Nothing is
 * stored, so nothing can drift from the edges it is counted from
 * (ADR:2026-12-24-lineage-overviews-are-counted-when-opened).
 */
public final class LineageOverviews {
  private static final int ROWS_PER_PAGE = 20_000;

  /** An overview that is counted faster than this is counted every time, so it is always current. */
  private static final Duration FAST = Duration.ofSeconds(1);

  private static final Duration REUSED_FOR = Duration.ofMinutes(5);

  private static final Cache<OverviewBy, LineageOverview> SLOW =
      Caffeine.newBuilder()
          .maximumSize(OverviewBy.values().length)
          .expireAfterWrite(REUSED_FOR)
          .build();

  private LineageOverviews() {}

  /** {@code refresh} counts again even what takes long. */
  public static LineageOverview by(final OverviewBy by, final boolean refresh) {
    LineageOverview overview = refresh ? null : SLOW.getIfPresent(by);
    if (overview == null) {
      final long started = System.nanoTime();
      overview = count(by);
      if (System.nanoTime() - started > FAST.toNanos()) {
        SLOW.put(by, overview);
      } else {
        SLOW.invalidate(by);
      }
    }
    return overview;
  }

  private static LineageOverview count(final OverviewBy by) {
    final OverviewGrouping grouping = new OverviewGrouping();
    final NodeGrouper grouper = NodeGrouper.by(by, grouping);
    int last = 0;
    List<LineageNode> page = nodesAfter(last);
    while (!page.isEmpty()) {
      page.stream()
          .filter(node -> !node.deleted())
          .forEach(node -> grouping.put(node.nodeKey(), grouper.groupsOf(node)));
      last = page.getLast().nodeKey();
      page = nodesAfter(last);
    }
    return new LineageOverview()
        .withBy(by)
        .withCountedAt(System.currentTimeMillis())
        .withGroups(grouping.groups().stream().filter(group -> group.getAssets() > 0).toList())
        .withEdges(edges(grouping));
  }

  private static List<LineageNode> nodesAfter(final int nodeKey) {
    return Entity.getCollectionDAO().lineageNodeDAO().after(nodeKey, ROWS_PER_PAGE);
  }

  private static List<OverviewEdge> edges(final OverviewGrouping grouping) {
    final Map<Long, Integer> counts = new HashMap<>();
    JoinedPair last = new JoinedPair(0, 0);
    List<JoinedPair> page = pairsAfter(last);
    while (!page.isEmpty()) {
      page.forEach(pair -> count(pair, grouping, counts));
      last = page.getLast();
      page = pairsAfter(last);
    }
    final List<OverviewGroup> groups = grouping.groups();
    return counts.entrySet().stream()
        .map(
            edge ->
                new OverviewEdge()
                    .withFrom(groups.get((int) (edge.getKey() >> Integer.SIZE)).getKey())
                    .withTo(groups.get(edge.getKey().intValue()).getKey())
                    .withAssetEdges(edge.getValue()))
        .toList();
  }

  // Lineage inside one group is not shown: a group does not depend on itself.
  private static void count(
      final JoinedPair pair, final OverviewGrouping grouping, final Map<Long, Integer> counts) {
    for (final int from : grouping.of(pair.fromKey())) {
      for (final int to : grouping.of(pair.toKey())) {
        if (from != to) {
          counts.merge(((long) from << Integer.SIZE) | to, 1, Integer::sum);
        }
      }
    }
  }

  private static List<JoinedPair> pairsAfter(final JoinedPair last) {
    return Entity.getCollectionDAO()
        .lineageEdgeDAO()
        .pairsAfter(last.fromKey(), last.toKey(), ROWS_PER_PAGE);
  }
}
