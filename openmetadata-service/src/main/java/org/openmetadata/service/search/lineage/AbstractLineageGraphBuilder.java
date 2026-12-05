package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_NODE_KEY;
import static org.openmetadata.service.search.SearchUtils.PIPELINE_AS_EDGE_KEY;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.DepthInfo;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ColumnMetadataCache.EntityDocumentFetcher;
import org.openmetadata.service.search.LineagePathPreserver;
import org.openmetadata.service.search.QueryFilterParser;
import org.openmetadata.service.search.lineage.LineageFilterClassifier.FilterClassification;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Abstract base class for lineage graph builders.
 * Eliminates code duplication between Elasticsearch and OpenSearch implementations.
 * Contains common BFS traversal logic, validation, and utility methods.
 * Implements strategy pattern for adaptive graph processing based on size.
 */
@Slf4j
public abstract class AbstractLineageGraphBuilder implements LineageGraphExecutor {

  protected final LineageGraphConfiguration config;
  protected final LineageStrategySelector strategySelector;
  protected final LineageGraphCache cache;

  protected final Map<String, Object> rootDocument;
  private final EntityReference root;

  public EntityReference entity() {
    return root;
  }

  protected final void verifyRoot(String fqn, String entityType) {
    if (!root.getFullyQualifiedName().equals(fqn)
        || (!nullOrEmpty(entityType) && !root.getType().equals(entityType))) {
      throw new IllegalArgumentException("Lineage request does not match the resolved root");
    }
  }

  protected final SearchLineageRequest forResolvedRoot(SearchLineageRequest request) {
    verifyRoot(request.getFqn(), request.getEntityType());
    return nullOrEmpty(request.getEntityType())
        ? JsonUtils.deepCopy(request, SearchLineageRequest.class).withEntityType(root.getType())
        : request;
  }

  protected final EntityCountLineageRequest forResolvedRoot(EntityCountLineageRequest request) {
    verifyRoot(request.getFqn(), request.getEntityType());
    return nullOrEmpty(request.getEntityType())
        ? JsonUtils.deepCopy(request, EntityCountLineageRequest.class)
            .withEntityType(root.getType())
        : request;
  }

  protected final Map<String, Set<String>> rootAwareDirections(
      final Map<String, Set<String>> directions) {
    return withRootId(directions, root.getFullyQualifiedName(), root.getId().toString());
  }

  protected AbstractLineageGraphBuilder(
      final AbstractLineageGraphBuilder parent, final Map<String, Object> rootDocument) {
    this.rootDocument = rootDocument;
    this.root = rootReference(rootDocument);
    this.config = parent.config;
    this.cache = parent.cache;
    this.strategySelector = new LineageStrategySelector(this);
  }

  protected AbstractLineageGraphBuilder() {
    this.rootDocument = null;
    this.root = null;
    this.config = LineageGraphConfiguration.fromSettings();
    this.strategySelector = new LineageStrategySelector(this);
    this.cache = new GuavaLineageGraphCache(config);
  }

  protected final Map<String, Object> loadRootEntity(
      final String fqn, final EntityDocumentFetcher fetcher) throws IOException {
    try {
      return fetcher.fetchEntity(fqn);
    } catch (final MissingLineageEntityException e) {
      throw EntityNotFoundException.byName(fqn, e);
    }
  }

  protected static EntityReference rootReference(Map<String, Object> document) {
    return new EntityReference()
        .withId(UUID.fromString(document.get("id").toString()))
        .withType(document.get("entityType").toString())
        .withFullyQualifiedName(document.get(FQN_FIELD).toString());
  }

  protected final Map<String, Object> selectRootEntity(
      List<Map<String, Object>> candidates, SearchLineageRequest request) {
    List<Map<String, Object>> roots =
        candidates.stream()
            .filter(doc -> request.getFqn().equals(doc.get(FQN_FIELD)))
            .filter(doc -> matchesRootType(doc, request.getFqn(), request.getEntityType()))
            .toList();
    final var live =
        roots.stream().filter(doc -> !Boolean.TRUE.equals(doc.get("deleted"))).toList();
    if (!live.isEmpty()) {
      roots = live;
    }
    if (roots.isEmpty()) {
      throw new MissingLineageEntityException(request.getFqn());
    }
    if (roots.size() != 1) {
      if (nullOrEmpty(request.getEntityType())) {
        final List<String> matchingTypes =
            roots.stream()
                .map(root -> String.valueOf(root.get("entityType")))
                .distinct()
                .sorted()
                .toList();
        throw new IllegalArgumentException(
            "Lineage root '%s' matches entity types %s; specify its entity type"
                .formatted(request.getFqn(), matchingTypes));
      }
      throw new SearchException(
          "Expected one lineage root for type="
              + request.getEntityType()
              + ", fqn="
              + request.getFqn()
              + "; found="
              + roots.size());
    }
    return roots.getFirst();
  }

  protected static Map<String, Set<String>> withRootId(
      Map<String, Set<String>> directions, String rootFqn, String rootId) {
    Map<String, String> identityFields =
        Map.of(
            FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, "_id",
            DOWNSTREAM_NODE_KEY, "upstreamLineage.fromEntity.id.keyword",
            PIPELINE_AS_EDGE_KEY, "upstreamLineage.pipeline.id.keyword");
    String rootHash = FullyQualifiedName.buildHash(rootFqn);
    Map<String, Set<String>> result = new HashMap<>();
    directions.forEach(
        (field, hashes) -> {
          Set<String> otherHashes = new HashSet<>(hashes);
          if (otherHashes.remove(rootHash)) {
            result.put(identityFields.get(field), Set.of(rootId));
          }
          if (!otherHashes.isEmpty()) {
            result.put(field, otherHashes);
          }
        });
    return result;
  }

  protected static Map<String, Set<String>> rootDownstreamIds(String rootId, Boolean connectedVia) {
    Map<String, Set<String>> fields = new HashMap<>();
    fields.put("upstreamLineage.fromEntity.id.keyword", Set.of(rootId));
    if (Boolean.TRUE.equals(connectedVia)) {
      fields.put("upstreamLineage.pipeline.id.keyword", Set.of(rootId));
    }
    return fields;
  }

  protected static boolean matchesRootType(
      Map<String, Object> doc, String rootFqn, String rootType) {
    return !rootFqn.equals(doc.get(FQN_FIELD))
        || nullOrEmpty(rootType)
        || rootType.equals(doc.get("entityType"));
  }

  protected static List<EsLineageData> filterRootEdges(
      List<EsLineageData> edges, String rootFqn, String rootType) {
    return edges.stream()
        .filter(
            edge ->
                edge.getFromEntity() == null
                    || !rootFqn.equals(edge.getFromEntity().getFullyQualifiedName())
                    || nullOrEmpty(rootType)
                    || rootType.equals(edge.getFromEntity().getType()))
        .toList();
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

    LineageCacheKey cacheKey =
        LineageCacheKey.fromRequest(request, root == null ? null : root.getId());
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
      LineageCacheKey cacheKey =
          LineageCacheKey.fromRequest(request, root == null ? null : root.getId());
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
   * Drops every cached lineage graph whose root, nodes, or edges reference the given FQN.
   * Called when a lineage edge touching this FQN is added or deleted.
   */
  public void invalidateLineageCacheForFqn(String fqn) {
    if (!config.isEnableCaching() || nullOrEmpty(fqn)) {
      return;
    }
    cache.invalidateIfGraphContains(fqn);
  }

  /** Drops the entire lineage graph cache. */
  public void invalidateAllLineageCache() {
    if (!config.isEnableCaching()) {
      return;
    }
    cache.invalidateAll();
  }

  /**
   * Applies node-level filters in-memory on unfiltered result while preserving paths.
   * This method filters nodes based on the queryFilter and traces paths from root to matching nodes.
   */
  protected SearchLineageResult applyInMemoryFiltersWithPathPreservation(
      SearchLineageResult unfilteredResult, SearchLineageRequest request) {

    if (unfilteredResult == null || request == null) {
      return unfilteredResult;
    }

    String queryFilter = request.getQueryFilter();
    if (nullOrEmpty(queryFilter)) {
      return unfilteredResult;
    }

    List<Map<String, QueryFilterParser.FieldMatch>> parsedFilter =
        QueryFilterParser.parseTypedFilterClauses(queryFilter);

    Set<String> matchingNodes = new HashSet<>();
    matchingNodes.add(request.getFqn()); // Always include root

    for (Map.Entry<String, NodeInformation> entry : unfilteredResult.getNodes().entrySet()) {
      if (matchesNodeFilter(entry.getValue(), parsedFilter)) {
        matchingNodes.add(entry.getKey());
      }
    }

    // Use LineagePathPreserver to trace paths and preserve edges
    return LineagePathPreserver.preservePathsWithEdges(
        unfilteredResult, request.getFqn(), matchingNodes);
  }

  /**
   * Checks if a node matches the pre-parsed filter criteria (in-memory).
   *
   * @param node The node to check
   * @param parsedFilter Pre-parsed filter (field -> values)
   * @return true if the node matches the filter, false otherwise
   */
  @SuppressWarnings("unchecked")
  protected boolean matchesNodeFilter(
      NodeInformation node, Map<String, List<String>> parsedFilter) {
    if (node == null
        || node.getEntity() == null
        || parsedFilter == null
        || parsedFilter.isEmpty()) {
      return false;
    }

    // Entity is already stored as Map<String, Object> from ES response — avoid Jackson round-trip
    Map<String, Object> entityMap;
    if (node.getEntity() instanceof Map) {
      entityMap = (Map<String, Object>) node.getEntity();
    } else {
      entityMap = JsonUtils.getMap(node.getEntity());
    }
    return QueryFilterParser.matchesFilter(entityMap, parsedFilter);
  }

  @SuppressWarnings("unchecked")
  protected boolean matchesNodeFilter(
      NodeInformation node, List<Map<String, QueryFilterParser.FieldMatch>> parsedFilter) {
    if (node == null
        || node.getEntity() == null
        || parsedFilter == null
        || parsedFilter.isEmpty()) {
      return false;
    }

    Map<String, Object> entityMap;
    if (node.getEntity() instanceof Map) {
      entityMap = (Map<String, Object>) node.getEntity();
    } else {
      entityMap = JsonUtils.getMap(node.getEntity());
    }

    return QueryFilterParser.matchesTypedFilterClauses(entityMap, parsedFilter);
  }

  /**
   * Checks if a node matches the filter criteria (in-memory).
   * Convenience method that parses the query filter string.
   *
   * @param node The node to check
   * @param queryFilter The query filter (ES Query DSL JSON or simple query string)
   * @return true if the node matches the filter, false otherwise
   * Parses ES Query DSL or query strings and matches against entity fields.
   */
  @SuppressWarnings("unchecked")
  protected boolean matchesNodeFilter(NodeInformation node, String queryFilter) {
    if (node == null || node.getEntity() == null || nullOrEmpty(queryFilter)) {
      return false;
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> entityMap =
        node.getEntity() instanceof Map
            ? (Map<String, Object>) node.getEntity()
            : JsonUtils.getMap(node.getEntity());
    return QueryFilterParser.matchesFilter(entityMap, queryFilter);
  }

  protected SearchLineageResult applyInMemoryFiltersWithPathPreservationForEntityCount(
      SearchLineageResult unfilteredResult, EntityCountLineageRequest request) {

    if (unfilteredResult == null || request == null) {
      return unfilteredResult;
    }

    String queryFilter = request.getQueryFilter();
    if (nullOrEmpty(queryFilter)) {
      return unfilteredResult;
    }

    List<Map<String, QueryFilterParser.FieldMatch>> parsedFilter =
        QueryFilterParser.parseTypedFilterClauses(queryFilter);

    Set<String> matchingNodes = new HashSet<>();
    matchingNodes.add(request.getFqn());

    for (Map.Entry<String, NodeInformation> entry : unfilteredResult.getNodes().entrySet()) {
      if (matchesNodeFilter(entry.getValue(), parsedFilter)) {
        matchingNodes.add(entry.getKey());
      }
    }

    // Preserve edges for path context
    SearchLineageResult preservedResult =
        LineagePathPreserver.preservePathsWithEdges(
            unfilteredResult, request.getFqn(), matchingNodes);

    // For table view, only show matching nodes (not intermediate path nodes)
    // Keep only nodes that actually match the filter + root
    Map<String, NodeInformation> filteredNodes = new HashMap<>();
    for (String nodeFqn : matchingNodes) {
      if (preservedResult.getNodes().containsKey(nodeFqn)) {
        filteredNodes.put(nodeFqn, preservedResult.getNodes().get(nodeFqn));
      }
    }
    preservedResult.setNodes(filteredNodes);

    return applyEntityCountPagination(preservedResult, request);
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
          "entityType",
          "upstreamLineage.fromEntity.type",
          "upstreamLineage.fromEntity.fqnHash",
          "upstreamLineage.fromEntity.fullyQualifiedName",
          "upstreamLineage.createdAt",
          "upstreamLineage.updatedAt");

  /**
   * The page's whole documents, with the fields the caller asked for. The root keeps the document
   * it was loaded with; an upstream walk also passes through it, but only with the walk's fields.
   */
  protected Map<String, Map<String, Object>> pageDocuments(
      List<String> pageFqns, EntityCountLineageRequest request, SearchLineageResult result)
      throws IOException {
    Map<String, Map<String, Object>> documents = new HashMap<>();
    NodeInformation root = result.getNodes().get(request.getFqn());
    if (root != null) {
      documents.put(request.getFqn(), JsonUtils.getMap(root.getEntity()));
    }
    Set<String> hashes = new HashSet<>();
    for (String fqn : pageFqns) {
      if (!documents.containsKey(fqn)) {
        hashes.add(FullyQualifiedName.buildHash(fqn));
      }
    }
    if (!hashes.isEmpty()) {
      documents.putAll(documentsByHash(hashes, request));
    }
    return documents;
  }

  /** Whole documents for these FQN hashes, with the fields the request asked for, keyed by FQN. */
  protected abstract Map<String, Map<String, Object>> documentsByHash(
      Set<String> hashes, EntityCountLineageRequest request) throws IOException;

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
