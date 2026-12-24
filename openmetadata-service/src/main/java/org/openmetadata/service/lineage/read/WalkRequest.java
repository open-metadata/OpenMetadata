package org.openmetadata.service.lineage.read;

import java.util.Collection;
import java.util.function.Predicate;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * A walk from {@code roots}, which the caller was already allowed to see. An asset that {@code
 * boundary} accepts is reached and not left again.
 */
public record WalkRequest(
    Collection<Integer> roots,
    LineageDirection direction,
    int maxDepth,
    EdgeFilter edges,
    Predicate<LineageNode> boundary,
    WalkVisibility visibility,
    WalkBudget budget) {

  /** A walk to the end, or to a budget. */
  public static final int ANY_DEPTH = Integer.MAX_VALUE;

  public static final Predicate<LineageNode> NO_BOUNDARY = node -> false;
}
