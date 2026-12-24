package org.openmetadata.service.lineage.read;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toCollection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.WalkVisibility.Seen;

/** How far one walk has got. It belongs to the thread that walks. */
final class WalkProgress {
  // From here on a walk takes more than about 2 MB.
  private static final int LARGE_NODES = 5_000;
  private static final int LARGE_EDGES = 25_000;

  private final WalkRequest request;
  private final LongSupplier nanoClock;
  private final Map<Integer, Integer> depths = new LinkedHashMap<>();
  private final Map<Integer, LineageNode> nodes = new HashMap<>();
  private final List<LineageEdge> edges = new ArrayList<>();
  private final Set<Integer> ends = new HashSet<>();
  private final Map<Integer, Set<Integer>> laterStarts;
  private long startedAt;
  private Set<Integer> frontier;
  private int depth;
  private int edgesRead;
  private int hidden;
  private LineageTruncation truncation;

  private WalkProgress(final WalkRequest request, final LongSupplier nanoClock) {
    this.request = request;
    this.nanoClock = nanoClock;
    this.startedAt = nanoClock.getAsLong();
    this.laterStarts =
        request.starts().entrySet().stream()
            .collect(
                groupingBy(
                    Map.Entry::getValue,
                    HashMap::new,
                    mapping(Map.Entry::getKey, toCollection(LinkedHashSet::new))));
    this.frontier = Set.of();
  }

  static WalkProgress startingAt(final WalkRequest request, final LongSupplier nanoClock) {
    final WalkProgress progress = new WalkProgress(request, nanoClock);
    progress.nodes.putAll(request.visibility().among(request.starts().keySet()).visible());
    progress.frontier = progress.withStartsAt(0, Set.of());
    return progress;
  }

  /** {@code reached} and the starts that count from this depth, unless they were reached before. */
  private Set<Integer> withStartsAt(final int startDepth, final Set<Integer> reached) {
    final Set<Integer> next = new LinkedHashSet<>(reached);
    final Set<Integer> starts = laterStarts.remove(startDepth);
    if (starts != null) {
      starts.stream()
          .filter(start -> depths.putIfAbsent(start, startDepth) == null)
          .forEach(next::add);
    }
    return next;
  }

  boolean canGoDeeper(final LargeWalks.Turn turn) {
    final boolean goesOn = !frontier.isEmpty() || !laterStarts.isEmpty();
    final boolean more = truncation == null && goesOn && depth < request.maxDepth();
    if (more && isOutOfTime()) {
      truncation = LineageTruncation.TIME_LIMIT;
    } else if (more && isLarge() && !turnOf(turn)) {
      truncation = LineageTruncation.BUSY;
    }
    return more && truncation == null;
  }

  private boolean isLarge() {
    return depths.size() > LARGE_NODES || edges.size() > LARGE_EDGES;
  }

  // Waiting for others is not the walk's own time.
  private boolean turnOf(final LargeWalks.Turn turn) {
    final long asked = nanoClock.getAsLong();
    final boolean taken = turn.take(request.budget().maxTime());
    startedAt += nanoClock.getAsLong() - asked;
    return taken;
  }

  // Only from the start: the edges a pipeline runs are one hop from it.
  private boolean carriesEdges() {
    return depth == 0 && !request.carried().isEmpty();
  }

  /** The edges of this hop: those read, and at first those the starting pipelines run. */
  List<LineageEdge> withCarried(final List<LineageEdge> read) {
    return carriesEdges()
        ? Stream.concat(request.carried().stream(), read.stream()).distinct().toList()
        : read;
  }

  Collection<Integer> frontier() {
    return frontier;
  }

  /** One more than may be kept, so a full answer shows that the limit was passed. */
  int edgesLeft() {
    return request.budget().maxEdges() - edgesRead + 1;
  }

  /** The nodes these edges get to that the walk has not reached before. */
  Set<Integer> unseenIn(final List<LineageEdge> hop) {
    final Set<Integer> unseen = new LinkedHashSet<>();
    hop.stream()
        .filter(request.edges()::follows)
        .map(edge -> edge.far(direction()))
        .filter(node -> !depths.containsKey(node))
        .forEach(unseen::add);
    return unseen;
  }

  void addHop(final List<LineageEdge> hop, final Seen seen) {
    depth++;
    edgesRead += hop.size();
    hidden += seen.hidden();
    final Set<Integer> reached = reachedBy(hop, seen);
    final Set<Integer> left = new HashSet<>();
    for (final LineageEdge edge : hop) {
      final int far = edge.far(direction());
      if (request.edges().follows(edge) && (depths.containsKey(far) || reached.contains(far))) {
        edges.add(edge);
        left.add(edge.near(direction()));
      }
    }
    frontier.stream().filter(node -> !left.contains(node)).forEach(ends::add);
    frontier = withStartsAt(depth, arrive(reached, seen));
    if (edgesRead > request.budget().maxEdges()) {
      truncation = LineageTruncation.EDGE_LIMIT;
    }
  }

  Walk toWalk() {
    return new Walk(
        direction(), depths, nodes, edges, ends, hidden, Optional.ofNullable(truncation));
  }

  private Set<Integer> reachedBy(final List<LineageEdge> hop, final Seen seen) {
    final int room = Math.max(0, request.budget().maxNodes() - depths.size());
    final Set<Integer> found = unseenIn(hop);
    found.retainAll(seen.visible().keySet());
    if (found.size() > room) {
      truncation = LineageTruncation.NODE_LIMIT;
    }
    return found.stream().limit(room).collect(toCollection(LinkedHashSet::new));
  }

  private Set<Integer> arrive(final Set<Integer> reached, final Seen seen) {
    final Set<Integer> next = new LinkedHashSet<>();
    for (final Integer node : reached) {
      final LineageNode asset = seen.visible().get(node);
      depths.put(node, depth);
      nodes.put(node, asset);
      if (!request.boundary().test(asset)) {
        next.add(node);
      }
    }
    return next;
  }

  private boolean isOutOfTime() {
    return nanoClock.getAsLong() - startedAt > request.budget().maxTime().toNanos();
  }

  private LineageDirection direction() {
    return request.direction();
  }
}
