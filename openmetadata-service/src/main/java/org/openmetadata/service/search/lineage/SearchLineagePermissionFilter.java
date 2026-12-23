/*
 *  Copyright 2026 Collate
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

import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.CatalogPrincipal;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Drops search-lineage nodes the caller cannot {@link MetadataOperation#VIEW_BASIC}, and every
 * trace of them in what is returned.
 *
 * <p>Authorizing the lineage root is not enough. Each node is a neighbour's search document, so an
 * unfiltered response hands a caller the name, description, owners and columns of assets their
 * policies hide, and each node's {@code upstreamLineage} names its upstream assets and the SQL
 * between them. So, as {@code LineagePermissionFilter} does for the entity lineage graph:
 *
 * <ul>
 *   <li>nodes the caller cannot view are removed, and so is every node reachable from the root only
 *       through one of them;
 *   <li>edges keep only kept endpoints, and lose a pipeline the caller cannot view;
 *   <li>a kept node's {@code upstreamLineage} follows {@link UpstreamLineageEntries}: only entries
 *       from assets the caller can view, each with its pipeline only if the caller can view it.
 * </ul>
 *
 * <p>The same {@code upstreamLineage} rule applies to search hits, through {@link
 * #filterUpstreamLineage}.
 *
 * <p>Decisions come from {@link ViewPermissionFilter}, which fails closed: anything past the
 * filter's ceiling ({@link #MAX_FILTERED_REFERENCES} unless built with {@link #forWholeLineage}) is
 * hidden unchecked. Nodes are authorized in order of distance from the root, so the ceiling leaves
 * out the farthest ones. Admins see everything.
 * ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view,
 * ADR:2026-12-17-lineage-counts-cover-only-the-assets-the-caller-can-view
 */
@Slf4j
public class SearchLineagePermissionFilter {
  private static final int MAX_FILTERED_REFERENCES = 1000;
  private static final String ID = "id";
  private static final String TYPE = "type";
  private static final String ENTITY_TYPE = "entityType";
  private static final String FQN = "fullyQualifiedName";

  /**
   * The ceiling for a request that covers a whole lineage rather than one page of it, such as the
   * lineage filter options: ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request. The
   * walks that decide counts stop on it ({@link #walkLineage}), and it is at least as many nodes as
   * such a walk reads in one hop ({@link AbstractLineageGraphBuilder#MAX_SEARCH_HITS}), which marks
   * a stopped walk as partial.
   */
  static final int MAX_WHOLE_LINEAGE_REFERENCES = 10000;

  private static final List<LineageDirection> COUNTED_DIRECTIONS =
      List.of(LineageDirection.UPSTREAM, LineageDirection.DOWNSTREAM);

  private final ViewPermissionFilter viewFilter;
  private final int maxReferences;

  public SearchLineagePermissionFilter(Authorizer authorizer) {
    this(new ViewPermissionFilter(authorizer), MAX_FILTERED_REFERENCES);
  }

  SearchLineagePermissionFilter(ViewPermissionFilter viewFilter) {
    this(viewFilter, MAX_FILTERED_REFERENCES);
  }

  private SearchLineagePermissionFilter(ViewPermissionFilter viewFilter, int maxReferences) {
    this.viewFilter = viewFilter;
    this.maxReferences = maxReferences;
  }

  /** A filter for a request that covers a whole lineage within its depths, not one page of it. */
  public static SearchLineagePermissionFilter forWholeLineage(Authorizer authorizer) {
    return forWholeLineage(new ViewPermissionFilter(authorizer));
  }

  /** {@link #forWholeLineage(Authorizer)}, deciding with {@code viewFilter}. */
  static SearchLineagePermissionFilter forWholeLineage(ViewPermissionFilter viewFilter) {
    return new SearchLineagePermissionFilter(viewFilter, MAX_WHOLE_LINEAGE_REFERENCES);
  }

  /**
   * For a lineage read after the request that asked for it, such as an export job, decided as the
   * user who asked.
   */
  public static SearchLineageResult filterFor(
      SubjectContext subjectContext, SearchLineageResult lineage, String rootFqn) {
    return needsFiltering(subjectContext)
        ? new SearchLineagePermissionFilter(Entity.getAuthorizer())
            .filter(securityContextOf(subjectContext), subjectContext, lineage, rootFqn)
        : lineage;
  }

  /**
   * For a lineage searched with {@code request} and read after it, such as an export job, decided
   * as the user who asked. The request covers the whole lineage within its depths, so it is checked
   * up to the whole-lineage ceiling. A filtered lineage is checked against the whole lineage it is
   * cut from, as {@link #filterLineagePage} does.
   */
  public static SearchLineageResult filterLineageFor(
      SubjectContext subjectContext, SearchLineageResult lineage, SearchLineageRequest request) {
    SearchLineageResult view = lineage;
    if (needsFiltering(subjectContext)) {
      SearchLineagePermissionFilter filter = forWholeLineage(Entity.getAuthorizer());
      SecurityContext securityContext = securityContextOf(subjectContext);
      view =
          AbstractLineageGraphBuilder.isFilteredPage(request)
              ? filter.filterLineagePage(securityContext, subjectContext, lineage, request)
              : filter.filter(securityContext, subjectContext, lineage, request.getFqn());
    }
    return view;
  }

  /**
   * {@link #visibilityOf(SecurityContext, SubjectContext, EntityCountLineageRequest)} for an
   * entity-count page read after its request, such as an export job.
   */
  public static LineageVisibility visibilityFor(
      SubjectContext subjectContext, EntityCountLineageRequest request) {
    return needsFiltering(subjectContext)
        ? forWholeLineage(Entity.getAuthorizer())
            .visibilityOf(securityContextOf(subjectContext), subjectContext, request)
        : LineageVisibility.EVERYTHING;
  }

  /**
   * {@link #filterPage} for an entity-count page read after its request, such as an export job,
   * deciding on the walk {@code visibility} made of the page's direction.
   */
  public static SearchLineageResult filterPageFor(
      SubjectContext subjectContext,
      SearchLineageResult page,
      EntityCountLineageRequest request,
      LineageVisibility visibility) {
    return needsFiltering(subjectContext)
        ? forWholeLineage(Entity.getAuthorizer())
            .filterPage(
                securityContextOf(subjectContext), subjectContext, page, request, visibility)
        : page;
  }

  /**
   * The data-quality lineage response is a set of node documents and a set of edges rather than a
   * rooted graph, so nodes are kept by visibility alone; edges keep only kept endpoints.
   */
  public static void filterDataQualityLineageFor(
      SubjectContext subjectContext, Set<Map<String, Object>> nodes, Set<EsLineageData> edges) {
    if (needsFiltering(subjectContext) && !nullOrEmpty(nodes)) {
      SearchLineageResult view = filterFor(subjectContext, asLineage(nodes, edges), null);
      refill(nodes, view.getNodes().values().stream().map(NodeInformation::getEntity).toList());
      refill(edges, List.copyOf(view.getUpstreamEdges().values()));
    }
  }

  /**
   * {@code lineage} as the caller may see it, cut in place: the graph cache hands every caller its
   * own copy. {@code rootFqn} is the node the caller asked about, which the caller has already been
   * authorized to view; without one, nodes are kept by visibility alone.
   */
  public SearchLineageResult filter(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult lineage,
      String rootFqn) {
    if (!needsFiltering(subjectContext) || isEmpty(lineage)) {
      return lineage;
    }
    retainOnly(
        securityContext, lineage, reachableThroughViewable(securityContext, lineage, rootFqn));
    return lineage;
  }

  /** Decides the nodes used to count neighbours and filter a depth-based graph page. */
  public LineageVisibility visibilityOfGraph(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult walk,
      String rootFqn) {
    return visibilityOfGraph(securityContext, subjectContext, walk, rootFqn, Set.of());
  }

  /**
   * Decides the nodes used to count neighbours and filter a depth-based graph page. {@code
   * pageNodes}, the nodes of the page the walk counts for, are authorized first and then their
   * neighbours, so the reference ceiling leaves out only nodes the page neither returns nor counts.
   */
  public LineageVisibility visibilityOfGraph(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult walk,
      String rootFqn,
      Set<String> pageNodes) {
    Set<String> candidates = isEmpty(walk) ? Set.of() : graphCandidates(subjectContext, walk);
    Set<String> keep =
        candidates.contains(rootFqn)
            ? reachableThroughViewable(
                securityContext,
                walk,
                rootFqn,
                candidates,
                pageNodes == null ? Set.of() : pageNodes)
            : Set.of();
    return LineageVisibility.forGraph(
        keep, keep.isEmpty() ? Set.of() : idsOf(keep, nodeReferences(walk.getNodes())));
  }

  /** The nodes of a graph walk the caller's domains let them see: all of them for most callers. */
  private static Set<String> graphCandidates(
      SubjectContext subjectContext, SearchLineageResult walk) {
    return LineageDomainFilter.shouldApply(subjectContext)
        ? LineageDomainFilter.visibleNodes(walk, subjectContext)
        : walk.getNodes().keySet();
  }

  public SearchLineageResult filterGraph(
      SecurityContext securityContext, LineageVisibility.Graph graph) {
    SearchLineageResult lineage = graph.result();
    Set<String> keep = graph.visibility().graphNodes();
    if (keep != null && !isEmpty(lineage)) {
      Set<UUID> decidedIds = graph.visibility().decidedIds();
      retainOnly(
          securityContext, lineage, keptWithLinks(securityContext, lineage, keep, decidedIds));
      dropLinksToUndecidedAssets(lineage, decidedIds);
    }
    return lineage;
  }

  /**
   * An entity-count page holds a slice of one depth's nodes, so the node that links one of them to
   * the root can sit on another page. Which nodes the root reaches through nodes the caller can view
   * is decided on the graph the page was cut from, and the page keeps only those of its nodes.
   */
  public SearchLineageResult filterPage(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult page,
      EntityCountLineageRequest request) {
    return filterPage(securityContext, subjectContext, page, request, LineageVisibility.EVERYTHING);
  }

  /**
   * {@link #filterPage(SecurityContext, SubjectContext, SearchLineageResult,
   * EntityCountLineageRequest)} deciding on the walk {@code visibility} already made of the page's
   * direction, when it made one.
   */
  public SearchLineageResult filterPage(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult page,
      EntityCountLineageRequest request,
      LineageVisibility visibility) {
    if (needsFiltering(subjectContext) && !isEmpty(page)) {
      Walk decided = decidedFor(securityContext, subjectContext, request, visibility);
      Set<String> keep = keptWithLinks(securityContext, page, decided.keep(), decided.ids());
      // The caller was authorized to view the root before the page was read.
      keep.add(request.getFqn());
      retainOnly(securityContext, page, keep);
      dropLinksToUndecidedAssets(page, decided.ids());
    }
    return page;
  }

  /**
   * The walk an entity-count page is decided on: the one {@code visibility} made of its direction,
   * or else one made now.
   */
  private Walk decidedFor(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      EntityCountLineageRequest request,
      LineageVisibility visibility) {
    Set<String> walked = visibility.reachableIn(request.getDirection());
    return walked != null
        ? new Walk(walked, visibility.decidedIds(), false)
        : reachableOnWalk(securityContext, subjectContext, wholeGraphRequest(request));
  }

  /**
   * The keys a page {@code lineage} keeps of those {@code decided} holds: its own nodes, as {@link
   * #decidedOn} keeps them, and the decided nodes it does not hold. A page draws links to nodes on
   * other pages (an entity-count page's links to the depth before, a filtered page's cross links),
   * and a link stays when both its ends are kept.
   */
  private Set<String> keptWithLinks(
      SecurityContext securityContext,
      SearchLineageResult lineage,
      Set<String> decided,
      Set<UUID> decidedIds) {
    Set<String> keep = new HashSet<>(decided);
    keep.removeAll(lineage.getNodes().keySet());
    keep.addAll(decidedOn(securityContext, lineage, decided, decidedIds));
    return keep;
  }

  /**
   * Drops the links of {@code lineage} whose end is not the asset decided under its FQN: assets of
   * different types can share an FQN, and only the decided one was checked. An end on the page must
   * be the asset the page holds under that FQN; an end on another page, an asset in {@code
   * decidedIds}.
   */
  private static void dropLinksToUndecidedAssets(
      SearchLineageResult lineage, Set<UUID> decidedIds) {
    Map<String, EntityReference> held = nodeReferences(lineage.getNodes());
    Predicate<EsLineageData> undecided =
        edge ->
            endsAtUndecidedAsset(held, edge.getFromEntity(), decidedIds)
                || endsAtUndecidedAsset(held, edge.getToEntity(), decidedIds);
    removeEdges(lineage.getUpstreamEdges(), undecided);
    removeEdges(lineage.getDownstreamEdges(), undecided);
    removeEdges(lineage.getCrossEdges(), undecided);
  }

  private static void removeEdges(
      Map<String, EsLineageData> edges, Predicate<EsLineageData> removed) {
    if (edges != null) {
      edges.values().removeIf(removed);
    }
  }

  private static boolean endsAtUndecidedAsset(
      Map<String, EntityReference> held, RelationshipRef end, Set<UUID> decidedIds) {
    EntityReference onThePage = end == null ? null : held.get(end.getFullyQualifiedName());
    UUID heldId = onThePage == null ? null : onThePage.getId();
    return end != null
        && (heldId == null ? !decidedIds.contains(end.getId()) : !heldId.equals(end.getId()));
  }

  /**
   * What the caller may see of the lineage an entity-count request reads, which its page is cut
   * from and its counts are taken over: the request's direction within the depth its page walks
   * and, when it asks for pagination info, the other direction within the depth it asks counts
   * for. Admins see everything.
   */
  public LineageVisibility visibilityOf(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      EntityCountLineageRequest request) {
    LineageVisibility visibility = LineageVisibility.EVERYTHING;
    if (needsFiltering(subjectContext)) {
      visibility =
          withOtherDirection(
              securityContext,
              subjectContext,
              withWalk(securityContext, subjectContext, visibility, wholeGraphRequest(request)),
              request);
    }
    return visibility;
  }

  /**
   * {@code visibility} with the direction opposite an entity-count page's walked too, when its
   * pagination info counts that direction.
   */
  private LineageVisibility withOtherDirection(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      LineageVisibility visibility,
      EntityCountLineageRequest request) {
    LineageDirection other =
        request.getDirection() == LineageDirection.UPSTREAM
            ? LineageDirection.DOWNSTREAM
            : LineageDirection.UPSTREAM;
    int otherDepth = requestedDepth(request, other);
    return Boolean.TRUE.equals(request.getIncludePaginationInfo()) && otherDepth > 0
        ? withWalk(
            securityContext,
            subjectContext,
            visibility,
            inDirection(wholeGraphRequest(request), other, otherDepth))
        : visibility;
  }

  /**
   * What the caller may see of the lineage that {@code GET /v1/lineage/getPaginationInfo} counts
   * with {@code counted}: each direction within its depth, walked from its root on the lineage as it
   * is, not narrowed by a node-level filter, as a page is. Admins see everything.
   */
  public LineageVisibility visibilityOf(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageRequest counted) {
    LineageVisibility visibility = LineageVisibility.EVERYTHING;
    if (needsFiltering(subjectContext)) {
      SearchLineageRequest walk =
          JsonUtils.deepCopy(counted, SearchLineageRequest.class)
              .withQueryFilter(
                  LineageFilterClassifier.classify(counted.getQueryFilter())
                      .getStructuralFilterOnly());
      for (LineageDirection direction : COUNTED_DIRECTIONS) {
        visibility = withWalkWithin(securityContext, subjectContext, visibility, walk, direction);
      }
    }
    return visibility;
  }

  /** {@code visibility} with {@code direction} of {@code walk} walked, when it asks for any depth. */
  private LineageVisibility withWalkWithin(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      LineageVisibility visibility,
      SearchLineageRequest walk,
      LineageDirection direction) {
    int depth =
        direction == LineageDirection.UPSTREAM
            ? walk.getUpstreamDepth()
            : walk.getDownstreamDepth();
    return depth > 0
        ? withWalk(securityContext, subjectContext, visibility, inDirection(walk, direction, depth))
        : visibility;
  }

  /**
   * The nodes {@code walk} reaches through nodes the caller can view, the ids of the assets decided
   * under them, and whether it met others.
   */
  private record Walk(Set<String> keep, Set<UUID> ids, boolean hidesNodes) {}

  private LineageVisibility withWalk(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      LineageVisibility visibility,
      SearchLineageRequest walk) {
    Walk walked = reachableOnWalk(securityContext, subjectContext, walk);
    Set<String> reachable = new HashSet<>(walked.keep());
    // The caller was authorized to view the root before the lineage was read.
    reachable.add(walk.getFqn());
    return visibility.with(walk.getDirection(), reachable, walked.hidesNodes(), walked.ids());
  }

  /**
   * Walks {@code request} as the caller's domains let the root reach it, and keeps what the root
   * reaches there through nodes the caller can view. A walk is taken to meet nodes the caller may
   * not see when the caller's domains narrow it (it has already left them out), when it meets a
   * node it does not keep, or when its per-hop limit may have cut it.
   */
  private Walk reachableOnWalk(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageRequest request) {
    SearchLineageRequest walk = asVisibilityWalk(request);
    SearchLineageResult lineage = walkLineage(walk, subjectContext);
    boolean narrowedByDomains = LineageDomainFilter.shouldApply(subjectContext);
    Walk walked = new Walk(new HashSet<>(), Set.of(), narrowedByDomains);
    if (!isEmpty(lineage)) {
      Set<String> walkedNodes = Set.copyOf(lineage.getNodes().keySet());
      Set<String> keep = reachableThroughViewable(securityContext, lineage, walk.getFqn());
      walked =
          new Walk(
              keep,
              idsOf(keep, nodeReferences(lineage.getNodes())),
              narrowedByDomains
                  || reachedHopLimit(walk, walkedNodes)
                  || namesUnfetchedParents(walk, lineage)
                  || countsThroughEdgePipelines(walk, lineage)
                  || !keep.containsAll(walkedNodes));
    }
    return walked;
  }

  /**
   * {@code request} as a walk that decides counts: it reads as many nodes per hop as the count
   * traversals do, so a hop it cuts names more nodes than one page request authorizes, and only
   * the fields deciding needs.
   */
  private static SearchLineageRequest asVisibilityWalk(SearchLineageRequest request) {
    Set<String> fields = new HashSet<>(AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS);
    fields.add(AbstractLineageGraphBuilder.DOMAINS_FQN_FIELD);
    return JsonUtils.deepCopy(request, SearchLineageRequest.class)
        .withLayerFrom(0)
        .withLayerSize(AbstractLineageGraphBuilder.MAX_SEARCH_HITS)
        .withIncludeSourceFields(fields);
  }

  /**
   * Whether {@code lineage}, walked upstream, names a parent within its depth that it holds no node
   * for: an asset the walk could not fetch, such as one soft-deleted or one its structural filter
   * leaves out. Upstream counts count a node's upstream entries, so such a parent would be counted
   * without being decided. Parents of the deepest nodes lie past the depth and are not counted.
   */
  private static boolean namesUnfetchedParents(
      SearchLineageRequest walk, SearchLineageResult lineage) {
    int depth = walk.getUpstreamDepth() == null ? 0 : walk.getUpstreamDepth();
    Map<String, NodeInformation> nodes = lineage.getNodes();
    return edgesOf(lineage.getUpstreamEdges()).stream()
        .anyMatch(
            edge -> {
              NodeInformation child = nodes.get(LineageDomainFilter.edgeFqn(edge.getToEntity()));
              String parent = LineageDomainFilter.edgeFqn(edge.getFromEntity());
              return child != null && depthOf(child) < depth && !nodes.containsKey(parent);
            });
  }

  /**
   * Whether upstream counts of {@code walk} may read lineage it never walked. A pipeline or stored
   * procedure root is counted, at every depth, also through lineage that runs via that depth's nodes
   * as an edge's pipeline, while the walk follows such lineage at the root only. So a pipeline or
   * stored procedure it holds past the root and within its depth, whose own edges the counts read,
   * can bring in lineage nobody decided.
   */
  private static boolean countsThroughEdgePipelines(
      SearchLineageRequest walk, SearchLineageResult lineage) {
    int depth = walk.getUpstreamDepth() == null ? 0 : walk.getUpstreamDepth();
    return Boolean.TRUE.equals(walk.getIsConnectedVia())
        && lineage.getNodes().values().stream()
            .anyMatch(
                node ->
                    depthOf(node) > 0
                        && depthOf(node) < depth
                        && SearchUtils.isConnectedVia(entityTypeOf(node)));
  }

  private static String entityTypeOf(NodeInformation node) {
    return node.getEntity() == null
        ? null
        : Objects.toString(node.getEntity().get(Entity.FIELD_ENTITY_TYPE), null);
  }

  /** How far {@code node} lies from the root; a node with no depth is taken as the root. */
  private static int depthOf(NodeInformation node) {
    return node.getNodeDepth() == null ? 0 : Math.abs(node.getNodeDepth());
  }

  /**
   * Whether {@code walk} holds as many nodes besides its root as it reads in one hop: a hop may
   * have been cut there, leaving nodes the counts read undecided.
   */
  private static boolean reachedHopLimit(SearchLineageRequest walk, Set<String> walkedNodes) {
    int beyondRoot = walkedNodes.size() - (walkedNodes.contains(walk.getFqn()) ? 1 : 0);
    return beyondRoot >= walk.getLayerSize();
  }

  /** {@code walk} in {@code direction} only, within {@code depth}. */
  private static SearchLineageRequest inDirection(
      SearchLineageRequest walk, LineageDirection direction, int depth) {
    boolean upstream = direction == LineageDirection.UPSTREAM;
    return JsonUtils.deepCopy(walk, SearchLineageRequest.class)
        .withDirection(direction)
        .withUpstreamDepth(upstream ? depth : 0)
        .withDownstreamDepth(upstream ? 0 : depth);
  }

  /**
   * The depth an entity-count request counts {@code direction} to, as its pagination info does:
   * the depth it asks for there, or else its page's depth in its own direction and none in the
   * other.
   */
  static int requestedDepth(EntityCountLineageRequest request, LineageDirection direction) {
    Integer requested =
        direction == LineageDirection.UPSTREAM
            ? request.getUpstreamDepth()
            : request.getDownstreamDepth();
    return requested != null ? Math.max(requested, 0) : pageDepthIn(request, direction);
  }

  /** The depth an entity-count page walks in {@code direction}: none in the other direction. */
  private static int pageDepthIn(EntityCountLineageRequest request, LineageDirection direction) {
    return request.getDirection() == direction
        ? AbstractLineageGraphBuilder.readDepth(request.getNodeDepth(), request.getMaxDepth())
        : 0;
  }

  /**
   * The {@code upstreamLineage} of {@code documents} as the caller may see them, cut in place, for
   * documents the caller was already allowed to read, such as one page of search hits. One batched
   * decision covers every document. The caller decides whether this caller's reads are filtered.
   */
  public void filterUpstreamLineage(
      SecurityContext securityContext, List<Map<String, Object>> documents) {
    Map<UUID, EntityReference> referenced = new LinkedHashMap<>();
    documents.forEach(
        document ->
            UpstreamLineageEntries.addReferences(UpstreamLineageEntries.of(document), referenced));
    Set<UUID> viewable = viewableIds(securityContext, referenced.values());
    documents.forEach(document -> UpstreamLineageEntries.retainViewable(document, viewable));
  }

  /**
   * A filtered lineage is decided on the whole lineage it is cut from, walked from the root: the
   * page keeps the nodes the root reaches there through nodes the caller can view, and the links
   * between them, as an entity-count page does. A graph page draws only links the walk found, so a
   * node the root reaches through viewable nodes on the page itself is settled there, and the walk
   * is needed only when a viewable node is cut off on the page, as on a page of a node's children,
   * which leaves the root out, or when a cross link reaches a node on another page. Any other
   * filtered lineage draws every edge between its nodes, some the walk never followed, so it is
   * always decided on the walk.
   */
  public SearchLineageResult filterLineagePage(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult page,
      SearchLineageRequest request) {
    if (needsFiltering(subjectContext) && !isEmpty(page)) {
      Walk decided = decidedForFilteredPage(securityContext, subjectContext, page, request);
      Set<String> keep = keptWithLinks(securityContext, page, decided.keep(), decided.ids());
      // The caller was authorized to view the root before the page was read.
      keep.add(request.getFqn());
      retainOnly(securityContext, page, keep);
      dropLinksToUndecidedAssets(page, decided.ids());
    }
    return page;
  }

  /** The nodes a filtered {@code page} is cut from, and the ids of the assets decided under them. */
  private Walk decidedForFilteredPage(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchLineageResult page,
      SearchLineageRequest request) {
    String rootFqn = request.getFqn();
    boolean settlesOnThePage =
        Boolean.TRUE.equals(request.getGraphPage())
            && isRooted(page, rootFqn)
            && !LineageDomainFilter.reachesOtherPages(page);
    Set<String> viewable =
        settlesOnThePage
            ? visibleNodeKeys(
                securityContext, nodeReferences(page.getNodes()), page, rootFqn, Set.of())
            : Set.of();
    Set<String> keep =
        settlesOnThePage
            ? LineageDomainFilter.reachableFromRoot(page, viewable, rootFqn)
            : new HashSet<>();
    Set<UUID> ids = new HashSet<>(idsOf(keep, nodeReferences(page.getNodes())));
    if (!settlesOnThePage || !keep.containsAll(viewable)) {
      Walk walked = reachableOnTheWalk(securityContext, request, subjectContext);
      keep.addAll(walked.keep());
      ids.addAll(walked.ids());
    }
    keep.add(rootFqn);
    ids.addAll(idsOf(Set.of(rootFqn), nodeReferences(page.getNodes())));
    return new Walk(keep, ids, false);
  }

  private Walk reachableOnTheWalk(
      SecurityContext securityContext,
      SearchLineageRequest request,
      SubjectContext subjectContext) {
    SearchLineageResult wholeLineage = lineageWalkedFor(request, subjectContext);
    Set<String> reachable =
        isEmpty(wholeLineage)
            ? new HashSet<>()
            : reachableThroughViewable(securityContext, wholeLineage, request.getFqn());
    Set<UUID> ids =
        isEmpty(wholeLineage)
            ? Set.of()
            : idsOf(reachable, nodeReferences(wholeLineage.getNodes()));
    return new Walk(reachable, ids, false);
  }

  private static SearchLineageResult lineageWalkedFor(
      SearchLineageRequest page, SubjectContext subjectContext) {
    try {
      return Entity.getSearchRepository().lineageWalkedForPage(page, subjectContext);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The depth-based request for the graph an entity-count page is cut from. */
  static SearchLineageRequest wholeGraphRequest(EntityCountLineageRequest page) {
    int depth = AbstractLineageGraphBuilder.readDepth(page.getNodeDepth(), page.getMaxDepth());
    boolean upstream = page.getDirection() == LineageDirection.UPSTREAM;
    return new SearchLineageRequest()
        .withFqn(page.getFqn())
        .withEntityType(page.getEntityType())
        .withRootId(page.getRootId())
        .withDirection(page.getDirection())
        .withUpstreamDepth(upstream ? depth : 0)
        .withDownstreamDepth(upstream ? 0 : depth)
        // The graph the page is cut from, not narrowed by its node-level filter: what the root
        // reaches through nodes the caller can view is decided on the lineage as it is.
        .withQueryFilter(
            LineageFilterClassifier.classify(page.getQueryFilter()).getStructuralFilterOnly())
        .withIncludeDeleted(page.getIncludeDeleted())
        .withIsConnectedVia(page.getIsConnectedVia())
        .withStartTime(page.getStartTime())
        .withEndTime(page.getEndTime());
  }

  /**
   * {@code walk} as the search walks it, stopping after the hop at which it holds more than {@link
   * #MAX_WHOLE_LINEAGE_REFERENCES} nodes: no ceiling decides more, so nodes read past them would
   * never be decided. Such a walk holds as many nodes past its root as it reads in one hop, so it is
   * already taken as partial ({@link #reachedHopLimit}). A caller limited by domain is left with
   * fewer nodes than the walk reads, so its walk is not stopped.
   */
  private static SearchLineageResult walkLineage(
      SearchLineageRequest walk, SubjectContext subjectContext) {
    try {
      return Entity.getSearchRepository()
          .walkLineage(walk, subjectContext, MAX_WHOLE_LINEAGE_REFERENCES);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static boolean needsFiltering(SubjectContext subjectContext) {
    return subjectContext != null && !subjectContext.isAdmin();
  }

  private static boolean isEmpty(SearchLineageResult lineage) {
    return lineage == null || nullOrEmpty(lineage.getNodes());
  }

  /** The nodes of {@code lineage} its root reaches through nodes the caller can view. */
  private Set<String> reachableThroughViewable(
      SecurityContext securityContext, SearchLineageResult lineage, String rootFqn) {
    return reachableThroughViewable(
        securityContext, lineage, rootFqn, lineage.getNodes().keySet(), Set.of());
  }

  private Set<String> reachableThroughViewable(
      SecurityContext securityContext,
      SearchLineageResult lineage,
      String rootFqn,
      Set<String> candidates,
      Set<String> pageNodes) {
    Map<String, EntityReference> nodeRefs = nodeReferences(lineage.getNodes());
    nodeRefs.keySet().retainAll(candidates);
    Set<String> visible = visibleNodeKeys(securityContext, nodeRefs, lineage, rootFqn, pageNodes);
    return isRooted(lineage, rootFqn)
        ? LineageDomainFilter.reachableFromRoot(lineage, visible, rootFqn)
        : visible;
  }

  /**
   * The keys of {@code lineage} to keep of those {@code decided} holds: a key whose node is an asset
   * decided under it ({@code decidedIds}), or else an asset the caller can view. Assets of different
   * types can share an FQN, so a page searched apart from its walk can hold another asset under a
   * decided key.
   */
  private Set<String> decidedOn(
      SecurityContext securityContext,
      SearchLineageResult lineage,
      Set<String> decided,
      Set<UUID> decidedIds) {
    Map<String, EntityReference> nodeRefs = nodeReferences(lineage.getNodes());
    nodeRefs.keySet().retainAll(decided);
    List<EntityReference> undecided =
        nodeRefs.values().stream().filter(ref -> !decidedIds.contains(ref.getId())).toList();
    Set<UUID> viewable = new HashSet<>(decidedIds);
    viewable.addAll(viewableIds(securityContext, undecided));
    Set<String> keep = new HashSet<>();
    nodeRefs.forEach(
        (key, ref) -> {
          if (viewable.contains(ref.getId())) {
            keep.add(key);
          }
        });
    return keep;
  }

  private void retainOnly(
      SecurityContext securityContext, SearchLineageResult lineage, Set<String> keep) {
    Map<String, EntityReference> nodeRefs = nodeReferences(lineage.getNodes());
    lineage.getNodes().keySet().retainAll(keep);
    LineageDomainFilter.retainEdges(lineage, keep);
    hideUnviewableReferences(securityContext, lineage, idsOf(keep, nodeRefs));
  }

  private record OrderedReferences(List<EntityReference> references, int limit) {}

  private Set<String> visibleNodeKeys(
      SecurityContext securityContext,
      Map<String, EntityReference> nodeRefs,
      SearchLineageResult lineage,
      String rootFqn,
      Set<String> pageNodes) {
    boolean rooted = isRooted(lineage, rootFqn);
    OrderedReferences ordered = orderedReferences(lineage, nodeRefs, rootFqn, rooted, pageNodes);
    Set<UUID> viewable = viewableIds(securityContext, ordered.references(), ordered.limit());
    Set<String> visible = new HashSet<>();
    nodeRefs.forEach(
        (key, ref) -> {
          if (viewable.contains(ref.getId())) {
            visible.add(key);
          }
        });
    if (rooted) {
      visible.add(rootFqn);
    }
    return visible;
  }

  /**
   * The order in which nodes are authorized, and how many are: {@code pageNodes} first, so every
   * node a page returns is decided (up to {@link #MAX_WHOLE_LINEAGE_REFERENCES}); then their
   * neighbours, which their counts are taken over; then the rest by distance from the root, so the
   * ceiling leaves out the farthest nodes.
   */
  private OrderedReferences orderedReferences(
      SearchLineageResult lineage,
      Map<String, EntityReference> nodeRefs,
      String rootFqn,
      boolean rooted,
      Set<String> pageNodes) {
    List<String> ordered = LineageDomainFilter.bfsOrder(lineage, nodeRefs.keySet(), rootFqn);
    if (rooted) {
      ordered.remove(rootFqn);
    }
    Set<String> pageNeighbours =
        pageNodes.isEmpty() ? Set.of() : LineageDomainFilter.neighbours(lineage, pageNodes);
    // A stable sort: each tier keeps the order of distance from the root.
    ordered.sort(Comparator.comparingInt(fqn -> tierOf(fqn, pageNodes, pageNeighbours)));
    int pageSize = (int) ordered.stream().filter(pageNodes::contains).count();
    int limit = Math.min(MAX_WHOLE_LINEAGE_REFERENCES, Math.max(maxReferences, pageSize));
    return new OrderedReferences(ordered.stream().map(nodeRefs::get).toList(), limit);
  }

  /** 0 for a page node, 1 for a neighbour of one, 2 for any other node. */
  private static int tierOf(String fqn, Set<String> pageNodes, Set<String> pageNeighbours) {
    int tier = 2;
    if (pageNodes.contains(fqn)) {
      tier = 0;
    } else if (pageNeighbours.contains(fqn)) {
      tier = 1;
    }
    return tier;
  }

  private static boolean isRooted(SearchLineageResult lineage, String rootFqn) {
    return rootFqn != null && lineage.getNodes().containsKey(rootFqn);
  }

  private static Set<UUID> idsOf(Set<String> keys, Map<String, EntityReference> nodeRefs) {
    return keys.stream()
        .map(nodeRefs::get)
        .filter(Objects::nonNull)
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  /**
   * Edges and {@code upstreamLineage} entries can name assets that are not nodes of this response:
   * a pipeline on an edge, or an upstream asset past the requested depth. Each is authorized like a
   * node; one the caller cannot view is removed.
   */
  private void hideUnviewableReferences(
      SecurityContext securityContext, SearchLineageResult lineage, Set<UUID> keptIds) {
    List<EsLineageData> edges = allEdges(lineage);
    Set<UUID> viewable =
        viewableReferences(securityContext, edges, lineage.getNodes().values(), keptIds);
    edges.stream()
        .filter(edge -> !isViewable(edgePipeline(edge), viewable))
        .forEach(edge -> edge.setPipeline(null));
    lineage
        .getNodes()
        .values()
        .forEach(
            node ->
                UpstreamLineageEntries.retainViewable(
                    node == null ? null : node.getEntity(), viewable));
  }

  private Set<UUID> viewableReferences(
      SecurityContext securityContext,
      List<EsLineageData> edges,
      Collection<NodeInformation> nodes,
      Set<UUID> keptIds) {
    Map<UUID, EntityReference> referenced = new LinkedHashMap<>();
    edges.forEach(edge -> UpstreamLineageEntries.addReference(referenced, edgePipeline(edge)));
    nodes.forEach(
        node -> UpstreamLineageEntries.addReferences(upstreamLineageOf(node), referenced));
    referenced.keySet().removeAll(keptIds);
    Set<UUID> viewable = new HashSet<>(viewableIds(securityContext, referenced.values()));
    viewable.addAll(keptIds);
    return viewable;
  }

  private static EntityReference edgePipeline(EsLineageData edge) {
    return UpstreamLineageEntries.mapRef(edge.getPipeline(), edge.getPipelineEntityType());
  }

  private static List<EsLineageData> allEdges(SearchLineageResult lineage) {
    List<EsLineageData> edges = new ArrayList<>(edgesOf(lineage.getUpstreamEdges()));
    edges.addAll(edgesOf(lineage.getDownstreamEdges()));
    edges.addAll(edgesOf(lineage.getCrossEdges()));
    return edges;
  }

  private static SearchLineageResult asLineage(
      Set<Map<String, Object>> nodes, Set<EsLineageData> edges) {
    Map<String, NodeInformation> nodesByFqn = new HashMap<>();
    for (Map<String, Object> node : nodes) {
      if (node.get(FQN) != null) {
        nodesByFqn.put(node.get(FQN).toString(), new NodeInformation().withEntity(node));
      }
    }
    Map<String, EsLineageData> edgesByKey = new HashMap<>();
    edges.forEach(edge -> edgesByKey.put(String.valueOf(edgesByKey.size()), edge));
    return new SearchLineageResult().withNodes(nodesByFqn).withUpstreamEdges(edgesByKey);
  }

  // Both sets hash their elements by content, which the filter may just have changed, so they are
  // refilled rather than edited in place.
  private static <T> void refill(Set<T> target, List<T> kept) {
    target.clear();
    target.addAll(kept);
  }

  private Set<UUID> viewableIds(
      SecurityContext securityContext, Collection<EntityReference> references) {
    return viewableIds(securityContext, references, maxReferences);
  }

  private Set<UUID> viewableIds(
      SecurityContext securityContext, Collection<EntityReference> references, int limit) {
    List<EntityReference> checkable = new ArrayList<>(references);
    if (checkable.size() > limit) {
      LOG.warn(
          "Search lineage names {} assets; authorizing the first {} and hiding the rest unchecked",
          checkable.size(),
          limit);
      checkable = checkable.subList(0, limit);
    }
    return checkable.isEmpty() ? Set.of() : viewFilter.viewableIds(securityContext, checkable);
  }

  private static boolean isViewable(EntityReference ref, Set<UUID> viewable) {
    return ref == null || viewable.contains(ref.getId());
  }

  private static List<Map<String, Object>> upstreamLineageOf(NodeInformation node) {
    return UpstreamLineageEntries.of(node == null ? null : node.getEntity());
  }

  /** A node the filter cannot identify is not returned: it has no decision. */
  private static Map<String, EntityReference> nodeReferences(Map<String, NodeInformation> nodes) {
    Map<String, EntityReference> refs = new HashMap<>();
    nodes.forEach(
        (key, node) -> {
          Map<String, Object> entity = node == null ? null : node.getEntity();
          Object type = entity == null ? null : entity.getOrDefault(ENTITY_TYPE, entity.get(TYPE));
          EntityReference ref =
              entity == null ? null : UpstreamLineageEntries.reference(entity.get(ID), type);
          if (ref != null) {
            refs.put(key, ref);
          }
        });
    return refs;
  }

  private static Collection<EsLineageData> edgesOf(Map<String, EsLineageData> edges) {
    return edges == null ? List.of() : edges.values();
  }

  private static SecurityContext securityContextOf(SubjectContext subjectContext) {
    return new CatalogSecurityContext(
        new CatalogPrincipal(subjectContext.user().getName(), subjectContext.user().getEmail()),
        "https",
        SecurityContext.BASIC_AUTH,
        new HashSet<>());
  }
}
