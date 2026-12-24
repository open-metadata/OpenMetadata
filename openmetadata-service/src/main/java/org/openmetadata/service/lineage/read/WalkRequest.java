package org.openmetadata.service.lineage.read;

import static java.util.stream.Collectors.toMap;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import lombok.Builder;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * A walk from {@code starts}: assets the caller was already allowed to see, each with the depth it
 * counts from. {@code carried} are edges a starting pipeline runs, which it leads to without being
 * an end of them. An asset that {@code boundary} accepts is reached and not left again.
 */
@Builder
public record WalkRequest(
    Map<Integer, Integer> starts,
    List<LineageEdge> carried,
    LineageDirection direction,
    int maxDepth,
    EdgeFilter edges,
    Predicate<LineageNode> boundary,
    WalkVisibility visibility,
    WalkBudget budget) {
  /** A walk to the end, or to a budget. */
  public static final int ANY_DEPTH = Integer.MAX_VALUE;

  /** Everything the caller can see and the edges lead to; the budget and the way are yet to be set. */
  public static WalkRequestBuilder from(final Collection<Integer> roots) {
    return builder()
        .starts(roots.stream().distinct().collect(toMap(root -> root, root -> 0)))
        .carried(List.of())
        .maxDepth(ANY_DEPTH)
        .edges(EdgeFilter.ALL)
        .boundary(node -> false);
  }
}
