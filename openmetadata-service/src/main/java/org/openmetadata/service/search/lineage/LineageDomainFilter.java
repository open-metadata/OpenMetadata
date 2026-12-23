/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.security.policyevaluator.DomainAccessFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Prunes a {@link SearchLineageResult} so a domain-restricted user (one holding the
 * {@code DomainOnlyAccessRole}) only sees lineage nodes within their accessible domains — their own
 * domains, their sub-domains (via domain hierarchy), and domainless entities. Foreign-domain nodes
 * are removed; traversal through them is severed by keeping only nodes reachable from the root
 * through visible nodes, so a user-domain entity that is reachable only via a hidden foreign node
 * does not leak.
 */
public final class LineageDomainFilter {
  private static final String DOMAINS_FIELD = "domains";
  private static final String FQN_FIELD = "fullyQualifiedName";

  private LineageDomainFilter() {}

  public static boolean shouldApply(SubjectContext subjectContext) {
    return DomainAccessFilter.shouldApply(subjectContext);
  }

  /**
   * Prunes a rooted lineage graph to nodes reachable from {@code rootFqn} through visible nodes.
   * When {@code rootFqn} is null/empty (e.g. platform lineage), prunes by visibility only.
   */
  public static SearchLineageResult prune(
      SearchLineageResult result, SubjectContext subjectContext, String rootFqn) {
    if (shouldApply(subjectContext) && result != null && !nullOrEmpty(result.getNodes())) {
      Set<String> visible = visibleNodes(result, subjectContext);
      Set<String> keep =
          nullOrEmpty(rootFqn) ? visible : reachableFromRoot(result, visible, rootFqn);
      result.getNodes().keySet().retainAll(keep);
      retainEdges(result, keep);
    }
    return result;
  }

  /**
   * {@link #prune} for a filtered lineage, decided on {@code wholeLineage}: the nodes the root
   * reaches on the whole lineage it is cut from. A graph page draws only links that walk found, so
   * a node the root reaches through visible nodes on the page itself is settled there, and the
   * walk is asked for only when a visible node is cut off on the page, or a cross link reaches a
   * node on another page, which only the walk can decide. Any other filtered lineage draws edges
   * the walk never followed, so it is always decided on the walk.
   */
  public static SearchLineageResult pruneFilteredPage(
      SearchLineageResult page,
      SubjectContext subjectContext,
      String rootFqn,
      boolean graphPage,
      Supplier<Set<String>> wholeLineage) {
    if (shouldApply(subjectContext) && page != null && !nullOrEmpty(page.getNodes())) {
      boolean settlesOnThePage =
          graphPage && page.getNodes().containsKey(rootFqn) && !reachesOtherPages(page);
      Set<String> visible = settlesOnThePage ? visibleNodes(page, subjectContext) : Set.of();
      Set<String> keep =
          settlesOnThePage ? reachableFromRoot(page, visible, rootFqn) : new HashSet<>();
      if (!settlesOnThePage || !keep.containsAll(visible)) {
        keep.addAll(wholeLineage.get());
      }
      retain(page, keep);
    }
    return page;
  }

  static Set<String> visibleNodes(SearchLineageResult result, SubjectContext subjectContext) {
    Set<String> visible = new HashSet<>();
    for (Map.Entry<String, NodeInformation> entry : result.getNodes().entrySet()) {
      if (subjectContext.hasDomains(nodeDomains(entry.getValue()))) {
        visible.add(entry.getKey());
      }
    }
    return visible;
  }

  /**
   * Visibility-only prune for the data-quality lineage response, which is assembled as a Set of node
   * documents plus a Set of edges rather than a single rooted {@link SearchLineageResult}. Removes
   * nodes outside the user's accessible domains and any edge touching a removed node, closing the
   * same cross-domain leak as {@link #prune} for that endpoint.
   */
  public static void pruneDataQualityLineage(
      Set<Map<String, Object>> nodes, Set<EsLineageData> edges, SubjectContext subjectContext) {
    if (shouldApply(subjectContext) && !nullOrEmpty(nodes)) {
      Set<String> visible = new HashSet<>();
      for (Map<String, Object> node : nodes) {
        Object fqn = node.get(FQN_FIELD);
        if (fqn != null && subjectContext.hasDomains(domainsOf(node))) {
          visible.add(fqn.toString());
        }
      }
      nodes.removeIf(node -> !isNodeVisible(node, visible));
      edges.removeIf(edge -> !edgeKept(edge, visible));
    }
  }

  private static boolean isNodeVisible(Map<String, Object> node, Set<String> visible) {
    Object fqn = node.get(FQN_FIELD);
    return fqn != null && visible.contains(fqn.toString());
  }

  private static List<EntityReference> nodeDomains(NodeInformation node) {
    return domainsOf(node == null ? null : node.getEntity());
  }

  private static List<EntityReference> domainsOf(Map<String, Object> entity) {
    List<EntityReference> domainRefs = new ArrayList<>();
    Object domains = entity == null ? null : entity.get(DOMAINS_FIELD);
    if (domains instanceof List<?> domainList) {
      for (Object domain : domainList) {
        if (domain instanceof Map<?, ?> domainMap && domainMap.get(FQN_FIELD) != null) {
          domainRefs.add(
              new EntityReference().withFullyQualifiedName(domainMap.get(FQN_FIELD).toString()));
        }
      }
    }
    return domainRefs;
  }

  /**
   * {@code candidates} ordered by BFS distance from {@code rootFqn} over {@code result}'s edges;
   * any remaining candidates follow by node depth from the root, then FQN.
   */
  static List<String> bfsOrder(SearchLineageResult result, Set<String> candidates, String rootFqn) {
    List<String> ordered = new ArrayList<>(candidates.size());
    Set<String> visited = new HashSet<>();
    if (rootFqn != null && candidates.contains(rootFqn)) {
      collectBfs(result, candidates, rootFqn, visited, ordered);
    }
    appendUnvisitedByDepth(result, candidates, visited, ordered);
    return ordered;
  }

  private static void collectBfs(
      SearchLineageResult result,
      Set<String> candidates,
      String rootFqn,
      Set<String> visited,
      List<String> ordered) {
    Map<String, Set<String>> adjacency = buildAdjacency(result, candidates);
    Deque<String> queue = new ArrayDeque<>();
    queue.add(rootFqn);
    visited.add(rootFqn);
    ordered.add(rootFqn);
    while (!queue.isEmpty()) {
      List<String> neighbors = new ArrayList<>(adjacency.getOrDefault(queue.poll(), Set.of()));
      neighbors.sort(String::compareTo);
      for (String neighbor : neighbors) {
        if (visited.add(neighbor)) {
          queue.add(neighbor);
          ordered.add(neighbor);
        }
      }
    }
  }

  private static void appendUnvisitedByDepth(
      SearchLineageResult result,
      Set<String> candidates,
      Set<String> visited,
      List<String> ordered) {
    List<String> remaining = new ArrayList<>(candidates.size());
    for (String candidate : candidates) {
      if (!visited.contains(candidate)) {
        remaining.add(candidate);
      }
    }
    remaining.sort(
        Comparator.<String, Integer>comparing(fqn -> absNodeDepth(result, fqn))
            .thenComparing(Comparator.naturalOrder()));
    ordered.addAll(remaining);
  }

  private static int absNodeDepth(SearchLineageResult result, String fqn) {
    NodeInformation node = result.getNodes() == null ? null : result.getNodes().get(fqn);
    Integer depth = node == null ? null : node.getNodeDepth();
    return depth == null ? Integer.MAX_VALUE : Math.abs(depth);
  }

  /** The nodes one edge of {@code result} links to one of {@code nodes}, other than those. */
  static Set<String> neighbours(SearchLineageResult result, Set<String> nodes) {
    Set<String> linked = new HashSet<>();
    Map<String, Set<String>> adjacency = buildAdjacency(result, result.getNodes().keySet());
    for (String node : nodes) {
      linked.addAll(adjacency.getOrDefault(node, Set.of()));
    }
    linked.removeAll(nodes);
    return linked;
  }

  /** The visible nodes reachable from {@code rootFqn} through visible nodes only. */
  static Set<String> reachableFromRoot(
      SearchLineageResult result, Set<String> visible, String rootFqn) {
    Set<String> reachable = new HashSet<>();
    if (visible.contains(rootFqn)) {
      Map<String, Set<String>> adjacency = buildAdjacency(result, visible);
      Deque<String> queue = new ArrayDeque<>();
      queue.add(rootFqn);
      reachable.add(rootFqn);
      while (!queue.isEmpty()) {
        for (String neighbor : adjacency.getOrDefault(queue.poll(), Set.of())) {
          if (reachable.add(neighbor)) {
            queue.add(neighbor);
          }
        }
      }
    }
    return reachable;
  }

  private static Map<String, Set<String>> buildAdjacency(
      SearchLineageResult result, Set<String> visible) {
    Map<String, Set<String>> adjacency = new HashMap<>();
    List<EsLineageData> edges = new ArrayList<>();
    edges.addAll(edgesOf(result.getUpstreamEdges()));
    edges.addAll(edgesOf(result.getDownstreamEdges()));
    edges.addAll(edgesOf(result.getCrossEdges()));
    for (EsLineageData edge : edges) {
      String from = edgeFqn(edge.getFromEntity());
      String to = edgeFqn(edge.getToEntity());
      linkVisibleEndpoints(adjacency, visible, from, to);
      // A pipeline shown as an edge is no end of it, yet its own lineage reaches assets only
      // through the edges it carries, so it links to both ends.
      String pipeline = pipelineFqn(edge.getPipeline());
      linkVisibleEndpoints(adjacency, visible, pipeline, from);
      linkVisibleEndpoints(adjacency, visible, pipeline, to);
    }
    return adjacency;
  }

  /** The FQN of an edge's pipeline reference, or null. */
  static String pipelineFqn(Object pipeline) {
    return pipeline instanceof Map<?, ?> ref && ref.get(FQN_FIELD) != null
        ? ref.get(FQN_FIELD).toString()
        : null;
  }

  private static Collection<EsLineageData> edgesOf(Map<String, EsLineageData> edges) {
    return edges == null ? Collections.emptyList() : edges.values();
  }

  private static void linkVisibleEndpoints(
      Map<String, Set<String>> adjacency, Set<String> visible, String from, String to) {
    if (from != null && to != null && visible.contains(from) && visible.contains(to)) {
      adjacency.computeIfAbsent(from, key -> new HashSet<>()).add(to);
      adjacency.computeIfAbsent(to, key -> new HashSet<>()).add(from);
    }
  }

  /** Keeps only the nodes in {@code keep}, and the edges whose two ends are both kept. */
  public static SearchLineageResult retain(SearchLineageResult result, Set<String> keep) {
    if (result != null && result.getNodes() != null) {
      result.getNodes().keySet().retainAll(keep);
      retainEdges(result, keep);
    }
    return result;
  }

  /** Keeps only the edges whose two ends are both in {@code keep}. */
  static void retainEdges(SearchLineageResult result, Set<String> keep) {
    edgesOf(result.getUpstreamEdges()).removeIf(edge -> !edgeKept(edge, keep));
    edgesOf(result.getDownstreamEdges()).removeIf(edge -> !edgeKept(edge, keep));
    edgesOf(result.getCrossEdges()).removeIf(edge -> !edgeKept(edge, keep));
  }

  /** Whether a cross link of {@code page} has an end on another page. */
  static boolean reachesOtherPages(SearchLineageResult page) {
    return edgesOf(page.getCrossEdges()).stream()
        .anyMatch(
            edge ->
                !page.getNodes().containsKey(edgeFqn(edge.getFromEntity()))
                    || !page.getNodes().containsKey(edgeFqn(edge.getToEntity())));
  }

  private static boolean edgeKept(EsLineageData edge, Set<String> keep) {
    String from = edgeFqn(edge.getFromEntity());
    String to = edgeFqn(edge.getToEntity());
    return from != null && to != null && keep.contains(from) && keep.contains(to);
  }

  static String edgeFqn(RelationshipRef ref) {
    return ref == null ? null : ref.getFullyQualifiedName();
  }
}
