package org.openmetadata.service.search.lineage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;

/**
 * The page of a filtered lineage graph, cut from a walk of the whole graph.
 *
 * <p>A node is kept when it matches the filter or lies on any path from the root to a match that
 * never steps back toward the root: a match can be reached from it by following the walk's edges
 * that stay on its level or move away from the root. A node's children are its
 * kept neighbours one level further from the root, in name order. A page shows the children of one
 * node, the root for the graph's first page, by {@code from} and {@code size}; every deeper level
 * shows at most {@code size} children of the nodes shown above it. Each node reports how many kept
 * children it has, so a client pages the rest of them by asking for that node's children out of the
 * same walk, with {@code from} set to the children it already shows. For that count to hold, a page
 * links each parent only to the children shown under it, always its first children in name order.
 * Every other edge the walk followed between two kept nodes, such as one between nodes of the same
 * level or one on a second, longer path to a match, is a cross link: drawn, but not counted when
 * paging.
 * See ADR:2026-12-10-lineage-graph-filters-apply-before-the-page-is-cut.
 */
public final class FilteredLineagePage {

  private final Map<String, Integer> depthByFqn;
  private final Map<String, SortedSet<String>> downstreamChildren;
  private final Map<String, SortedSet<String>> upstreamChildren;
  private final Set<String> kept;
  private final Set<String> walkedEdges;

  private FilteredLineagePage(
      Map<String, Integer> depthByFqn,
      Map<String, SortedSet<String>> downstreamChildren,
      Map<String, SortedSet<String>> upstreamChildren,
      Set<String> kept,
      Set<String> walkedEdges) {
    this.depthByFqn = depthByFqn;
    this.downstreamChildren = downstreamChildren;
    this.upstreamChildren = upstreamChildren;
    this.kept = kept;
    this.walkedEdges = walkedEdges;
  }

  /**
   * Builds the kept graph from a walk. Downstream nodes have positive depths and upstream nodes
   * negative ones; an edge counts as a parent-child link only when it moves one level away from
   * the root, so edges between nodes of the same level never make a node its own ancestor.
   */
  public static FilteredLineagePage of(
      SearchLineageResult walk, String rootFqn, Set<String> matchingFqns) {
    Map<String, Integer> depthByFqn = depths(walk, rootFqn);
    Comparator<String> childOrder = childOrder();
    Map<String, SortedSet<String>> downstream = new HashMap<>();
    Map<String, SortedSet<String>> upstream = new HashMap<>();
    for (EsLineageData edge : edges(walk.getDownstreamEdges())) {
      link(downstream, depthByFqn, fromFqn(edge), toFqn(edge), 1, childOrder);
    }
    for (EsLineageData edge : edges(walk.getUpstreamEdges())) {
      link(upstream, depthByFqn, toFqn(edge), fromFqn(edge), -1, childOrder);
    }
    adoptOrphans(rootFqn, depthByFqn, downstream, upstream, childOrder);
    Map<String, Set<String>> carried = endsOfEdgesTheRootCarries(walk, rootFqn);
    Map<String, Set<String>> closerToRoot = closerToRoot(walk, depthByFqn, downstream, upstream);
    Set<String> kept = kept(rootFqn, matchingFqns, closerToRoot, carried);
    retainKept(downstream, kept);
    retainKept(upstream, kept);
    return new FilteredLineagePage(depthByFqn, downstream, upstream, kept, walkedEdges(walk));
  }

  /**
   * A page of {@code parentFqn}'s children, {@code from} and {@code size} over them, with the levels
   * below them: the nodes to show, the parent first, with their depths from the root, and the
   * parent-child links to draw. Paging the root's children gives the graph's first page; paging
   * another node's gives the rest of the children its count promised. A node the filter did not
   * keep has no page.
   */
  public Selection select(String parentFqn, int from, int size) {
    Selection selection = new Selection(new LinkedHashMap<>(), new HashSet<>(), false);
    if (kept.contains(parentFqn)) {
      selection.shown().put(parentFqn, depthByFqn.get(parentFqn));
      addLevels(selection, downstreamChildren, parentFqn, from, size);
      addLevels(selection, upstreamChildren, parentFqn, from, size);
    }
    return selection;
  }

  /**
   * Every node the filter keeps, with its depth, and every edge between two of them: the filtered
   * lineage as a whole, for a caller that does not page a graph, such as an export.
   */
  public Selection all() {
    Map<String, Integer> shown = new LinkedHashMap<>();
    kept.forEach(fqn -> shown.put(fqn, depthByFqn.get(fqn)));
    return new Selection(shown, Set.of(), true);
  }

  /**
   * The nodes shown with their depths, and which edges between them to draw. A page links each
   * parent to the children shown under it, always its first children in name order, so the number
   * of a parent's links is where the next page of its children starts. The whole filtered lineage
   * draws every edge between two shown nodes.
   */
  public record Selection(Map<String, Integer> shown, Set<String> links, boolean everyEdge) {
    public boolean isLink(String parent, String child) {
      boolean bothShown = shown.containsKey(parent) && shown.containsKey(child);
      return everyEdge ? bothShown : links.contains(linkKey(parent, child));
    }
  }

  private static String linkKey(String parent, String child) {
    return parent + "\n" + child;
  }

  /**
   * Whether the edge from {@code fromFqn} to {@code toFqn}, in the direction data flows, is a cross
   * link: the walk followed it, both ends are kept, and it is not an edge from a parent to one of
   * its children, which a page draws only as a link it counts. An edge the walk did not follow,
   * such as one between two nodes of its last level, is not drawn, as on the unfiltered graph.
   */
  public boolean isCrossLink(String fromFqn, String toFqn) {
    boolean bothKept = kept.contains(fromFqn) && kept.contains(toFqn) && !fromFqn.equals(toFqn);
    boolean parentToChild =
        childrenOf(downstreamChildren, fromFqn).contains(toFqn)
            || childrenOf(upstreamChildren, toFqn).contains(fromFqn);
    return bothKept && !parentToChild && walkedEdges.contains(linkKey(fromFqn, toFqn));
  }

  private static Set<String> walkedEdges(SearchLineageResult walk) {
    Set<String> walked = new HashSet<>();
    List<EsLineageData> all = new ArrayList<>(edges(walk.getUpstreamEdges()));
    all.addAll(edges(walk.getDownstreamEdges()));
    all.forEach(edge -> walked.add(linkKey(fromFqn(edge), toFqn(edge))));
    return walked;
  }

  public int downstreamCount(String fqn) {
    return downstreamCount(fqn, null);
  }

  public int upstreamCount(String fqn) {
    return upstreamCount(fqn, null);
  }

  int downstreamCount(String fqn, Set<String> visible) {
    return countChildren(downstreamChildren.get(fqn), visible);
  }

  int upstreamCount(String fqn, Set<String> visible) {
    return countChildren(upstreamChildren.get(fqn), visible);
  }

  private static int countChildren(Set<String> children, Set<String> visible) {
    int count = 0;
    if (children != null) {
      count =
          visible == null
              ? children.size()
              : (int) children.stream().filter(visible::contains).count();
    }
    return count;
  }

  private void addLevels(
      Selection selection,
      Map<String, SortedSet<String>> childrenByParent,
      String parentFqn,
      int from,
      int size) {
    List<String> level = page(childrenOf(childrenByParent, parentFqn), from, size);
    level.forEach(child -> selection.links().add(linkKey(parentFqn, child)));
    while (!level.isEmpty()) {
      level.forEach(fqn -> selection.shown().putIfAbsent(fqn, depthByFqn.get(fqn)));
      level = nextLevel(level, childrenByParent, selection, size);
    }
  }

  /**
   * The next level: each parent's children in name order, until {@code size} new nodes are taken.
   * A child already shown is linked without taking a place, so each parent's links stay its first
   * children.
   */
  private static List<String> nextLevel(
      List<String> level,
      Map<String, SortedSet<String>> childrenByParent,
      Selection selection,
      int size) {
    Set<String> next = new LinkedHashSet<>();
    for (String parent : level) {
      for (String child : childrenOf(childrenByParent, parent)) {
        boolean known = selection.shown().containsKey(child) || next.contains(child);
        if (!known && next.size() >= size) {
          break;
        }
        if (!known) {
          next.add(child);
        }
        selection.links().add(linkKey(parent, child));
      }
    }
    return new ArrayList<>(next);
  }

  private static List<String> page(SortedSet<String> children, int from, int size) {
    return children.stream().skip(from).limit(size).toList();
  }

  private static SortedSet<String> childrenOf(
      Map<String, SortedSet<String>> childrenByParent, String parent) {
    return childrenByParent.getOrDefault(parent, new TreeSet<>());
  }

  /**
   * Children in the order every unfiltered page uses
   * (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order). Each key is
   * computed once per page, as it parses and hashes the FQN; the map lives only as long as the
   * walk, whose size the search caps.
   */
  private static Comparator<String> childOrder() {
    Map<String, String> keyByFqn = new HashMap<>();
    return Comparator.comparing(
        (String fqn) ->
            keyByFqn.computeIfAbsent(
                fqn, key -> AbstractLineageGraphBuilder.childSortKey(key, null)));
  }

  private static Map<String, Integer> depths(SearchLineageResult walk, String rootFqn) {
    Map<String, Integer> depthByFqn = new HashMap<>();
    if (walk.getNodes() != null) {
      for (Map.Entry<String, NodeInformation> entry : walk.getNodes().entrySet()) {
        Integer depth = entry.getValue().getNodeDepth();
        depthByFqn.put(entry.getKey(), depth == null ? 0 : depth);
      }
    }
    depthByFqn.put(rootFqn, 0);
    return depthByFqn;
  }

  private static void link(
      Map<String, SortedSet<String>> childrenByParent,
      Map<String, Integer> depthByFqn,
      String parent,
      String child,
      int step,
      Comparator<String> childOrder) {
    Integer parentDepth = depthByFqn.get(parent);
    Integer childDepth = depthByFqn.get(child);
    boolean awayFromRoot =
        parentDepth != null
            && childDepth != null
            && childDepth == parentDepth + step
            && Integer.signum(childDepth) == step;
    if (awayFromRoot) {
      childrenByParent.computeIfAbsent(parent, k -> new TreeSet<>(childOrder)).add(child);
    }
  }

  /**
   * A walk rooted on a pipeline or stored procedure reaches its first nodes through edges that only
   * name the root as their pipeline, so no edge links them to it: the tables its edges write sit at
   * depth 0 upstream, and a first-level node may have no parent edge. Those hang off the root.
   */
  private static void adoptOrphans(
      String rootFqn,
      Map<String, Integer> depthByFqn,
      Map<String, SortedSet<String>> downstream,
      Map<String, SortedSet<String>> upstream,
      Comparator<String> childOrder) {
    Set<String> withDownstreamParent = new HashSet<>();
    Set<String> withUpstreamParent = new HashSet<>();
    downstream.values().forEach(withDownstreamParent::addAll);
    upstream.values().forEach(withUpstreamParent::addAll);
    depthByFqn.forEach(
        (fqn, depth) -> {
          boolean upstreamOrphan = (depth == 0 || depth == -1) && !withUpstreamParent.contains(fqn);
          boolean downstreamOrphan = depth == 1 && !withDownstreamParent.contains(fqn);
          if (!fqn.equals(rootFqn) && upstreamOrphan) {
            upstream.computeIfAbsent(rootFqn, k -> new TreeSet<>(childOrder)).add(fqn);
          }
          if (downstreamOrphan) {
            downstream.computeIfAbsent(rootFqn, k -> new TreeSet<>(childOrder)).add(fqn);
          }
        });
  }

  /**
   * A node is kept when a match can be reached from it without stepping back toward the root: it
   * lies on some path from the root to the match, the shortest or a longer one. A pipeline or stored
   * procedure root reaches its first nodes only through the edges it carries, and an edge is drawn
   * only between two shown nodes, so a node kept at one end of such an edge keeps the other end too:
   * that edge is what connects it to the root.
   */
  private static Set<String> kept(
      String rootFqn,
      Set<String> matchingFqns,
      Map<String, Set<String>> closerToRoot,
      Map<String, Set<String>> carried) {
    Set<String> kept = new HashSet<>();
    kept.add(rootFqn);
    Deque<String> pending = new ArrayDeque<>(matchingFqns);
    while (!pending.isEmpty()) {
      String fqn = pending.pop();
      if (kept.add(fqn)) {
        pending.addAll(closerToRoot.getOrDefault(fqn, Set.of()));
        pending.addAll(carried.getOrDefault(fqn, Set.of()));
      }
    }
    return kept;
  }

  /**
   * For each walked node, the nodes it can be reached from by one edge that does not lead back
   * toward the root: downstream, an edge's source; upstream, the node the edge leads to. An edge
   * between two nodes of the same level counts, so a node on a longer path to a match is found too;
   * an edge back toward the root, as in a cycle, does not, since no path from the root to a match
   * needs it. The links the walk gave the root to the nodes it reaches only through the edges it
   * carries count as well.
   */
  private static Map<String, Set<String>> closerToRoot(
      SearchLineageResult walk,
      Map<String, Integer> depthByFqn,
      Map<String, SortedSet<String>> downstream,
      Map<String, SortedSet<String>> upstream) {
    Map<String, Set<String>> before = new HashMap<>();
    for (EsLineageData edge : edges(walk.getDownstreamEdges())) {
      addUnlessBack(before, depthByFqn, toFqn(edge), fromFqn(edge), 1);
    }
    for (EsLineageData edge : edges(walk.getUpstreamEdges())) {
      addUnlessBack(before, depthByFqn, fromFqn(edge), toFqn(edge), -1);
    }
    downstream.forEach((parent, children) -> children.forEach(c -> addBefore(before, c, parent)));
    upstream.forEach((parent, children) -> children.forEach(c -> addBefore(before, c, parent)));
    return before;
  }

  private static void addBefore(Map<String, Set<String>> before, String fqn, String previous) {
    if (fqn != null && previous != null && !fqn.equals(previous)) {
      before.computeIfAbsent(fqn, k -> new HashSet<>()).add(previous);
    }
  }

  /**
   * Records an edge of one side of the root, {@code step} 1 downstream and -1 upstream, when both
   * ends were walked on that side and {@code fqn} is no closer to the root than {@code previous}.
   */
  private static void addUnlessBack(
      Map<String, Set<String>> before,
      Map<String, Integer> depthByFqn,
      String fqn,
      String previous,
      int step) {
    Integer depth = depthByFqn.get(fqn);
    Integer previousDepth = depthByFqn.get(previous);
    boolean notBack =
        depth != null
            && previousDepth != null
            && Integer.signum(previousDepth) != -step
            && depth * step >= previousDepth * step;
    if (notBack) {
      addBefore(before, fqn, previous);
    }
  }

  /** For each end of an edge the root carries as its pipeline, the other ends of those edges. */
  private static Map<String, Set<String>> endsOfEdgesTheRootCarries(
      SearchLineageResult walk, String rootFqn) {
    Map<String, Set<String>> otherEnds = new HashMap<>();
    List<EsLineageData> all = new ArrayList<>(edges(walk.getUpstreamEdges()));
    all.addAll(edges(walk.getDownstreamEdges()));
    for (EsLineageData edge : all) {
      String from = fromFqn(edge);
      String to = toFqn(edge);
      boolean carried =
          rootFqn.equals(LineageDomainFilter.pipelineFqn(edge.getPipeline()))
              && from != null
              && to != null;
      if (carried) {
        otherEnds.computeIfAbsent(from, k -> new HashSet<>()).add(to);
        otherEnds.computeIfAbsent(to, k -> new HashSet<>()).add(from);
      }
    }
    return otherEnds;
  }

  private static void retainKept(
      Map<String, SortedSet<String>> childrenByParent, Set<String> kept) {
    childrenByParent.values().forEach(children -> children.retainAll(kept));
    childrenByParent.values().removeIf(Set::isEmpty);
    childrenByParent.keySet().retainAll(kept);
  }

  private static List<EsLineageData> edges(Map<String, EsLineageData> edges) {
    return edges == null ? List.of() : new ArrayList<>(edges.values());
  }

  private static String fromFqn(EsLineageData edge) {
    return edge.getFromEntity() == null ? null : edge.getFromEntity().getFullyQualifiedName();
  }

  private static String toFqn(EsLineageData edge) {
    return edge.getToEntity() == null ? null : edge.getToEntity().getFullyQualifiedName();
  }
}
