package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.read.MergedEdge;

/**
 * The edges that leave the assets a column gets to, by what they mean for what lies behind them:
 * affected where the column was followed on, possibly affected where no columns are recorded, no
 * recorded use where only other columns are mapped. {@code from} holds the depths of those assets.
 */
record EdgesBeyond(
    LineageDirection direction,
    Map<Integer, Integer> from,
    Map<ImpactResult, List<MergedEdge>> edges) {

  static EdgesBeyond of(
      final LineageDirection direction,
      final Map<Integer, Integer> from,
      final Collection<MergedEdge> leaving,
      final Set<Long> mapped,
      final Set<Long> followed) {
    return new EdgesBeyond(
        direction,
        from,
        leaving.stream().collect(groupingBy(edge -> meaning(edge, mapped, followed))));
  }

  private static ImpactResult meaning(
      final MergedEdge edge, final Set<Long> mapped, final Set<Long> followed) {
    final ImpactResult unlessFollowed =
        hasFactIn(mapped, edge) ? ImpactResult.NO_RECORDED_USE : ImpactResult.POSSIBLY_AFFECTED;
    return hasFactIn(followed, edge) ? ImpactResult.AFFECTED : unlessFollowed;
  }

  private static boolean hasFactIn(final Set<Long> edgeKeys, final MergedEdge edge) {
    return edge.facts().stream().anyMatch(fact -> edgeKeys.contains(fact.edgeKey()));
  }

  /** The assets behind the edges of this kind, by their depth. */
  Map<Integer, Integer> behind(final ImpactResult meaning) {
    return edgesOf(meaning).stream()
        .map(MergedEdge::primary)
        .collect(
            toMap(
                edge -> edge.far(direction),
                edge -> from.get(edge.near(direction)) + 1,
                Math::min));
  }

  List<LineageEdge> facts(final ImpactResult meaning) {
    return edgesOf(meaning).stream().flatMap(edge -> edge.facts().stream()).toList();
  }

  int count(final ImpactResult meaning) {
    return edgesOf(meaning).size();
  }

  private List<MergedEdge> edgesOf(final ImpactResult meaning) {
    return edges.getOrDefault(meaning, List.of());
  }
}
