package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toSet;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.schema.api.lineage.UnmappedEdges;
import org.openmetadata.service.lineage.model.LineageColumn;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.Walk;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.lineage.sql.SqlColumnStore;

/**
 * Finds what a change gets to. A changed asset affects every asset it leads to. A changed column is
 * followed through the column mappings; where an edge records none, nobody can tell, and what lies
 * behind it is possibly affected.
 */
public final class ImpactAnalyzer {
  private final LineageReads reads;
  private final SqlColumnStore columnStore;

  public ImpactAnalyzer(final LineageReads reads, final SqlColumnStore columnStore) {
    this.reads = reads;
    this.columnStore = columnStore;
  }

  public Impact analyze(final ImpactQuestion question) {
    final Impact whole = question.assets().isEmpty() ? Impact.NONE : ofAssets(question);
    final Impact partial = question.columns().isEmpty() ? Impact.NONE : ofColumns(question);
    final Impact found = withoutRoots(whole.and(partial), question);
    return question.startsCut() ? found.cutBy(LineageTruncation.NODE_LIMIT) : found;
  }

  private static Impact withoutRoots(final Impact impact, final ImpactQuestion question) {
    final Set<Integer> roots = question.roots();
    return impact.only(
        impact.reached().keySet().stream().filter(node -> !roots.contains(node)).collect(toSet()));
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
        reads.walkColumns(
            question
                .walkFrom(question.columns().values().stream().flatMap(List::stream).toList())
                .visibility(keys -> assetsOf(keys, question.visibility()))
                .build());
    final Impact certain = affected(question, columns);
    final Map<Integer, Integer> from = goingOnFrom(question, certain);
    final List<LineageEdge> leaving = leaving(question, from);
    final WalkVisibility.Seen seen = seen(question, leaving);
    final EdgesBeyond beyond = beyond(question, certain, from, visible(leaving, seen, question));
    final Impact recorded = certain.and(recorded(beyond, seen));
    final Impact found =
        question.unmapped() == UnmappedEdges.HIDE
            ? recorded
            : recorded.and(possible(question, beyond));
    return found.and(Impact.along(toUnused(beyond, found)));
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

  /** The assets whose own edges are looked at, by depth: not those the question ends at. */
  private static Map<Integer, Integer> goingOnFrom(
      final ImpactQuestion question, final Impact certain) {
    final Map<Integer, Integer> from = new HashMap<>();
    certain
        .reached()
        .forEach(
            (node, asset) -> {
              final boolean goesOn =
                  asset.depth() < question.maxDepth()
                      && !question.boundary().test(certain.nodes().get(node));
              if (goesOn) {
                from.put(node, asset.depth());
              }
            });
    question.columns().keySet().forEach(root -> from.put(root.nodeKey(), 0));
    return from;
  }

  private List<LineageEdge> leaving(
      final ImpactQuestion question, final Map<Integer, Integer> from) {
    return reads
        .edges()
        .expand(from.keySet(), question.direction(), question.budget().maxEdges())
        .stream()
        .filter(question.edges()::follows)
        .toList();
  }

  private static WalkVisibility.Seen seen(
      final ImpactQuestion question, final List<LineageEdge> leaving) {
    return question
        .visibility()
        .among(leaving.stream().map(edge -> edge.far(question.direction())).collect(toSet()));
  }

  private static List<LineageEdge> visible(
      final List<LineageEdge> leaving,
      final WalkVisibility.Seen seen,
      final ImpactQuestion question) {
    return leaving.stream()
        .filter(edge -> seen.visible().containsKey(edge.far(question.direction())))
        .toList();
  }

  private EdgesBeyond beyond(
      final ImpactQuestion question,
      final Impact certain,
      final Map<Integer, Integer> from,
      final List<LineageEdge> leaving) {
    final Set<Long> followed =
        certain.columnEdges().stream().map(LineageEdge::edgeKey).collect(toSet());
    final List<Long> notFollowed =
        leaving.stream()
            .map(LineageEdge::edgeKey)
            .filter(edge -> !followed.contains(edge))
            .toList();
    return EdgesBeyond.of(
        question.direction(),
        from,
        EdgeDetailsReader.merge(leaving),
        columnStore.mapped(notFollowed),
        followed);
  }

  /** What the edges that record columns say beyond the columns that were followed. */
  private static Impact recorded(final EdgesBeyond beyond, final WalkVisibility.Seen seen) {
    final Map<Integer, ReachedAsset> unused = new HashMap<>();
    beyond
        .behind(ImpactResult.NO_RECORDED_USE)
        .forEach(
            (asset, depth) ->
                unused.put(asset, ReachedAsset.of(depth, ImpactResult.NO_RECORDED_USE)));
    return new Impact(
        unused,
        seen.visible(),
        beyond.facts(ImpactResult.AFFECTED),
        List.of(),
        0,
        seen.hidden(),
        Optional.empty());
  }

  // Behind an edge that records no columns everything is possible, whatever the edges after it say.
  private Impact possible(final ImpactQuestion question, final EdgesBeyond beyond) {
    final ImpactResult unmapped = ImpactResult.POSSIBLY_AFFECTED;
    final ImpactResult result =
        question.unmapped() == UnmappedEdges.AFFECTED ? ImpactResult.AFFECTED : unmapped;
    final Walk walk =
        reads.walk(question.walkFrom(List.of()).starts(beyond.behind(unmapped)).build());
    return impact(walk, result, List.of(), beyond.count(unmapped))
        .and(Impact.along(beyond.facts(unmapped)));
  }

  // To an asset the change gets to another way, such an edge would look like one more way.
  private static List<LineageEdge> toUnused(final EdgesBeyond beyond, final Impact found) {
    return beyond.facts(ImpactResult.NO_RECORDED_USE).stream()
        .filter(
            edge ->
                found.reached().get(edge.far(beyond.direction())).result()
                    == ImpactResult.NO_RECORDED_USE)
        .toList();
  }
}
