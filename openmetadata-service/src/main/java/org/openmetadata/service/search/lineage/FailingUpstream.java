package org.openmetadata.service.search.lineage;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.WalkVisibility;

/**
 * Which assets upstream of another have a failing data quality test, and how the fault gets from
 * them to it. An asset the filter leaves out ends its path, and so does one the caller may not see.
 */
final class FailingUpstream {
  private static final String NO_FILTER = "{}";

  /** The assets with a failing test, and every edge between them and the asset that was asked about. */
  record Answer(Set<Map<String, Object>> nodes, Set<EsLineageData> edges) {}

  /** What the walk upstream found: the assets by key, and the edges between them. */
  private record Found(Map<Integer, LineageNode> nodes, List<LineageEdge> edges) {}

  private final LineageReads reads;
  private final LineageDocuments documents;
  private final WalkVisibility visibility;

  FailingUpstream(
      final LineageReads reads, final LineageDocuments documents, final WalkVisibility visibility) {
    this.reads = reads;
    this.documents = documents;
    this.visibility = visibility;
  }

  /** {@code hops} counts the asset itself as the first. */
  Answer of(final LineageNode root, final int hops, final String filter, final Include include)
      throws IOException {
    final Found found = walk(root, hops, filter);
    final Set<LineageNode> failing = failing(found.nodes().values(), include);
    final List<LineageEdge> faultPaths = goingDownFrom(failing, found.edges());
    reads.requireRoomFor(faultPaths.stream().map(LineageEdge::edgeKey).toList());
    return new Answer(documentsOf(failing), view(faultPaths, found.nodes()));
  }

  private Found walk(final LineageNode root, final int hops, final String filter)
      throws IOException {
    final Map<Integer, LineageNode> nodes = new HashMap<>();
    final List<LineageEdge> edges = new ArrayList<>();
    Map<Integer, LineageNode> frontier = matching(Map.of(root.nodeKey(), root), filter);
    for (int hop = 1; !frontier.isEmpty() && hop <= hops && isWithin(nodes, edges); hop++) {
      nodes.putAll(frontier);
      final List<LineageEdge> entering =
          reads
              .edges()
              .expand(frontier.keySet(), LineageDirection.UPSTREAM, reads.budget().maxEdges());
      edges.addAll(entering);
      final Set<Integer> next =
          entering.stream()
              .map(LineageEdge::fromKey)
              .filter(node -> !nodes.containsKey(node))
              .collect(toSet());
      frontier = matching(visibility.among(next).visible(), filter);
    }
    edges.removeIf(edge -> !nodes.containsKey(edge.fromKey()));
    return new Found(nodes, edges);
  }

  private boolean isWithin(final Map<Integer, LineageNode> nodes, final List<LineageEdge> edges) {
    return nodes.size() < reads.budget().maxNodes() && edges.size() < reads.budget().maxEdges();
  }

  private Map<Integer, LineageNode> matching(
      final Map<Integer, LineageNode> nodes, final String filter) throws IOException {
    Map<Integer, LineageNode> matching = nodes;
    if (!nullOrEmpty(filter) && !NO_FILTER.equals(filter) && !nodes.isEmpty()) {
      final Set<UUID> ids =
          documents.matching(nodes.values().stream().map(LineageNode::entityId).toList(), filter);
      matching =
          nodes.values().stream()
              .filter(node -> ids.contains(node.entityId()))
              .collect(toMap(LineageNode::nodeKey, Function.identity()));
    }
    return matching;
  }

  private static Set<LineageNode> failing(
      final Collection<LineageNode> nodes, final Include include) throws IOException {
    final TestCaseRepository testCases =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    final List<String> names = nodes.stream().map(LineageNode::fqn).distinct().toList();
    final Set<String> failing =
        names.isEmpty() ? Set.of() : testCases.getEntitiesWithFailingTests(names, include);
    return nodes.stream().filter(node -> failing.contains(node.fqn())).collect(toSet());
  }

  private static List<LineageEdge> goingDownFrom(
      final Set<LineageNode> failing, final List<LineageEdge> edges) {
    final Map<Integer, List<LineageEdge>> leaving =
        edges.stream().collect(groupingBy(LineageEdge::fromKey));
    final Set<Integer> reached = new HashSet<>();
    final Set<LineageEdge> paths = new LinkedHashSet<>();
    final Deque<Integer> open = new ArrayDeque<>();
    failing.forEach(node -> open.add(node.nodeKey()));
    while (!open.isEmpty()) {
      final int node = open.poll();
      if (reached.add(node)) {
        for (final LineageEdge edge : leaving.getOrDefault(node, List.of())) {
          paths.add(edge);
          open.add(edge.toKey());
        }
      }
    }
    return List.copyOf(paths);
  }

  private Set<Map<String, Object>> documentsOf(final Set<LineageNode> nodes) throws IOException {
    return nodes.isEmpty()
        ? Set.of()
        : Set.copyOf(
            documents
                .documents(nodes.stream().map(LineageNode::entityId).toList(), List.of())
                .values());
  }

  private Set<EsLineageData> view(
      final List<LineageEdge> edges, final Map<Integer, LineageNode> nodes) {
    final Map<Integer, LineageNode> named = new HashMap<>(nodes);
    visibility
        .visible(edges.stream().map(LineageEdge::viaKey).filter(via -> via > 0).distinct().toList())
        .forEach(pipeline -> named.put(pipeline.nodeKey(), pipeline));
    return Set.copyOf(reads.details().view(EdgeDetailsReader.merge(edges), named, true));
  }
}
