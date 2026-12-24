package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_NODE_KEY;
import static org.openmetadata.service.search.SearchUtils.PIPELINE_AS_EDGE_KEY;
import static org.openmetadata.service.search.SearchUtils.buildDirectionToFqnSet;
import static org.openmetadata.service.search.SearchUtils.getLineageDirection;
import static org.openmetadata.service.search.SearchUtils.getRelationshipRef;
import static org.openmetadata.service.search.SearchUtils.getUpstreamLineageListIfExist;
import static org.openmetadata.service.util.LineageUtil.getNodeInformation;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.DepthInfo;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ColumnMetadataCache.EntityDocumentFetcher;
import org.openmetadata.service.search.SearchConstants;
import org.openmetadata.service.search.lineage.LineageFilterClassifier.FilterClassification;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.LineageUtil;

/**
 * Abstract base class for lineage graph builders.
 * Eliminates code duplication between Elasticsearch and OpenSearch implementations.
 * Contains common BFS traversal logic, validation, and utility methods.
 * Implements strategy pattern for adaptive graph processing based on size.
 */
@Slf4j
public abstract class AbstractLineageGraphBuilder implements LineageGraphExecutor {

  /** The search document's id, which is the id of the entity it holds. */
  protected static final String DOCUMENT_ID = "_id";

  /** The field each traversal key matches when the hop starts from the root, by its id. */
  private static final Map<String, String> ROOT_ID_KEYS =
      Map.of(
          FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, DOCUMENT_ID,
          DOWNSTREAM_NODE_KEY, "upstreamLineage.fromEntity.id.keyword",
          PIPELINE_AS_EDGE_KEY, "upstreamLineage.pipeline.id.keyword");

  /**
   * Nodes held across every cached walk. A walk of a ~7,000-node impact analysis is ~3 MB (each
   * node's FQN, depth and entity id), so this holds the recently read lineages of a busy server in
   * ~130 MB.
   */
  private static final long WALK_CACHE_MAX_NODES = 300_000;

  /**
   * Long enough to page and filter one impact analysis without walking it again
   * (ADR:2026-12-22-impact-analysis-counts-each-asset-once-from-one-cached-walk).
   */
  private static final Duration WALK_CACHE_TTL = Duration.ofMinutes(2);

  protected final LineageGraphConfiguration config;
  protected final LineageStrategySelector strategySelector;
  protected final LineageGraphCache cache;

  protected AbstractLineageGraphBuilder() {
    this(LineageGraphConfiguration.fromSettings(), null);
  }

  protected AbstractLineageGraphBuilder(LineageGraphConfiguration config, LineageGraphCache cache) {
    this.config = config;
    this.strategySelector = new LineageStrategySelector(this);
    this.cache = cache != null ? cache : new RedisLineageGraphCache(config);
  }

  protected final Map<String, Object> loadRootEntity(
      final String fqn, final EntityDocumentFetcher fetcher) throws IOException {
    try {
      return fetcher.fetchEntity(fqn);
    } catch (final MissingLineageEntityException e) {
      throw EntityNotFoundException.byName(fqn, e);
    }
  }

  /**
   * The terms one traversal hop searches. The hop from the root matches the root by id, so another
   * entity sharing its FQN never joins the graph
   * (ADR:2026-12-07-search-lineage-roots-resolve-by-type-and-id); later hops match FQN hashes.
   */
  public static Map<String, Set<String>> hopTerms(
      Set<String> directionKeys, Set<String> frontierHashes, UUID rootId) {
    return rootId == null
        ? buildDirectionToFqnSet(directionKeys, frontierHashes)
        : directionKeys.stream()
            .collect(
                Collectors.toMap(
                    AbstractLineageGraphBuilder::rootIdKey, key -> Set.of(rootId.toString())));
  }

  private static String rootIdKey(String directionKey) {
    return Optional.ofNullable(ROOT_ID_KEYS.get(directionKey))
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "No root id field for lineage traversal key " + directionKey));
  }

  /** Whether an upstream edge starts in the frontier: at the root by its id, later by FQN hash. */
  protected static boolean startsInFrontier(
      RelationshipRef fromEntity, Set<String> frontierHashes, UUID rootId) {
    return rootId == null
        ? frontierHashes.contains(fromEntity.getFqnHash())
        : rootId.equals(fromEntity.getId());
  }

  /** The id of a loaded root document, when it carries one. */
  protected static UUID rootIdOf(Map<String, Object> rootDocument) {
    String id = Objects.toString(rootDocument.get("id"), null);
    return id == null ? null : UUID.fromString(id);
  }

  /**
   * Gets the lineage graph performance configuration.
   *
   * @return Configuration instance loaded from database settings
   */
  protected LineageGraphConfiguration getConfig() {
    return config;
  }

  /**
   * Calculates the current depth level in lineage traversal.
   */
  protected int calculateCurrentDepth(SearchLineageRequest lineageRequest, int remainingDepth) {
    if (lineageRequest.getDirection() == null) {
      return 0;
    }

    int configuredMaxDepth =
        lineageRequest.getDirection().equals(LineageDirection.UPSTREAM)
            ? lineageRequest.getUpstreamDepth()
            : lineageRequest.getDownstreamDepth() + 1;

    return configuredMaxDepth - remainingDepth;
  }

  /**
   * Validates layer pagination parameters.
   */
  protected void validateLayerParameters(SearchLineageRequest lineageRequest) {
    if (lineageRequest.getLayerFrom() < 0 || lineageRequest.getLayerSize() < 0) {
      throw new IllegalArgumentException(
          "LayerFrom and LayerSize should be greater than or equal to 0");
    }
  }

  /**
   * Paginates a list using offset and limit.
   */
  protected <T> List<T> paginateList(List<T> list, int from, int size) {
    if (list == null || list.isEmpty() || from >= list.size()) {
      return new ArrayList<>();
    }
    int toIndex = Math.min(from + size, list.size());
    return list.subList(from, toIndex);
  }

  /**
   * Sorts lineage entities by depth and then by fully qualified name for deterministic pagination.
   */
  protected List<String> sortEntityFqnsByDepthThenName(
      List<String> entityFqns, Map<String, Integer> depthByFqn) {
    List<String> sorted = new ArrayList<>(entityFqns);
    sorted.sort(
        Comparator.<String, Integer>comparing(
                fqn -> Math.abs(depthByFqn.getOrDefault(fqn, Integer.MAX_VALUE)))
            .thenComparing(Comparator.naturalOrder()));
    return sorted;
  }

  /**
   * Sorts any lineage payload by depth and then by fully qualified name for deterministic paging.
   */
  protected <T> List<T> sortEntitiesByDepthThenName(
      List<T> entities, ToIntFunction<T> depthExtractor, Function<T, String> fqnExtractor) {
    List<T> sorted = new ArrayList<>(entities);
    sorted.sort(
        Comparator.<T, Integer>comparing(entity -> Math.abs(depthExtractor.applyAsInt(entity)))
            .thenComparing(
                entity -> fqnExtractor.apply(entity), Comparator.nullsLast(String::compareTo)));
    return sorted;
  }

  /**
   * Reports progress for lineage query execution.
   * Delegates to the progress tracker in the context if available.
   */
  protected void trackProgress(LineageQueryContext context, int processedNodes) {
    if (context == null || context.getProgressTracker() == null) {
      return;
    }

    LineageProgressTracker tracker = context.getProgressTracker();
    SearchLineageRequest request = context.getRequest();

    int currentDepth = calculateCurrentDepth(request, 0);
    tracker.reportProgress(request.getFqn(), processedNodes, currentDepth);
  }

  /**
   * Checks cache for existing lineage result.
   * Returns cached result if available and caching is enabled.
   */
  protected java.util.Optional<SearchLineageResult> checkCache(SearchLineageRequest request) {
    if (!config.isEnableCaching()) {
      return java.util.Optional.empty();
    }

    LineageCacheKey cacheKey = LineageCacheKey.fromRequest(request);
    return cache.get(cacheKey);
  }

  /**
   * Caches lineage result if eligible.
   * Only caches small and medium graphs (< 50K nodes).
   * Large and streaming graphs are not cached.
   */
  protected void cacheResult(SearchLineageRequest request, SearchLineageResult result) {
    if (!config.isEnableCaching()) {
      return;
    }

    if (result == null || result.getNodes() == null) {
      return;
    }

    int nodeCount = result.getNodes().size();

    // Only cache small/medium graphs
    if (config.shouldCacheGraph(nodeCount)) {
      LineageCacheKey cacheKey = LineageCacheKey.fromRequest(request);
      cache.put(cacheKey, result);
      LOG.debug("Cached lineage result: fqn={}, nodes={}", request.getFqn(), nodeCount);
    } else {
      LOG.debug(
          "Skipping cache for large graph: fqn={}, nodes={} (threshold={})",
          request.getFqn(),
          nodeCount,
          config.getMediumGraphThreshold());
    }
  }

  /**
   * Invalidates cache entry for the given entity FQN.
   * Should be called when entity is updated or lineage edges change.
   */
  protected void invalidateCache(String fqn) {
    invalidateLineageCacheForFqn(fqn);
  }

  /**
   * Drops cached lineage graphs rooted at the given FQN. Called when a lineage edge touching this
   * FQN is added or deleted.
   */
  public void invalidateLineageCacheForFqn(String fqn) {
    if (!nullOrEmpty(fqn)) {
      cache.invalidateIfGraphContains(fqn);
      forgetWalks();
    }
  }

  /** Drops the entire lineage graph cache. */
  public void invalidateAllLineageCache() {
    cache.invalidateAll();
    forgetWalks();
  }

  protected SearchLineageResult applyEntityCountPagination(
      SearchLineageResult result, EntityCountLineageRequest request) {

    if (result == null || result.getNodes() == null) {
      return result;
    }

    if (request.getNodeDepth() != null) {
      applyDepthFilter(result, request.getFqn(), Math.abs(request.getNodeDepth()));
    }

    List<String> sortedFqns = sortNodesByDepthThenName(result.getNodes(), request.getFqn());
    int from = request.getFrom() != null ? request.getFrom() : 0;
    int size = request.getSize() != null ? request.getSize() : 50;

    List<String> pageFqns = paginateNodeFqns(sortedFqns, from, size);
    pageFqns.add(request.getFqn());

    setNodesFromFqns(result, pageFqns);
    filterEdgesToMatchNodes(result);
    return result;
  }

  private void applyDepthFilter(SearchLineageResult result, String rootFqn, int maxDepth) {
    Map<String, NodeInformation> filtered = new HashMap<>();
    for (Map.Entry<String, NodeInformation> entry : result.getNodes().entrySet()) {
      NodeInformation node = entry.getValue();
      int nodeDepth = node.getNodeDepth() != null ? Math.abs(node.getNodeDepth()) : 0;
      if (nodeDepth <= maxDepth || entry.getKey().equals(rootFqn)) {
        filtered.put(entry.getKey(), node);
      }
    }
    result.setNodes(filtered);
    filterEdgesToMatchNodes(result);
  }

  private List<String> sortNodesByDepthThenName(
      Map<String, NodeInformation> nodes, String rootFqn) {
    List<String> fqns = new ArrayList<>(nodes.keySet());
    fqns.remove(rootFqn);
    fqns.sort(
        Comparator.<String, Integer>comparing(
                fqn -> {
                  NodeInformation node = nodes.get(fqn);
                  int depth = node != null && node.getNodeDepth() != null ? node.getNodeDepth() : 0;
                  return Math.abs(depth);
                })
            .thenComparing(Comparator.naturalOrder()));
    return fqns;
  }

  private List<String> paginateNodeFqns(List<String> sortedFqns, int from, int size) {
    if (from >= sortedFqns.size()) {
      return new ArrayList<>();
    }
    int toIndex = Math.min(from + size, sortedFqns.size());
    return new ArrayList<>(sortedFqns.subList(from, toIndex));
  }

  private void setNodesFromFqns(SearchLineageResult result, List<String> fqns) {
    Map<String, NodeInformation> selected = new HashMap<>();
    for (String fqn : fqns) {
      if (result.getNodes().containsKey(fqn)) {
        selected.put(fqn, result.getNodes().get(fqn));
      }
    }
    result.setNodes(selected);
  }

  private void filterEdgesToMatchNodes(SearchLineageResult result) {
    Set<String> nodeFqns = result.getNodes().keySet();
    if (result.getUpstreamEdges() != null) {
      result.setUpstreamEdges(retainConnectedEdges(result.getUpstreamEdges(), nodeFqns));
    }
    if (result.getDownstreamEdges() != null) {
      result.setDownstreamEdges(retainConnectedEdges(result.getDownstreamEdges(), nodeFqns));
    }
  }

  private Map<String, EsLineageData> retainConnectedEdges(
      Map<String, EsLineageData> edges, Set<String> nodeFqns) {
    Map<String, EsLineageData> filtered = new HashMap<>();
    for (Map.Entry<String, EsLineageData> entry : edges.entrySet()) {
      EsLineageData edge = entry.getValue();
      String fromFqn =
          edge.getFromEntity() != null ? edge.getFromEntity().getFullyQualifiedName() : null;
      String toFqn = edge.getToEntity() != null ? edge.getToEntity().getFullyQualifiedName() : null;
      if (fromFqn != null
          && toFqn != null
          && nodeFqns.contains(fromFqn)
          && nodeFqns.contains(toFqn)) {
        filtered.put(entry.getKey(), edge);
      }
    }
    return filtered;
  }

  /**
   * Main entry point for building lineage graphs with strategy selection.
   * Uses adaptive strategy based on estimated graph size.
   */
  protected SearchLineageResult buildLineageGraphWithStrategy(SearchLineageRequest request)
      throws IOException {

    // 1. Estimate graph size
    int estimatedSize = estimateGraphSizeForRequest(request);

    // 2. Build query context
    LineageQueryContext context = buildQueryContext(request, estimatedSize);

    // 3. Select appropriate strategy
    LineageGraphStrategy strategy = strategySelector.selectStrategy(context);

    LOG.debug(
        "Building lineage for {} using {} strategy (estimated {} nodes)",
        request.getFqn(),
        strategy.getStrategyName(),
        estimatedSize);

    // 4. Execute strategy
    return strategy.buildGraph(context);
  }

  /**
   * Builds query context from request and estimated size.
   */
  protected LineageQueryContext buildQueryContext(SearchLineageRequest request, int estimatedSize) {

    boolean hasNodeLevelFilters = hasNodeLevelFilters(request.getQueryFilter());

    boolean requiresPathPreservation =
        (request.getPreservePaths() != null && request.getPreservePaths()) && hasNodeLevelFilters;

    boolean hasComplexFilters = hasNodeLevelFilters;

    // Create progress tracker based on configuration
    LineageProgressTracker progressTracker =
        config.isEnableProgressTracking()
            ? new LoggingProgressTracker(config.getProgressReportInterval())
            : NoOpProgressTracker.INSTANCE;

    return LineageQueryContext.builder()
        .request(request)
        .estimatedNodeCount(estimatedSize)
        .config(config)
        .requiresPathPreservation(requiresPathPreservation)
        .hasComplexFilters(hasComplexFilters)
        .progressTracker(progressTracker)
        .build();
  }

  /**
   * Estimates graph size for a lineage request.
   * Wrapper that creates a context for the estimation.
   */
  protected int estimateGraphSizeForRequest(SearchLineageRequest request) {
    // Create a minimal context for estimation (estimated size = 0 is placeholder)
    LineageQueryContext estimationContext =
        LineageQueryContext.builder()
            .request(request)
            .estimatedNodeCount(0)
            .config(config)
            .requiresPathPreservation(false)
            .hasComplexFilters(false)
            .build();

    return estimateGraphSize(estimationContext);
  }

  /**
   * What a lineage walk reads from each document: the name, and each upstream edge's source and
   * timestamps, which find the next level and apply the time window. Whole documents (every column,
   * every edge's column mappings and SQL) are loaded only for the page being returned.
   */
  public static final List<String> LINEAGE_WALK_FIELDS =
      List.of(
          FQN_FIELD,
          "upstreamLineage.fromEntity.id",
          "upstreamLineage.fromEntity.fqnHash",
          "upstreamLineage.fromEntity.fullyQualifiedName",
          "upstreamLineage.createdAt",
          "upstreamLineage.updatedAt");

  /**
   * The page's whole documents, with the fields the caller asked for. The root keeps the document
   * it was loaded with; an upstream walk also passes through it, but only with the walk's fields.
   * Each other node is the entity the walk reached under its FQN, read by its id, since another
   * entity may share the FQN.
   */
  protected Map<String, Map<String, Object>> pageDocuments(
      List<String> pageFqns,
      EntityCountLineageRequest request,
      SearchLineageResult result,
      LineageDepths depths)
      throws IOException {
    Map<String, Map<String, Object>> documents = new HashMap<>();
    NodeInformation root = result.getNodes().get(request.getFqn());
    if (root != null) {
      documents.put(request.getFqn(), JsonUtils.getMap(root.getEntity()));
    }
    Map<String, String> fqnById = new HashMap<>();
    Set<String> hashes = new HashSet<>();
    for (String fqn : pageFqns) {
      if (!documents.containsKey(fqn)) {
        String id = depths.idOf(fqn);
        if (id == null) {
          hashes.add(FullyQualifiedName.buildHash(fqn));
        } else {
          fqnById.put(id, fqn);
        }
      }
    }
    List<String> fields = request.getIncludeSourceFields().stream().toList();
    if (!fqnById.isEmpty()) {
      documentsById(fqnById.keySet(), fields, request.getIncludeDeleted())
          .forEach((id, document) -> documents.put(fqnById.get(id), document));
    }
    if (!hashes.isEmpty()) {
      documents.putAll(documentsByHash(hashes, fields, request.getIncludeDeleted()));
    }
    return documents;
  }

  /** Whole documents for these entity ids, with the given fields, keyed by id. */
  protected abstract Map<String, Map<String, Object>> documentsById(
      Set<String> ids, List<String> includeFields, Boolean includeDeleted) throws IOException;

  /** Whole documents for these FQN hashes, with the given fields, keyed by FQN. */
  protected abstract Map<String, Map<String, Object>> documentsByHash(
      Set<String> hashes, List<String> includeFields, Boolean includeDeleted) throws IOException;

  /** One hop of a lineage walk: the documents these traversal terms match, with {@code fields}. */
  protected abstract List<Map<String, Object>> walkHop(
      LineageDirection direction,
      Map<String, Set<String>> terms,
      String queryFilter,
      boolean includeDeleted,
      List<String> fields)
      throws IOException;

  /** What decides one walk. Pages, node filters and counts of one lineage share its walk. */
  public record LineageWalkKey(
      String fqn,
      UUID rootId,
      LineageDirection direction,
      int depth,
      String structuralFilter,
      boolean includeDeleted,
      boolean connectedVia,
      Long startTime,
      Long endTime) {}

  /**
   * Walks reused across the pages, node filters and counts a user reads from one lineage. Lineage
   * writes on this server clear it; the expiry bounds how stale another server's writes leave it.
   */
  private final Cache<CachedWalkKey, LineageDepths> walks =
      Caffeine.newBuilder()
          .maximumWeight(WALK_CACHE_MAX_NODES)
          .weigher((CachedWalkKey key, LineageDepths depths) -> Math.max(1, depths.size()))
          .expireAfterWrite(WALK_CACHE_TTL)
          .build();

  /** A walk as cached: keyed by the lineage generation it was walked in. */
  private record CachedWalkKey(long generation, LineageWalkKey walk) {}

  /**
   * Advanced by every lineage write on this server once its search update has been refreshed, so a
   * walk that starts after the advance reads the write. A walk still running when a write lands is
   * cached under the generation it started in, which no later read asks for.
   */
  private final AtomicLong lineageGeneration = new AtomicLong();

  private void forgetWalks() {
    lineageGeneration.incrementAndGet();
    walks.invalidateAll();
  }

  /**
   * The nodes a walk from the root reaches within {@code key.depth()} hops, each at the shallowest
   * depth it is reached. Concurrent reads of one uncached walk share a single walk.
   */
  protected LineageDepths walkDepths(LineageWalkKey key) throws IOException {
    try {
      return walks.get(
          new CachedWalkKey(lineageGeneration.get(), key),
          cached -> {
            try {
              return walk(cached.walk());
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          });
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  private LineageDepths walk(LineageWalkKey key) throws IOException {
    Map<String, LineageDepths.Reached> reachedByFqn = new LinkedHashMap<>();
    Set<String> reached = new HashSet<>(Set.of(key.fqn()));
    Map<String, String> frontier = Map.of(FullyQualifiedName.buildHash(key.fqn()), key.fqn());
    Set<String> directionKeys = getLineageDirection(key.direction(), key.connectedVia());
    List<String> fields = hopFields(key);
    UUID hopRootId = key.rootId();
    for (int depth = 1; depth <= key.depth() && !frontier.isEmpty(); depth++) {
      // An upstream hop reads its frontier's own documents, and the root's is never filtered out.
      String hopFilter =
          key.direction() == LineageDirection.UPSTREAM && depth == 1
              ? null
              : key.structuralFilter();
      Map<String, String> next = new HashMap<>();
      for (Map<String, Object> document :
          walkHop(
              key.direction(),
              hopTerms(directionKeys, frontier.keySet(), hopRootId),
              hopFilter,
              key.includeDeleted(),
              fields)) {
        for (Hop hop : reachedFrom(document, key, frontier.keySet(), hopRootId)) {
          if (reached.add(hop.fqn())) {
            reachedByFqn.put(hop.fqn(), new LineageDepths.Reached(depth, hop.id()));
            next.put(FullyQualifiedName.buildHash(hop.fqn()), hop.fqn());
          }
        }
      }
      frontier = next;
      hopRootId = null;
    }
    return new LineageDepths(reachedByFqn);
  }

  /** A node one hop reached: its FQN and the id of the entity reached under it. */
  private record Hop(String fqn, String id) {}

  /**
   * A downstream hop's search already matched an edge from the frontier, so its documents are
   * read with their name only, unless a time window or a pipeline-connected root needs each edge.
   */
  private static boolean checksEdges(LineageWalkKey key) {
    return key.startTime() != null || key.endTime() != null || key.connectedVia();
  }

  private static List<String> hopFields(LineageWalkKey key) {
    List<String> fields;
    if (key.direction() == LineageDirection.DOWNSTREAM) {
      fields = new ArrayList<>(checksEdges(key) ? LINEAGE_WALK_FIELDS : List.of(FQN_FIELD));
      fields.add(SearchConstants.ID);
    } else {
      fields =
          new ArrayList<>(
              List.of(
                  FQN_FIELD,
                  "upstreamLineage.fromEntity.fullyQualifiedName",
                  "upstreamLineage.fromEntity.id"));
      if (checksEdges(key)) {
        fields.addAll(List.of("upstreamLineage.createdAt", "upstreamLineage.updatedAt"));
      }
    }
    return fields;
  }

  /** The nodes one hop's document leads to: itself downstream, its parents upstream. */
  private static List<Hop> reachedFrom(
      Map<String, Object> document,
      LineageWalkKey key,
      Set<String> frontierHashes,
      UUID hopRootId) {
    Hop itself =
        new Hop(
            document.get(FQN_FIELD).toString(),
            Objects.toString(document.get(SearchConstants.ID), null));
    if (key.direction() == LineageDirection.DOWNSTREAM && !checksEdges(key)) {
      return List.of(itself);
    }
    List<EsLineageData> upstream =
        getUpstreamLineageListIfExist(document, key.startTime(), key.endTime());
    if (key.direction() == LineageDirection.DOWNSTREAM) {
      boolean fromFrontier =
          upstream.stream()
              .anyMatch(
                  data ->
                      data.getFromEntity() != null
                          && startsInFrontier(data.getFromEntity(), frontierHashes, hopRootId));
      return fromFrontier ? List.of(itself) : List.of();
    }
    return upstream.stream()
        .map(EsLineageData::getFromEntity)
        .filter(Objects::nonNull)
        .map(
            parent ->
                new Hop(parent.getFullyQualifiedName(), Objects.toString(parent.getId(), null)))
        .toList();
  }

  /**
   * Builds one entity-count page into {@code result} and returns its direction's counts by depth.
   * The page is cut, by depth then name, from the walked nodes that match the request's node-level
   * filter; whole documents and edges are loaded for that page only.
   */
  protected Map<Integer, Integer> entityCountPage(
      SearchLineageResult result, EntityCountLineageRequest request) throws IOException {
    boolean nodeFilter = hasNodeLevelFilters(request.getQueryFilter());
    int depth =
        nodeFilter || request.getNodeDepth() == null
            ? getTraversalDepth(request.getNodeDepth(), request.getMaxDepth())
            : Math.abs(request.getNodeDepth());
    LineageDepths depths =
        walkDepths(
            new LineageWalkKey(
                request.getFqn(),
                request.getRootId(),
                request.getDirection(),
                depth,
                getStructuralFilterOnly(request.getQueryFilter()),
                Boolean.TRUE.equals(request.getIncludeDeleted()),
                Boolean.TRUE.equals(request.getIsConnectedVia()),
                request.getStartTime(),
                request.getEndTime()));
    Collection<String> shown = shownNodes(depths, depth, request.getQueryFilter());
    Map<String, Integer> depthByFqn = new HashMap<>();
    shown.forEach(fqn -> depthByFqn.put(fqn, depths.depthOf(fqn)));
    List<String> page =
        paginateList(
            sortEntityFqnsByDepthThenName(new ArrayList<>(shown), depthByFqn),
            Optional.ofNullable(request.getFrom()).orElse(0),
            Optional.ofNullable(request.getSize()).orElse(50));

    // A page node's edges toward the root are drawn from wherever in the walk they start, so a
    // node a filter shows keeps them even when its neighbour on that side is filtered out.
    Set<String> walked = new HashSet<>(depths.within(depth));
    walked.add(request.getFqn());
    Map<String, Map<String, Object>> documents = pageDocuments(page, request, result, depths);
    for (String fqn : page) {
      Map<String, Object> document = documents.get(fqn);
      if (document != null) {
        int nodeDepth = depthByFqn.get(fqn);
        result
            .getNodes()
            .put(
                fqn,
                getNodeInformation(
                    document,
                    null,
                    null,
                    request.getDirection() == LineageDirection.UPSTREAM ? -nodeDepth : nodeDepth));
        if (request.getDirection() != LineageDirection.UPSTREAM) {
          addEntityCountEdges(result, document, request, walked);
        }
      }
    }
    if (request.getDirection() == LineageDirection.UPSTREAM) {
      addEdgesTowardRoot(result, request, page, walked);
    }
    LineageUtil.replaceWithEntityLevelTagsBatch(pageEntityDocuments(result));
    return depths.countByDepth(shown);
  }

  /** The fields that place an upstream page node's edge toward the root, held by its child. */
  private static final List<String> CHILD_EDGE_FIELDS =
      List.of("id", "entityType", FQN_FIELD, "upstreamLineage");

  /**
   * Draws each upstream page node's edges to its walked children. An edge is held by its child's
   * document, so the children are read: the root, and the walked nodes with an edge from the page.
   */
  private void addEdgesTowardRoot(
      SearchLineageResult result,
      EntityCountLineageRequest request,
      List<String> page,
      Set<String> walked)
      throws IOException {
    if (page.isEmpty()) {
      return;
    }
    List<Map<String, Object>> children = new ArrayList<>();
    NodeInformation root = result.getNodes().get(request.getFqn());
    if (root != null && root.getEntity() != null) {
      children.add(JsonUtils.getMap(root.getEntity()));
    }
    Set<String> pageHashes =
        page.stream().map(FullyQualifiedName::buildHash).collect(Collectors.toSet());
    children.addAll(
        walkHop(
            LineageDirection.DOWNSTREAM,
            hopTerms(Set.of(DOWNSTREAM_NODE_KEY), pageHashes, null),
            null,
            Boolean.TRUE.equals(request.getIncludeDeleted()),
            CHILD_EDGE_FIELDS));
    Set<String> pageFqns = new HashSet<>(page);
    for (Map<String, Object> child : children) {
      if (walked.contains(String.valueOf(child.get(FQN_FIELD)))) {
        addEntityCountEdges(result, child, request, pageFqns);
      }
    }
  }

  /**
   * Counts by depth, in one direction, of the nodes a walk reaches within {@code key.depth()} that
   * match {@code queryFilter}'s node-level filter.
   */
  protected Map<Integer, Integer> walkedDepthCounts(LineageWalkKey key, String queryFilter)
      throws IOException {
    LineageDepths depths = walkDepths(key);
    return depths.countByDepth(shownNodes(depths, key.depth(), queryFilter));
  }

  /**
   * The pagination info of an entity-count page: its own direction's counts as the page counted
   * them, the other direction's walked to the depth the request asks there.
   */
  protected LineagePaginationInfo entityCountPaginationInfo(
      EntityCountLineageRequest request, Map<Integer, Integer> pageDirectionCounts)
      throws IOException {
    Map<LineageDirection, Map<Integer, Integer>> counts = new EnumMap<>(LineageDirection.class);
    for (LineageDirection direction :
        List.of(LineageDirection.UPSTREAM, LineageDirection.DOWNSTREAM)) {
      Map<Integer, Integer> directionCounts = new LinkedHashMap<>(Map.of(0, 1));
      int depth = getRequestedDepthForDirection(request, direction);
      if (depth > 0) {
        directionCounts.putAll(
            direction == request.getDirection()
                ? pageDirectionCounts
                : walkedDepthCounts(
                    countWalkKey(request, direction, depth), request.getQueryFilter()));
      }
      counts.put(direction, directionCounts);
    }
    return buildPaginationInfo(
        counts.get(LineageDirection.UPSTREAM), counts.get(LineageDirection.DOWNSTREAM));
  }

  /** The walk key for counting {@code direction} of an entity-count request. */
  protected LineageWalkKey countWalkKey(
      EntityCountLineageRequest request, LineageDirection direction, int depth) {
    return new LineageWalkKey(
        request.getFqn(),
        request.getRootId(),
        direction,
        depth,
        getStructuralFilterOnly(request.getQueryFilter()),
        Boolean.TRUE.equals(request.getIncludeDeleted()),
        Boolean.TRUE.equals(request.getIsConnectedVia()),
        request.getStartTime(),
        request.getEndTime());
  }

  private Collection<String> shownNodes(LineageDepths depths, int depth, String queryFilter)
      throws IOException {
    List<String> reached = depths.within(depth);
    return hasNodeLevelFilters(queryFilter) && !reached.isEmpty()
        ? matchingReached(depths, reached, queryFilter)
        : reached;
  }

  /**
   * The walked nodes whose reached entity matches {@code queryFilter}'s node-level filter, judged
   * by id: another entity sharing a node's FQN neither adds it nor leaves it out.
   */
  private Set<String> matchingReached(LineageDepths depths, List<String> fqns, String queryFilter)
      throws IOException {
    Map<String, String> fqnById = new HashMap<>();
    Set<String> withoutId = new HashSet<>();
    for (String fqn : fqns) {
      String id = depths.idOf(fqn);
      if (id == null) {
        withoutId.add(fqn);
      } else {
        fqnById.put(id, fqn);
      }
    }
    Set<String> matches = new HashSet<>();
    for (Set<String> batch : batches(new ArrayList<>(fqnById.keySet()))) {
      for (String id : searchMatchingIds(batch, queryFilter)) {
        Optional.ofNullable(fqnById.get(id)).ifPresent(matches::add);
      }
    }
    if (!withoutId.isEmpty()) {
      matches.addAll(searchMatchingFqns(withoutId, queryFilter));
    }
    return matches;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> pageEntityDocuments(SearchLineageResult result) {
    List<Map<String, Object>> documents = new ArrayList<>();
    for (NodeInformation node : result.getNodes().values()) {
      if (node.getEntity() instanceof Map) {
        documents.add((Map<String, Object>) node.getEntity());
      }
    }
    return documents;
  }

  /**
   * Adds the edges {@code entityDoc} holds, in the request's direction, whose other end is one of
   * {@code collected}: an entity's document holds the edges from its upstream parents.
   */
  protected static void addEntityCountEdges(
      SearchLineageResult result,
      Map<String, Object> entityDoc,
      EntityCountLineageRequest request,
      Set<String> collected) {
    Map<String, EsLineageData> edges =
        request.getDirection() == LineageDirection.UPSTREAM
            ? result.getUpstreamEdges()
            : result.getDownstreamEdges();
    RelationshipRef current = null;
    for (EsLineageData data :
        getUpstreamLineageListIfExist(entityDoc, request.getStartTime(), request.getEndTime())) {
      if (data.getFromEntity() != null
          && collected.contains(data.getFromEntity().getFullyQualifiedName())) {
        current = current == null ? getRelationshipRef(entityDoc) : current;
        edges.putIfAbsent(data.getDocId(), data.withToEntity(current));
      }
    }
  }

  /** The FQNs, among these FQN hashes, of the documents that match the query filter. */
  protected abstract Set<String> searchFqnsByHash(Set<String> hashes, String queryFilter)
      throws IOException;

  /** The ids, among these entity ids, of the documents that match the query filter. */
  protected abstract Set<String> searchMatchingIds(Set<String> ids, String queryFilter)
      throws IOException;

  /** Walks a lineage graph for a request; the ES and OS builders pass their own walk. */
  @FunctionalInterface
  protected interface LineageWalk {
    SearchLineageResult walk(SearchLineageRequest request) throws IOException;
  }

  /**
   * What a walk that also records its edges reads from each document: the walk's fields, plus each
   * edge's id, which keys it, the id and type that name the entity the edge points to, and the
   * domains and display name used by lineage filtering and search so filtered pages, reveals and
   * aggregations share one cached walk.
   */
  public static final Set<String> GRAPH_WALK_FIELDS =
      Stream.concat(
              LINEAGE_WALK_FIELDS.stream(),
              Stream.of(
                  "upstreamLineage.docId",
                  "upstreamLineage.pipeline.fullyQualifiedName",
                  "id",
                  Entity.FIELD_ENTITY_TYPE,
                  "domains.fullyQualifiedName",
                  "displayName"))
          .collect(Collectors.toUnmodifiableSet());

  /** The most documents one search returns: a walk level, or one batch of FQN hashes. */
  public static final int MAX_SEARCH_HITS = 10000;

  /**
   * The lineage that matches a node-level filter (service, domain, owner, name...). The walk covers
   * the whole graph within the requested depth, so a match is found wherever it sits. A graph page
   * is cut only after the filter is applied; any other caller gets every kept node and every edge
   * between them. See {@link FilteredLineagePage}.
   */
  protected SearchLineageResult searchFilteredLineage(
      SearchLineageRequest request, LineageWalk lineageWalk) throws IOException {
    SearchLineageResult walk = cachedOrWalk(filteredWalkRequest(request), lineageWalk);
    Set<String> matches = matchingFqns(walk, request);
    FilteredLineagePage page = FilteredLineagePage.of(walk, request.getFqn(), matches);
    String parentFqn = request.getParentFqn() == null ? request.getFqn() : request.getParentFqn();
    FilteredLineagePage.Selection selection =
        Boolean.TRUE.equals(request.getGraphPage())
            ? page.select(parentFqn, request.getLayerFrom(), request.getLayerSize())
            : page.all();
    return filteredResult(
        page, selection, shownDocuments(selection.shown().keySet(), walk, request), request);
  }

  private SearchLineageResult cachedOrWalk(
      SearchLineageRequest walkRequest, LineageWalk lineageWalk) throws IOException {
    SearchLineageResult walk = checkCache(walkRequest).orElse(null);
    if (walk == null) {
      walk = lineageWalk.walk(walkRequest);
      cacheResult(walkRequest, walk);
    }
    return walk;
  }

  /**
   * Whether a request is cut from a walk of the whole lineage: it has a node-level filter and keeps
   * the paths to its matches. Only such a request can page a node other than the root.
   */
  protected boolean pagesFromWholeLineage(SearchLineageRequest request) {
    return isFilteredPage(request);
  }

  /**
   * Whether {@code request} asks for a filtered page: one cut from a walk of the whole lineage,
   * whose drawn edges are only each parent's links to its first children. What a caller may see of
   * it is therefore decided on that walk, not on the edges the page draws.
   */
  public static boolean isFilteredPage(SearchLineageRequest request) {
    return Boolean.TRUE.equals(request.getPreservePaths())
        && LineageFilterClassifier.classify(request.getQueryFilter()).hasNodeLevelFilters();
  }

  private SearchLineageRequest filteredWalkRequest(SearchLineageRequest request) {
    return JsonUtils.deepCopy(request, SearchLineageRequest.class)
        .withQueryFilter(getStructuralFilterOnly(request.getQueryFilter()))
        .withParentFqn(null)
        .withColumnFilter(null)
        .withLayerFrom(0)
        .withLayerSize(MAX_SEARCH_HITS)
        .withIncludeSourceFields(new HashSet<>(GRAPH_WALK_FIELDS));
  }

  private Set<String> matchingFqns(SearchLineageResult walk, SearchLineageRequest request)
      throws IOException {
    LineageWalkQueryMatcher.FqnTermFilter fqnFilter =
        LineageWalkQueryMatcher.extractRequiredFqnTerm(request.getQueryFilter()).orElse(null);
    Set<String> matches;
    if (fqnFilter != null) {
      Set<String> candidates =
          LineageWalkQueryMatcher.matchingWalkFqns(walk, request.getFqn(), fqnFilter.fqn());
      matches =
          fqnFilter.isSoleConstraint() || candidates.isEmpty()
              ? candidates
              : searchMatchingFqns(candidates, request.getQueryFilter());
    } else {
      Set<String> nonRootFqns =
          walk.getNodes().keySet().stream()
              .filter(fqn -> !fqn.equals(request.getFqn()))
              .collect(Collectors.toSet());
      matches = searchMatchingFqns(nonRootFqns, request.getQueryFilter());
    }
    return matches;
  }

  private Set<String> searchMatchingFqns(Set<String> fqns, String queryFilter) throws IOException {
    List<String> hashes = fqns.stream().map(FullyQualifiedName::buildHash).toList();
    Set<String> matches = new HashSet<>();
    for (Set<String> batch : batches(hashes)) {
      matches.addAll(searchFqnsByHash(batch, queryFilter));
    }
    return matches;
  }

  /** Search terms (FQN hashes or ids) in batches no larger than one search returns. */
  protected static List<Set<String>> batches(List<String> hashes) {
    List<Set<String>> batches = new ArrayList<>();
    for (int start = 0; start < hashes.size(); start += MAX_SEARCH_HITS) {
      batches.add(
          new HashSet<>(hashes.subList(start, Math.min(start + MAX_SEARCH_HITS, hashes.size()))));
    }
    return batches;
  }

  private Map<String, Map<String, Object>> shownDocuments(
      Set<String> shown, SearchLineageResult walk, SearchLineageRequest request)
      throws IOException {
    Map<String, Map<String, Object>> documents = new HashMap<>();
    NodeInformation root = walk.getNodes().get(request.getFqn());
    if (root != null) {
      documents.put(request.getFqn(), JsonUtils.getMap(root.getEntity()));
    }
    List<String> hashes =
        shown.stream()
            .filter(fqn -> !documents.containsKey(fqn))
            .map(FullyQualifiedName::buildHash)
            .toList();
    List<String> includeFields = request.getIncludeSourceFields().stream().toList();
    for (Set<String> batch : batches(hashes)) {
      documents.putAll(documentsByHash(batch, includeFields, request.getIncludeDeleted()));
    }
    return documents;
  }

  private SearchLineageResult filteredResult(
      FilteredLineagePage page,
      FilteredLineagePage.Selection selection,
      Map<String, Map<String, Object>> documents,
      SearchLineageRequest request) {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());
    if (!selection.everyEdge()) {
      result.setCrossEdges(new HashMap<>());
    }
    for (Map.Entry<String, Integer> entry : selection.shown().entrySet()) {
      Map<String, Object> document = documents.get(entry.getKey());
      if (document != null) {
        String fqn = entry.getKey();
        result
            .getNodes()
            .put(
                fqn,
                getNodeInformation(
                    document,
                    page.downstreamCount(fqn),
                    page.upstreamCount(fqn),
                    entry.getValue()));
        addShownEdges(result, document, entry.getValue() > 0, page, selection, request);
      }
    }
    return result;
  }

  /**
   * The edges into this node that the page draws. A document stores the edges that end at it, so
   * an edge into a downstream node runs parent to child and any other runs child to parent. On a
   * graph page, every other edge from a kept node is a cross link, whichever page its source is on:
   * each one is sent with the page that shows its target.
   */
  private void addShownEdges(
      SearchLineageResult result,
      Map<String, Object> document,
      boolean downstreamNode,
      FilteredLineagePage page,
      FilteredLineagePage.Selection selection,
      SearchLineageRequest request) {
    String fqn = document.get(FQN_FIELD).toString();
    for (EsLineageData edge :
        getUpstreamLineageListIfExist(document, request.getStartTime(), request.getEndTime())) {
      String from =
          edge.getFromEntity() == null ? null : edge.getFromEntity().getFullyQualifiedName();
      drawnIn(result, from, fqn, downstreamNode, page, selection)
          .ifPresent(
              target ->
                  target.putIfAbsent(
                      edge.getDocId(), edge.withToEntity(getRelationshipRef(document))));
    }
  }

  /**
   * Where a page draws the edge from {@code from} into {@code fqn}: with its links when it links a
   * parent to a child shown under it, with its cross links when it is one, nowhere otherwise.
   */
  private static Optional<Map<String, EsLineageData>> drawnIn(
      SearchLineageResult result,
      String from,
      String fqn,
      boolean downstreamNode,
      FilteredLineagePage page,
      FilteredLineagePage.Selection selection) {
    boolean linked =
        from != null
            && (downstreamNode ? selection.isLink(from, fqn) : selection.isLink(fqn, from));
    boolean crossLink =
        from != null && !linked && result.getCrossEdges() != null && page.isCrossLink(from, fqn);
    Map<String, EsLineageData> links =
        downstreamNode ? result.getDownstreamEdges() : result.getUpstreamEdges();
    Map<String, EsLineageData> crossLinks = crossLink ? result.getCrossEdges() : null;
    return linked ? Optional.of(links) : Optional.ofNullable(crossLinks);
  }

  /**
   * Abstract method for backend-specific graph size estimation.
   * Must be implemented by ES/OS builders.
   */
  @Override
  public abstract int estimateGraphSize(LineageQueryContext context);

  /**
   * Abstract method for backend-specific in-memory graph execution.
   * Must be implemented by ES/OS builders.
   */
  @Override
  public abstract SearchLineageResult executeInMemory(LineageQueryContext context, int batchSize)
      throws IOException;

  protected boolean hasNodeLevelFilters(String queryFilter) {
    return classifyQueryFilter(queryFilter).hasNodeLevelFilters();
  }

  protected String getStructuralFilterOnly(String queryFilter) {
    return classifyQueryFilter(queryFilter).getStructuralFilterOnly();
  }

  protected int getTraversalDepth(Integer nodeDepth, Integer maxDepth) {
    return traversalDepth(nodeDepth, maxDepth);
  }

  /** The depth an entity-count request walks to: its node depth, capped by its max depth. */
  public static int traversalDepth(Integer nodeDepth, Integer maxDepth) {
    int boundedMaxDepth = maxDepth != null && maxDepth > 0 ? maxDepth : 0;
    int selectedDepth = nodeDepth != null ? Math.abs(nodeDepth) : 0;

    if (selectedDepth == 0) {
      return boundedMaxDepth;
    }
    if (boundedMaxDepth == 0) {
      return selectedDepth;
    }

    return Math.min(selectedDepth, boundedMaxDepth);
  }

  protected Map<Integer, List<String>> dedupeEntitiesByDepth(
      Map<Integer, List<String>> entitiesByDepth) {
    Map<Integer, List<String>> deduped = new LinkedHashMap<>();
    for (Map.Entry<Integer, List<String>> entry : entitiesByDepth.entrySet()) {
      deduped.put(entry.getKey(), new ArrayList<>(new LinkedHashSet<>(entry.getValue())));
    }

    return deduped;
  }

  protected Map<Integer, Integer> toDepthCounts(Map<Integer, List<String>> entitiesByDepth) {
    Map<Integer, Integer> depthCounts = new LinkedHashMap<>();
    for (Map.Entry<Integer, List<String>> entry : entitiesByDepth.entrySet()) {
      if (!entry.getValue().isEmpty()) {
        depthCounts.put(entry.getKey(), entry.getValue().size());
      }
    }

    return depthCounts;
  }

  protected Map<Integer, Integer> countMatchingEntitiesByDepth(
      Map<Integer, List<String>> entitiesByDepth, Set<String> matchingFqns) {
    Map<Integer, Integer> depthCounts = new LinkedHashMap<>();
    for (Map.Entry<Integer, List<String>> entry : entitiesByDepth.entrySet()) {
      int count = 0;
      for (String entityFqn : entry.getValue()) {
        if (matchingFqns.contains(entityFqn)) {
          count++;
        }
      }
      if (count > 0) {
        depthCounts.put(entry.getKey(), count);
      }
    }

    return depthCounts;
  }

  protected LineagePaginationInfo buildPaginationInfo(
      Map<Integer, Integer> upstreamDepthCounts, Map<Integer, Integer> downstreamDepthCounts) {
    LineagePaginationInfo paginationInfo = new LineagePaginationInfo();
    paginationInfo.setTotalUpstreamEntities(
        upstreamDepthCounts.values().stream().mapToInt(Integer::intValue).sum());
    paginationInfo.setTotalDownstreamEntities(
        downstreamDepthCounts.values().stream().mapToInt(Integer::intValue).sum());
    paginationInfo.setMaxUpstreamDepth(
        upstreamDepthCounts.keySet().stream().mapToInt(Integer::intValue).max().orElse(0));
    paginationInfo.setMaxDownstreamDepth(
        downstreamDepthCounts.keySet().stream().mapToInt(Integer::intValue).max().orElse(0));
    paginationInfo.setUpstreamDepthInfo(toDepthInfoList(upstreamDepthCounts));
    paginationInfo.setDownstreamDepthInfo(toDepthInfoList(downstreamDepthCounts));

    return paginationInfo;
  }

  protected int getRequestedDepthForDirection(
      EntityCountLineageRequest request, LineageDirection direction) {
    Integer requestedDepth =
        direction == LineageDirection.UPSTREAM
            ? request.getUpstreamDepth()
            : request.getDownstreamDepth();

    if (requestedDepth != null) {
      return Math.max(requestedDepth, 0);
    }

    if (request.getDirection() == direction) {
      return getTraversalDepth(request.getNodeDepth(), request.getMaxDepth());
    }

    return 0;
  }

  private List<DepthInfo> toDepthInfoList(Map<Integer, Integer> depthCounts) {
    List<DepthInfo> depthInfo = new ArrayList<>();
    for (Map.Entry<Integer, Integer> entry : depthCounts.entrySet()) {
      DepthInfo info = new DepthInfo();
      info.setDepth(entry.getKey());
      info.setEntityCount(entry.getValue());
      depthInfo.add(info);
    }
    depthInfo.sort(Comparator.comparingInt(DepthInfo::getDepth));

    return depthInfo;
  }

  private FilterClassification classifyQueryFilter(String queryFilter) {
    return LineageFilterClassifier.classify(queryFilter);
  }
}
