package org.openmetadata.service.lineage.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.read.MergedEdge;

/**
 * Finds the ways through walked edges to one asset, shortest first. It looks backwards from the
 * asset and always goes on with the way that can still turn out shortest, so it never has to list
 * them all.
 */
public final class PathFinder {
  /** Ways looked at before it gives up: in a dense graph there can be more than atoms in a room. */
  private static final int MAX_STEPS = 200_000;

  /** The paths found, each from a start to the asset, and whether there are others. */
  public record Paths(List<List<MergedEdge>> found, boolean more) {}

  private record Way(int node, MergedEdge edge, Way next, int length) {
    boolean passes(final int other) {
      boolean passes = node == other;
      for (Way way = next; way != null && !passes; way = way.next) {
        passes = way.node == other;
      }
      return passes;
    }

    List<MergedEdge> edges() {
      final List<MergedEdge> edges = new ArrayList<>();
      for (Way way = this; way.next != null; way = way.next) {
        edges.add(way.edge);
      }
      return edges;
    }
  }

  private final Map<Integer, List<MergedEdge>> into = new HashMap<>();
  private final Map<Integer, Integer> hopsFromStart = new HashMap<>();
  private final Set<Integer> starts;
  private final LineageDirection direction;

  /** {@code starts} are the assets a path may begin at, pipelines that run an edge included. */
  public PathFinder(
      final List<MergedEdge> edges, final Set<Integer> starts, final LineageDirection direction) {
    this.starts = starts;
    this.direction = direction;
    edges.forEach(
        edge ->
            into.computeIfAbsent(edge.primary().far(direction), key -> new ArrayList<>())
                .add(edge));
    measure(edges);
  }

  public Paths to(final int target, final int limit) {
    final PriorityQueue<Way> open =
        new PriorityQueue<>(
            Comparator.comparingInt((Way way) -> way.length() + hopsFromStart.get(way.node()))
                .thenComparing(Comparator.comparingInt(Way::length).reversed()));
    final List<List<MergedEdge>> found = new ArrayList<>();
    if (hopsFromStart.containsKey(target)) {
      open.add(new Way(target, null, null, 0));
    }
    int steps = 0;
    while (!open.isEmpty() && found.size() <= limit && steps < MAX_STEPS) {
      final Way way = open.poll();
      steps++;
      if (starts.contains(way.node()) && way.length() > 0) {
        found.add(way.edges());
      } else {
        extend(way, open);
      }
    }
    final boolean more = found.size() > limit || !open.isEmpty();
    return new Paths(found.stream().limit(limit).toList(), more);
  }

  private void extend(final Way way, final PriorityQueue<Way> open) {
    for (final MergedEdge edge : into.getOrDefault(way.node(), List.of())) {
      final int before = before(edge);
      if (hopsFromStart.containsKey(before) && !way.passes(before)) {
        open.add(new Way(before, edge, way, way.length() + 1));
      }
    }
  }

  // An edge that a starting pipeline runs begins at the pipeline.
  private int before(final MergedEdge edge) {
    final int near = edge.primary().near(direction);
    final int via = edge.primary().viaKey();
    return !starts.contains(near) && starts.contains(via) ? via : near;
  }

  private void measure(final List<MergedEdge> edges) {
    final Map<Integer, List<Integer>> next = new HashMap<>();
    edges.forEach(
        edge ->
            next.computeIfAbsent(before(edge), key -> new ArrayList<>())
                .add(edge.primary().far(direction)));
    final Deque<Integer> queue = new ArrayDeque<>(starts);
    starts.forEach(start -> hopsFromStart.put(start, 0));
    while (!queue.isEmpty()) {
      final int node = queue.poll();
      for (final int after : next.getOrDefault(node, List.of())) {
        if (hopsFromStart.putIfAbsent(after, hopsFromStart.get(node) + 1) == null) {
          queue.add(after);
        }
      }
    }
  }
}
