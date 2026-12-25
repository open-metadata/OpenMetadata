package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toSet;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.Builder;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.UnmappedEdges;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.WalkBudget;
import org.openmetadata.service.lineage.read.WalkRequest;
import org.openmetadata.service.lineage.read.WalkVisibility;

/**
 * What is asked of a lineage, with every name looked up. {@code assets} change as a whole; {@code
 * columns} change alone, by the asset they belong to. {@code carried} are the edges that changed
 * pipelines run. {@code startsCut} says that a changed container holds more assets than are looked
 * at.
 */
@Builder
public record ImpactQuestion(
    List<LineageNode> assets,
    Map<LineageNode, List<Integer>> columns,
    List<LineageEdge> carried,
    boolean startsCut,
    LineageDirection direction,
    int maxDepth,
    EdgeFilter edges,
    UnmappedEdges unmapped,
    Predicate<LineageNode> boundary,
    WalkVisibility visibility,
    WalkBudget budget) {

  /** The changed assets, whole or in part. */
  Set<Integer> roots() {
    return Stream.concat(assets.stream(), columns.keySet().stream())
        .map(LineageNode::nodeKey)
        .collect(toSet());
  }

  /** A walk that follows what the question says to follow. */
  WalkRequest.WalkRequestBuilder walkFrom(final Collection<Integer> nodes) {
    return WalkRequest.from(nodes)
        .direction(direction)
        .maxDepth(maxDepth)
        .edges(edges)
        .boundary(boundary)
        .visibility(visibility)
        .budget(budget);
  }
}
