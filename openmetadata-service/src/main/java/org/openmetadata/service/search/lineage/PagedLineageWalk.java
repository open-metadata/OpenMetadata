package org.openmetadata.service.search.lineage;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toCollection;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.WalkBudget;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.lineage.store.LineageEdgeStore;

/**
 * Walks a lineage for the canvas, which shows a page of neighbours at each hop and goes on from that
 * page only. Downstream one page covers a whole hop; upstream each asset has a page of its own
 * (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
 */
final class PagedLineageWalk {
  private final LineageEdgeStore edges;
  private final LineageDocuments documents;
  private final WalkVisibility visibility;
  private final SearchLineageRequest request;
  private final EdgeFilter window;
  private final DrawnLineage drawn;
  private final WalkBudget budget;

  PagedLineageWalk(
      final LineageEdgeStore edges,
      final LineageDocuments documents,
      final WalkVisibility visibility,
      final SearchLineageRequest request,
      final DrawnLineage drawn,
      final WalkBudget budget) {
    this.edges = edges;
    this.documents = documents;
    this.visibility = visibility;
    this.request = request;
    this.window = EdgeFilter.seenBetween(request.getStartTime(), request.getEndTime());
    this.drawn = drawn;
    this.budget = budget;
  }

  /**
   * Draws {@code depth} hops from {@code start}. The last assets reached upstream are counted too,
   * with their own first neighbours, so that the canvas can offer to go on from them.
   */
  void walk(final Collection<Integer> start, final LineageDirection direction, final int depth)
      throws IOException {
    final boolean upstream = direction == LineageDirection.UPSTREAM;
    Set<Integer> frontier = new LinkedHashSet<>(start);
    for (int hop = 1; hop <= depth && !frontier.isEmpty() && isWithinBudget(); hop++) {
      final Map<Integer, List<LineageEdge>> shown = page(hop(frontier, direction), direction);
      frontier = arrive(shown.keySet(), upstream ? -hop : hop);
    }
    if (upstream && !frontier.isEmpty()) {
      page(hop(frontier, direction), direction);
    }
  }

  private boolean isWithinBudget() {
    final boolean within = drawn.depths().size() < budget.maxNodes();
    if (!within) {
      drawn.leaveOut(0, LineageTruncation.NODE_LIMIT);
    }
    return within;
  }

  /** The visible neighbours of these assets, each with the edges that lead to it. */
  private Map<Integer, List<LineageEdge>> hop(
      final Set<Integer> frontier, final LineageDirection direction) throws IOException {
    final List<LineageEdge> read = edges.expand(frontier, direction, budget.maxEdges());
    final Map<Integer, List<LineageEdge>> byNeighbour =
        read.stream().filter(window::follows).collect(groupingBy(edge -> edge.far(direction)));
    final WalkVisibility.Seen seen = visibility.among(byNeighbour.keySet());
    final Map<Integer, LineageNode> visible = seen.visible();
    drawn.leaveOut(
        seen.hidden(), read.size() < budget.maxEdges() ? null : LineageTruncation.EDGE_LIMIT);
    byNeighbour.keySet().retainAll(matching(visible));
    byNeighbour.keySet().forEach(node -> drawn.name(visible.get(node)));
    return byNeighbour;
  }

  private Set<Integer> matching(final Map<Integer, LineageNode> nodes) throws IOException {
    final String filter = request.getQueryFilter();
    Set<Integer> matching = nodes.keySet();
    if (filter != null && !filter.isBlank() && !nodes.isEmpty()) {
      final Set<UUID> ids =
          documents.matching(nodes.values().stream().map(LineageNode::entityId).toList(), filter);
      matching =
          nodes.values().stream()
              .filter(node -> ids.contains(node.entityId()))
              .map(LineageNode::nodeKey)
              .collect(toSet());
    }
    return matching;
  }

  /** Counts every neighbour, and draws and returns those of the page. */
  private Map<Integer, List<LineageEdge>> page(
      final Map<Integer, List<LineageEdge>> byNeighbour, final LineageDirection direction) {
    final Map<Integer, Set<Integer>> neighbours = new HashMap<>();
    byNeighbour.forEach(
        (node, leading) ->
            leading.forEach(
                edge ->
                    neighbours
                        .computeIfAbsent(edge.near(direction), key -> new HashSet<>())
                        .add(node)));
    neighbours.forEach((node, all) -> drawn.count(node, direction, all.size()));
    final Map<Integer, Set<Integer>> pages =
        direction == LineageDirection.UPSTREAM
            ? neighbours.entrySet().stream()
                .collect(toMap(Map.Entry::getKey, entry -> onThePage(entry.getValue())))
            : onePage(neighbours.keySet(), onThePage(byNeighbour.keySet()));
    final Map<Integer, List<LineageEdge>> shown = new HashMap<>();
    byNeighbour.forEach(
        (node, leading) -> {
          final List<LineageEdge> kept =
              leading.stream()
                  .filter(edge -> pages.get(edge.near(direction)).contains(node))
                  .toList();
          if (!kept.isEmpty()) {
            shown.put(node, kept);
          }
        });
    shown.values().forEach(kept -> kept.forEach(edge -> drawn.draw(edge, direction)));
    return shown;
  }

  private static Map<Integer, Set<Integer>> onePage(
      final Set<Integer> parents, final Set<Integer> page) {
    return parents.stream().collect(toMap(parent -> parent, parent -> page));
  }

  private Set<Integer> onThePage(final Set<Integer> neighbours) {
    return neighbours.stream()
        .map(drawn.named()::get)
        .sorted(LineageNode.BY_NAME)
        .skip(request.getLayerFrom())
        .limit(request.getLayerSize())
        .map(LineageNode::nodeKey)
        .collect(toCollection(LinkedHashSet::new));
  }

  private Set<Integer> arrive(final Set<Integer> reached, final int depth) {
    return reached.stream()
        .filter(node -> drawn.show(drawn.named().get(node), depth))
        .collect(toCollection(LinkedHashSet::new));
  }
}
