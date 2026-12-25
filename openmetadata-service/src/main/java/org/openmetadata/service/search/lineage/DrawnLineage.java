package org.openmetadata.service.search.lineage;

import static java.util.stream.Collectors.toSet;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * The part of a lineage one response shows. Depths are negative upstream of the root. {@code named}
 * also holds assets that are only the end of a shown edge.
 */
final class DrawnLineage {
  private final Map<Integer, Integer> depths = new HashMap<>();
  private final Map<Integer, LineageNode> named = new HashMap<>();
  private final Map<Integer, Integer> upstreamCounts = new HashMap<>();
  private final Map<Integer, Integer> downstreamCounts = new HashMap<>();
  private final Set<LineageEdge> upstreamEdges = new LinkedHashSet<>();
  private final Set<LineageEdge> downstreamEdges = new LinkedHashSet<>();
  private final Set<LineageEdge> crossEdges = new LinkedHashSet<>();
  private int hidden;
  private LineageTruncation truncation;

  /** Shows an asset, unless it is shown already. Returns whether it was added. */
  boolean show(final LineageNode node, final int depth) {
    named.put(node.nodeKey(), node);
    return depths.putIfAbsent(node.nodeKey(), depth) == null;
  }

  void name(final LineageNode node) {
    named.put(node.nodeKey(), node);
  }

  void count(final int nodeKey, final LineageDirection direction, final int neighbours) {
    counts(direction).put(nodeKey, neighbours);
  }

  void draw(final LineageEdge edge, final LineageDirection direction) {
    edges(direction).add(edge);
  }

  void drawAcross(final LineageEdge edge) {
    crossEdges.add(edge);
  }

  /** Notes assets the caller may not see, and which limit was reached, if one was. */
  void leaveOut(final int hiddenAssets, final LineageTruncation reached) {
    hidden += hiddenAssets;
    truncation = truncation == null ? reached : truncation;
  }

  int hidden() {
    return hidden;
  }

  LineageTruncation truncation() {
    return truncation;
  }

  Map<Integer, Integer> depths() {
    return depths;
  }

  Map<Integer, LineageNode> named() {
    return named;
  }

  /** How many neighbours a node has in {@code direction}, or null when they were not counted. */
  Integer countOf(final int nodeKey, final LineageDirection direction) {
    return counts(direction).get(nodeKey);
  }

  Set<LineageEdge> edges(final LineageDirection direction) {
    return direction == LineageDirection.UPSTREAM ? upstreamEdges : downstreamEdges;
  }

  Set<LineageEdge> crossEdges() {
    return crossEdges;
  }

  /** The keys of every edge that is drawn. */
  Set<Long> edgeKeys() {
    return Stream.of(upstreamEdges, downstreamEdges, crossEdges)
        .flatMap(Set::stream)
        .map(LineageEdge::edgeKey)
        .collect(toSet());
  }

  private Map<Integer, Integer> counts(final LineageDirection direction) {
    return direction == LineageDirection.UPSTREAM ? upstreamCounts : downstreamCounts;
  }
}
