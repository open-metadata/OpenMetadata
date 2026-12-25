package org.openmetadata.service.lineage.read;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * What a walk reached. {@code depths} holds every asset, roots included, by the fewest hops from a
 * root, nearest first. {@code edges} are those it followed, all between assets it reached. {@code
 * ends} are the assets it found nothing behind.
 */
public record Walk(
    LineageDirection direction,
    Map<Integer, Integer> depths,
    Map<Integer, LineageNode> nodes,
    List<LineageEdge> edges,
    Set<Integer> ends,
    int hidden,
    Optional<LineageTruncation> truncation) {

  public int depthOf(final int nodeKey) {
    return depths.get(nodeKey);
  }

  /** How many hops the farthest asset is away. */
  int deepest() {
    return depths.values().stream().mapToInt(Integer::intValue).max().orElse(0);
  }

  public boolean reached(final int nodeKey) {
    return depths.containsKey(nodeKey);
  }
}
