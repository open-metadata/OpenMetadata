package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.UnmappedEdges;
import org.openmetadata.service.lineage.model.LineageColumn;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.LineageWalker;
import org.openmetadata.service.lineage.read.MergedEdge;
import org.openmetadata.service.lineage.read.Walk;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.lineage.sql.SqlColumnEdgeStore;
import org.openmetadata.service.lineage.sql.SqlColumnStore;

/**
 * Finds what a change gets to. A changed asset affects every asset it leads to. A changed column is
 * followed through the column mappings; where an edge records none, nobody can tell, and what lies
 * behind it is possibly affected.
 */
public final class ImpactAnalyzer {
  private final LineageReads reads;
  private final SqlColumnStore columnStore;
  private final LineageWalker columnWalker;

  public ImpactAnalyzer(final LineageReads reads, final SqlColumnStore columnStore) {
    this.reads = reads;
    this.columnStore = columnStore;
    this.columnWalker = new LineageWalker(new SqlColumnEdgeStore(), System::nanoTime);
  }

  public Impact analyze(final ImpactQuestion question) {
    final Impact whole = question.assets().isEmpty() ? Impact.NONE : ofAssets(question);
    final Impact partial = question.columns().isEmpty() ? Impact.NONE : ofColumns(question);
    return withoutRoots(whole.and(partial), question);
  }

  private static Impact withoutRoots(final Impact impact, final ImpactQuestion question) {
    return impact.only(
        impact.reached().keySet().stream().filter(node -> !question.isRoot(node)).collect(toSet()));
  }

  private Impact ofAssets(final ImpactQuestion question) {
    final Walk walk =
        reads.walk(
            question
                .walkFrom(question.assets().stream().map(LineageNode::nodeKey).toList())
                .carried(question.carried())
                .build());
    return impact(walk, ImpactResult.AFFECTED, List.of(), 0);
  }

  private static Impact impact(
      final Walk walk,
      final ImpactResult result,
      final List<LineageEdge> columnEdges,
      final int unmapped) {
    final Map<Integer, ReachedAsset> reached = new HashMap<>();
    walk.depths()
        .forEach(
            (node, depth) -> {
              if (depth > 0) {
                reached.put(node, ReachedAsset.of(depth, result));
              }
            });
    return new Impact(
        reached,
        walk.nodes(),
        walk.edges(),
        columnEdges,
        unmapped,
        walk.hidden(),
        walk.truncation());
  }

  private Impact ofColumns(final ImpactQuestion question) {
    final Walk columns =
        columnWalker.walk(
            question
                .walkFrom(question.columns().values().stream().flatMap(List::stream).toList())
                .visibility(keys -> assetsOf(keys, question.visibility()))
                .build());
    final Impact certain = affected(question, columns);
    final Beyond beyond = beyond(question, certain);
    final Impact found = certain.and(beyond.noRecordedUse());
    return question.unmapped() == UnmappedEdges.HIDE
        ? found
        : found.and(possible(question, beyond));
  }

  // A column is as visible as its asset, and is taken for it wherever a walk asks for an asset.
  private WalkVisibility.Seen assetsOf(
      final Collection<Integer> columnKeys, final WalkVisibility visibility) {
    final Map<Integer, LineageColumn> columns = columnStore.read(columnKeys);
    final WalkVisibility.Seen assets =
        visibility.among(columns.values().stream().map(LineageColumn::nodeKey).collect(toSet()));
    final Map<Integer, LineageNode> visible = new HashMap<>();
    columns.forEach(
        (key, column) -> {
          final LineageNode asset = assets.visible().get(column.nodeKey());
          if (asset != null) {
            visible.put(key, asset);
          }
        });
    return new WalkVisibility.Seen(visible, assets.hidden());
  }

  private static Impact affected(final ImpactQuestion question, final Walk columns) {
    final Map<Integer, ReachedAsset> reached = new HashMap<>();
    final Map<Integer, LineageNode> nodes = new HashMap<>();
    question.columns().keySet().forEach(root -> nodes.put(root.nodeKey(), root));
    columns
        .depths()
        .forEach(
            (column, depth) -> {
              final LineageNode asset = columns.nodes().get(column);
              nodes.put(asset.nodeKey(), asset);
              if (depth > 0) {
                reached.merge(
                    asset.nodeKey(),
                    new ReachedAsset(depth, ImpactResult.AFFECTED, Map.of(column, depth)),
                    ReachedAsset::and);
              }
            });
    return new Impact(
        reached, nodes, List.of(), columns.edges(), 0, columns.hidden(), columns.truncation());
  }

  /** What lies one hop behind the assets a column gets to, on edges the column was not followed on. */
  private record Beyond(Impact noRecordedUse, Map<Integer, Integer> unmappedDepths, int unmapped) {}

  private Beyond beyond(final ImpactQuestion question, final Impact certain) {
    final Map<Integer, Integer> from = new HashMap<>();
    question.columns().keySet().forEach(root -> from.put(root.nodeKey(), 0));
    certain
        .reached()
        .forEach(
            (node, asset) -> {
              final boolean goesOn =
                  asset.depth() < question.maxDepth()
                      && !question.boundary().test(certain.nodes().get(node));
              if (goesOn) {
                from.putIfAbsent(node, asset.depth());
              }
            });
    final List<LineageEdge> leaving =
        reads
            .edges()
            .expand(from.keySet(), question.direction(), question.budget().maxEdges())
            .stream()
            .filter(question.edges()::follows)
            .toList();
    final WalkVisibility.Seen seen =
        question
            .visibility()
            .among(leaving.stream().map(edge -> edge.far(question.direction())).collect(toSet()));
    return beyond(question, certain, from, leaving, seen);
  }

  private Beyond beyond(
      final ImpactQuestion question,
      final Impact certain,
      final Map<Integer, Integer> from,
      final List<LineageEdge> leaving,
      final WalkVisibility.Seen seen) {
    final Set<Long> mapped =
        columnStore.mapped(leaving.stream().map(LineageEdge::edgeKey).toList());
    final Set<Long> followed =
        certain.columnEdges().stream().map(LineageEdge::edgeKey).collect(toSet());
    final Map<Integer, ReachedAsset> unused = new HashMap<>();
    final Map<Integer, Integer> unmapped = new HashMap<>();
    final List<LineageEdge> travelled = new ArrayList<>();
    int unmappedEdges = 0;
    for (final MergedEdge edge : EdgeDetailsReader.merge(leaving)) {
      final LineageEdge fact = edge.primary();
      final int far = fact.far(question.direction());
      final int depth = from.get(fact.near(question.direction())) + 1;
      final boolean records = edge.facts().stream().anyMatch(any -> mapped.contains(any.edgeKey()));
      if (seen.visible().containsKey(far)) {
        travelled.addAll(edge.facts());
        if (!records) {
          unmapped.merge(far, depth, Math::min);
          unmappedEdges++;
        } else if (edge.facts().stream().noneMatch(any -> followed.contains(any.edgeKey()))) {
          unused.merge(
              far, ReachedAsset.of(depth, ImpactResult.NO_RECORDED_USE), ReachedAsset::and);
        }
      }
    }
    return new Beyond(
        new Impact(
            unused, seen.visible(), travelled, List.of(), 0, seen.hidden(), Optional.empty()),
        unmapped,
        unmappedEdges);
  }

  // Behind an edge that records no columns everything is possible, whatever the edges after it say.
  private Impact possible(final ImpactQuestion question, final Beyond beyond) {
    final ImpactResult result =
        question.unmapped() == UnmappedEdges.AFFECTED
            ? ImpactResult.AFFECTED
            : ImpactResult.POSSIBLY_AFFECTED;
    final Walk walk =
        reads.walk(question.walkFrom(List.of()).starts(beyond.unmappedDepths()).build());
    return impact(walk, result, List.of(), beyond.unmapped());
  }
}
