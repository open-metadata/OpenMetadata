package org.openmetadata.service.search.lineage;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.Walk;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.search.lineage.LineageWalkQueryMatcher.FqnTermFilter;

/**
 * Draws the assets a filter matches and the paths that lead to them. {@link FilteredLineagePage}
 * decides which those are; this gives it the whole lineage and draws what it chose.
 */
final class FilteredLineageDrawing {
  private final LineageEdgeStore edges;
  private final LineageDocuments documents;
  private final SearchLineageRequest request;

  FilteredLineageDrawing(
      final LineageEdgeStore edges,
      final LineageDocuments documents,
      final SearchLineageRequest request) {
    this.edges = edges;
    this.documents = documents;
    this.request = request;
  }

  DrawnLineage draw(final LineageNode root, final List<Walk> walks, final int maxEdges)
      throws IOException {
    final Map<String, LineageNode> byFqn = new HashMap<>(Map.of(root.fqn(), root));
    walks.forEach(walk -> walk.nodes().values().forEach(node -> byFqn.put(node.fqn(), node)));
    final SearchLineageResult whole = whole(root, walks);
    final FilteredLineagePage page =
        FilteredLineagePage.of(whole, root.fqn(), matching(whole, byFqn));
    final FilteredLineagePage.Selection selection =
        Boolean.TRUE.equals(request.getGraphPage())
            ? page.select(parentFqn(root), request.getLayerFrom(), request.getLayerSize())
            : page.all();
    final DrawnLineage drawn = new DrawnLineage();
    walks.forEach(walk -> drawn.leaveOut(walk.hidden(), walk.truncation().orElse(null)));
    selection
        .shown()
        .forEach(
            (fqn, depth) -> {
              final LineageNode node = byFqn.get(fqn);
              drawn.show(node, depth);
              drawn.count(node.nodeKey(), LineageDirection.DOWNSTREAM, page.downstreamCount(fqn));
              drawn.count(node.nodeKey(), LineageDirection.UPSTREAM, page.upstreamCount(fqn));
            });
    drawEdges(drawn, page, selection, byFqn, maxEdges);
    return drawn;
  }

  private String parentFqn(final LineageNode root) {
    return request.getParentFqn() == null ? root.fqn() : request.getParentFqn();
  }

  private void drawEdges(
      final DrawnLineage drawn,
      final FilteredLineagePage page,
      final FilteredLineagePage.Selection selection,
      final Map<String, LineageNode> byFqn,
      final int maxEdges) {
    final Map<Integer, LineageNode> byKey =
        byFqn.values().stream().collect(toMap(LineageNode::nodeKey, identity()));
    final EdgeFilter window = EdgeFilter.seenBetween(request.getStartTime(), request.getEndTime());
    edges.expand(List.copyOf(drawn.depths().keySet()), LineageDirection.UPSTREAM, maxEdges).stream()
        .filter(window::follows)
        .filter(edge -> byKey.containsKey(edge.fromKey()))
        .forEach(edge -> draw(edge, drawn, page, selection, byKey));
  }

  private static void draw(
      final LineageEdge edge,
      final DrawnLineage drawn,
      final FilteredLineagePage page,
      final FilteredLineagePage.Selection selection,
      final Map<Integer, LineageNode> byKey) {
    final String from = byKey.get(edge.fromKey()).fqn();
    final String to = byKey.get(edge.toKey()).fqn();
    final boolean downstream = drawn.depths().get(edge.toKey()) > 0;
    final boolean linked = downstream ? selection.isLink(from, to) : selection.isLink(to, from);
    if (linked) {
      drawn.draw(edge, downstream ? LineageDirection.DOWNSTREAM : LineageDirection.UPSTREAM);
    } else if (!selection.everyEdge() && page.isCrossLink(from, to)) {
      drawn.name(byKey.get(edge.fromKey()));
      drawn.drawAcross(edge);
    }
  }

  private Set<String> matching(
      final SearchLineageResult whole, final Map<String, LineageNode> byFqn) throws IOException {
    final Optional<FqnTermFilter> fqnFilter =
        LineageWalkQueryMatcher.extractRequiredFqnTerm(request.getQueryFilter());
    final Set<String> candidates =
        fqnFilter
            .map(
                filter ->
                    LineageWalkQueryMatcher.matchingWalkFqns(whole, request.getFqn(), filter.fqn()))
            .orElseGet(
                () ->
                    byFqn.keySet().stream()
                        .filter(fqn -> !fqn.equals(request.getFqn()))
                        .collect(toSet()));
    return fqnFilter.map(FqnTermFilter::isSoleConstraint).orElse(false) || candidates.isEmpty()
        ? candidates
        : matching(candidates, byFqn);
  }

  private Set<String> matching(final Set<String> candidates, final Map<String, LineageNode> byFqn)
      throws IOException {
    final Map<UUID, String> byId =
        candidates.stream().collect(toMap(fqn -> byFqn.get(fqn).entityId(), identity()));
    return documents.matching(byId.keySet(), request.getQueryFilter()).stream()
        .map(byId::get)
        .collect(toSet());
  }

  /** The walked lineage with no more than what choosing from it takes. */
  private static SearchLineageResult whole(final LineageNode root, final List<Walk> walks) {
    final SearchLineageResult whole =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());
    whole.getNodes().put(root.fqn(), new NodeInformation().withNodeDepth(0));
    for (final Walk walk : walks) {
      final boolean upstream = walk.direction() == LineageDirection.UPSTREAM;
      walk.nodes()
          .forEach(
              (key, node) ->
                  whole
                      .getNodes()
                      .putIfAbsent(
                          node.fqn(),
                          new NodeInformation()
                              .withNodeDepth(upstream ? -walk.depthOf(key) : walk.depthOf(key))));
      final Map<String, EsLineageData> drawn =
          upstream ? whole.getUpstreamEdges() : whole.getDownstreamEdges();
      walk.edges()
          .forEach(edge -> drawn.put(String.valueOf(edge.edgeKey()), link(edge, root, walk)));
    }
    return whole;
  }

  private static EsLineageData link(
      final LineageEdge edge, final LineageNode root, final Walk walk) {
    final boolean carriedByRoot = edge.viaKey() == root.nodeKey();
    return new EsLineageData()
        .withFromEntity(end(walk.nodes().get(edge.fromKey())))
        .withToEntity(end(walk.nodes().get(edge.toKey())))
        .withPipeline(carriedByRoot ? Map.of("fullyQualifiedName", root.fqn()) : null);
  }

  private static RelationshipRef end(final LineageNode node) {
    return new RelationshipRef().withId(node.entityId()).withFullyQualifiedName(node.fqn());
  }
}
