package org.openmetadata.service.lineage.analysis;

import java.util.HashMap;
import java.util.Map;
import org.openmetadata.schema.api.lineage.ImpactResult;

/**
 * An asset a change gets to: how many hops from the nearest changed asset, how sure that is, and the
 * columns it gets to by their depth.
 */
public record ReachedAsset(int depth, ImpactResult result, Map<Integer, Integer> columns) {

  static ReachedAsset of(final int depth, final ImpactResult result) {
    return new ReachedAsset(depth, result, Map.of());
  }

  /** What two ways of reaching the same asset say together: the surer one, by its shortest way. */
  ReachedAsset and(final ReachedAsset other) {
    final int order = result.compareTo(other.result);
    final ReachedAsset surer = order <= 0 ? this : other;
    final int nearest = order == 0 ? Math.min(depth, other.depth) : surer.depth;
    final Map<Integer, Integer> all = new HashMap<>(columns);
    other.columns.forEach((column, at) -> all.merge(column, at, Math::min));
    return new ReachedAsset(nearest, surer.result, all);
  }
}
