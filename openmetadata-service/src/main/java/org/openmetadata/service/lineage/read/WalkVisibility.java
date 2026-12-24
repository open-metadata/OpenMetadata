package org.openmetadata.service.lineage.read;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * Which of the assets a walk gets to it may show, and go on from. A walk never passes through an
 * asset the caller cannot see: what lies behind it would say that it is there.
 */
@FunctionalInterface
public interface WalkVisibility {
  /** What came of a hop: the assets it may show, by key, and how many the caller may not see. */
  record Seen(Map<Integer, LineageNode> visible, int hidden) {}

  Seen among(Collection<Integer> nodeKeys);

  /** The references to {@code nodes} the caller may be shown, such as the pipeline of an edge. */
  default List<LineageNode> visible(final Collection<Integer> nodes) {
    return List.copyOf(among(nodes).visible().values());
  }
}
