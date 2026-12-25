package org.openmetadata.service.lineage.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;

/** What can be reached from where along edges that were already walked. */
final class Reachability {
  private final Map<Integer, List<Integer>> next = new HashMap<>();

  Reachability(final Collection<LineageEdge> edges, final LineageDirection direction) {
    edges.forEach(
        edge ->
            next.computeIfAbsent(edge.near(direction), key -> new ArrayList<>())
                .add(edge.far(direction)));
  }

  /** The assets behind {@code starts}, without going through {@code avoided}. */
  Set<Integer> from(final Collection<Integer> starts, final Set<Integer> avoided) {
    final Set<Integer> reached = new HashSet<>();
    final Deque<Integer> queue = new ArrayDeque<>(starts);
    while (!queue.isEmpty()) {
      for (final int after : next.getOrDefault(queue.poll(), List.of())) {
        if (!avoided.contains(after) && reached.add(after)) {
          queue.add(after);
        }
      }
    }
    return reached;
  }

  boolean goesOnFrom(final int node) {
    return next.containsKey(node);
  }
}
