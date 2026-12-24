package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.Walk;
import org.openmetadata.service.lineage.read.WalkRequest;
import org.openmetadata.service.lineage.read.WalkVisibility;

/**
 * Answers the lineage endpoints from the lineage tables. What a caller may not see is left out by
 * the walk itself, so nothing is cut from an answer afterwards.
 *
 * <p>The shape and the paging of the answers are those the endpoints have always had. Counts differ
 * in one way: an asset that can be reached over a short and a long way counts once, at its
 * shallowest depth.
 */
public final class TableLineageGraph {
  private final LineageReads reads;
  private final LineageDocuments documents;
  private final LineageGraphView view;

  public TableLineageGraph(final LineageReads reads, final LineageDocuments documents) {
    this.reads = reads;
    this.documents = documents;
    this.view = new LineageGraphView(reads.details(), documents);
  }

  /** The graph around an asset, a page of neighbours at a time. */
  public SearchLineageResult graph(
      final SearchLineageRequest request, final WalkVisibility visibility) throws IOException {
    final LineageNode root = rootOf(request.getRootId(), request.getEntityType(), request.getFqn());
    final DrawnLineage drawn =
        AbstractLineageGraphBuilder.isFilteredPage(request)
            ? filteredPages(request, root, visibility)
            : drawPages(request, root, visibility);
    reads.requireRoomFor(drawn.edgeKeys());
    final SearchLineageResult result = view.of(drawn, fieldsOf(request), visibility);
    return nullOrEmpty(request.getColumnFilter())
        ? result
        : documents.filterColumns(result, request);
  }

  private DrawnLineage filteredPages(
      final SearchLineageRequest request, final LineageNode root, final WalkVisibility visibility)
      throws IOException {
    final Question question =
        new Question(
            root,
            EdgeFilter.seenBetween(request.getStartTime(), request.getEndTime()),
            null,
            visibility);
    final List<Walk> walks =
        directionsOf(request).stream()
            .map(direction -> walk(question, direction, depthOf(request, direction)))
            .toList();
    return new FilteredLineageDrawing(reads.edges(), documents, request)
        .draw(root, walks, reads.budget().maxEdges());
  }

  private DrawnLineage drawPages(
      final SearchLineageRequest request, final LineageNode root, final WalkVisibility visibility)
      throws IOException {
    final DrawnLineage drawn = new DrawnLineage();
    drawn.show(root, 0);
    final PagedLineageWalk walk =
        new PagedLineageWalk(reads.edges(), documents, visibility, request, drawn, reads.budget());
    for (final LineageDirection direction : directionsOf(request)) {
      drawn.count(root.nodeKey(), direction, 0);
      final List<LineageNode> start = startOf(root, direction, visibility);
      start.forEach(node -> drawn.show(node, 0));
      walk.walk(keysOf(start), direction, depthOf(request, direction));
    }
    return drawn;
  }

  /**
   * Where a walk starts: at the root, and upstream of a pipeline also at the assets it writes, which
   * are shown beside it, because their parents are what it reads.
   */
  private List<LineageNode> startOf(
      final LineageNode root, final LineageDirection direction, final WalkVisibility visibility) {
    final List<LineageNode> start = new ArrayList<>(List.of(root));
    if (direction == LineageDirection.UPSTREAM && isConnectedVia(root.entityType())) {
      start.addAll(visibility.visible(reads.runBy(root).stream().map(LineageEdge::toKey).toList()));
    }
    return start;
  }

  private static List<Integer> keysOf(final List<LineageNode> nodes) {
    return nodes.stream().map(LineageNode::nodeKey).toList();
  }

  /** How many assets lie at each depth, in the numbering the endpoint has always used. */
  public LineagePaginationInfo counts(
      final SearchLineageRequest request, final WalkVisibility visibility) throws IOException {
    final Question question =
        new Question(
            rootOf(request.getRootId(), request.getEntityType(), request.getFqn()),
            EdgeFilter.seenBetween(request.getStartTime(), request.getEndTime()),
            request.getQueryFilter(),
            visibility);
    return AbstractLineageGraphBuilder.buildPaginationInfo(
        countsWithin(
            question, LineageDirection.UPSTREAM, depthOf(request, LineageDirection.UPSTREAM)),
        countsWithin(
            question, LineageDirection.DOWNSTREAM, depthOf(request, LineageDirection.DOWNSTREAM)));
  }

  /** What one request asks of either direction. */
  private record Question(
      LineageNode root, EdgeFilter window, String queryFilter, WalkVisibility visibility) {
    boolean filtersAssets() {
      return LineageFilterClassifier.classify(queryFilter).hasNodeLevelFilters();
    }
  }

  private Map<Integer, Integer> countsWithin(
      final Question question, final LineageDirection direction, final int depth)
      throws IOException {
    final Map<Integer, Integer> counts = new LinkedHashMap<>(Map.of(0, 1));
    if (depth > 0) {
      final Walk walk = walk(question, direction, depth);
      final Map<Integer, Integer> found = countByDepth(answering(question, walk), walk);
      counts.putAll(question.filtersAssets() ? found : renumbered(found, direction, depth));
    }
    return counts;
  }

  /**
   * Without a filter on assets the endpoint numbers the first hop upstream 0 rather than 1, and
   * counts one hop less downstream than it was asked for. Its callers allow for both.
   */
  private static Map<Integer, Integer> renumbered(
      final Map<Integer, Integer> byDepth, final LineageDirection direction, final int depth) {
    final boolean upstream = direction == LineageDirection.UPSTREAM;
    return byDepth.entrySet().stream()
        .filter(count -> upstream || count.getKey() < depth)
        .collect(
            Collectors.toMap(
                count -> upstream ? count.getKey() - 1 : count.getKey(), Map.Entry::getValue));
  }

  /** One page of the assets around another, nearest first, with the edges between them. */
  public SearchLineageResult page(
      final EntityCountLineageRequest request, final WalkVisibility visibility) throws IOException {
    final Question question =
        new Question(
            rootOf(request.getRootId(), request.getEntityType(), request.getFqn()),
            EdgeFilter.seenBetween(request.getStartTime(), request.getEndTime()),
            request.getQueryFilter(),
            visibility);
    final Walk walk =
        walk(question, request.getDirection(), depthOf(request, question.filtersAssets()));
    final List<Integer> answer = answering(question, walk);
    final List<Integer> page = pageOf(answer, walk, request.getFrom(), request.getSize());
    final Set<Integer> linked =
        new HashSet<>(request.getNodeDepth() == null || question.filtersAssets() ? page : answer);
    final SearchLineageResult result =
        view.of(
            drawPage(walk, question.root(), page, linked),
            request.getIncludeSourceFields(),
            visibility);
    if (Boolean.TRUE.equals(request.getIncludePaginationInfo())) {
      result.setPaginationInfo(pageCounts(question, request, countByDepth(answer, walk)));
    }
    AbstractLineageGraphBuilder.replaceTagsWithEntityLevelTags(result);
    return nullOrEmpty(request.getColumnFilter())
        ? result
        : documents.filterColumns(result, AbstractLineageGraphBuilder.asSearchRequest(request));
  }

  private static List<Integer> pageOf(
      final List<Integer> nodes, final Walk walk, final int from, final int size) {
    return nodes.stream()
        .sorted(
            Comparator.comparing(walk::depthOf).thenComparing(node -> walk.nodes().get(node).fqn()))
        .skip(from)
        .limit(size)
        .toList();
  }

  private static DrawnLineage drawPage(
      final Walk walk,
      final LineageNode root,
      final List<Integer> page,
      final Set<Integer> linked) {
    final boolean upstream = walk.direction() == LineageDirection.UPSTREAM;
    final DrawnLineage drawn = new DrawnLineage();
    drawn.leaveOut(walk.hidden(), walk.truncation().orElse(null));
    drawn.show(root, 0);
    page.forEach(
        node ->
            drawn.show(
                walk.nodes().get(node), upstream ? -walk.depthOf(node) : walk.depthOf(node)));
    linked.forEach(node -> drawn.name(walk.nodes().get(node)));
    walk.edges().stream()
        .filter(edge -> drawn.depths().containsKey(edge.toKey()))
        .filter(edge -> edge.fromKey() == root.nodeKey() || linked.contains(edge.fromKey()))
        .forEach(edge -> drawn.draw(edge, walk.direction()));
    return drawn;
  }

  private LineagePaginationInfo pageCounts(
      final Question question,
      final EntityCountLineageRequest request,
      final Map<Integer, Integer> counted)
      throws IOException {
    final Map<LineageDirection, Map<Integer, Integer>> counts =
        new EnumMap<>(LineageDirection.class);
    for (final LineageDirection direction : LineageDirection.values()) {
      final int depth = SearchLineagePermissionFilter.requestedDepth(request, direction);
      final boolean known = direction == request.getDirection();
      counts.put(direction, countsWithin(question, direction, known ? 0 : depth));
      if (known && depth > 0) {
        counts.get(direction).putAll(counted);
      }
    }
    return AbstractLineageGraphBuilder.buildPaginationInfo(
        counts.get(LineageDirection.UPSTREAM), counts.get(LineageDirection.DOWNSTREAM));
  }

  private Walk walk(final Question question, final LineageDirection direction, final int depth) {
    return reads.walk(
        WalkRequest.from(keysOf(startOf(question.root(), direction, question.visibility())))
            .direction(direction)
            .maxDepth(depth)
            .edges(question.window())
            .visibility(question.visibility())
            .budget(reads.budget())
            .build());
  }

  /** The assets behind the root that the request's filter matches. */
  private List<Integer> answering(final Question question, final Walk walk) throws IOException {
    final Map<UUID, Integer> behind =
        walk.depths().entrySet().stream()
            .filter(node -> node.getValue() > 0)
            .collect(
                Collectors.toMap(
                    node -> walk.nodes().get(node.getKey()).entityId(), Map.Entry::getKey));
    return nullOrEmpty(question.queryFilter()) || behind.isEmpty()
        ? List.copyOf(behind.values())
        : documents.matching(behind.keySet(), question.queryFilter()).stream()
            .map(behind::get)
            .toList();
  }

  private static Map<Integer, Integer> countByDepth(final List<Integer> nodes, final Walk walk) {
    return nodes.stream().collect(Collectors.toMap(walk::depthOf, node -> 1, Integer::sum));
  }

  private LineageNode rootOf(final UUID id, final String type, final String fqn) {
    final EntityReference named =
        new EntityReference().withId(id).withType(type).withFullyQualifiedName(fqn);
    return reads.nodeOf(
        id == null ? Entity.getEntityReferenceByName(type, fqn, Include.ALL) : named);
  }

  // Empty asks search for every field.
  private static Set<String> fieldsOf(final SearchLineageRequest request) {
    return request.getIncludeSourceFields() == null ? Set.of() : request.getIncludeSourceFields();
  }

  private static List<LineageDirection> directionsOf(final SearchLineageRequest request) {
    return request.getDirection() == null
        ? Stream.of(LineageDirection.values())
            .filter(direction -> depthOf(request, direction) > 0)
            .toList()
        : List.of(request.getDirection());
  }

  private static int depthOf(final SearchLineageRequest request, final LineageDirection direction) {
    final Integer depth =
        direction == LineageDirection.UPSTREAM
            ? request.getUpstreamDepth()
            : request.getDownstreamDepth();
    return depth == null ? 0 : depth;
  }

  private static int depthOf(final EntityCountLineageRequest request, final boolean filtered) {
    return request.getNodeDepth() == null || filtered
        ? AbstractLineageGraphBuilder.traversalDepth(request.getNodeDepth(), request.getMaxDepth())
        : Math.max(0, request.getNodeDepth());
  }
}
