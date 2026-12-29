package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_NODE_KEY;
import static org.openmetadata.service.search.SearchUtils.PIPELINE_AS_EDGE_KEY;
import static org.openmetadata.service.search.SearchUtils.buildDirectionToFqnSet;
import static org.openmetadata.service.search.SearchUtils.getRelationshipRef;
import static org.openmetadata.service.search.SearchUtils.getUpstreamLineageListIfExist;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;
import static org.openmetadata.service.util.LineageUtil.getNodeInformation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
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
import org.openmetadata.schema.type.LayerPaging;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ColumnMetadataCache.EntityDocumentFetcher;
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
  protected static final String DOCUMENT_ID = LineageDepthWalk.DOCUMENT_ID;

  /** The field each traversal key matches when the hop starts from the root, by its id. */
  private static final Map<String, String> ROOT_ID_KEYS =
      Map.of(
          FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, DOCUMENT_ID,
          DOWNSTREAM_NODE_KEY, "upstreamLineage.fromEntity.id.keyword",
          PIPELINE_AS_EDGE_KEY, "upstreamLineage.pipeline.id.keyword");

  protected final LineageGraphConfiguration config;
  protected final LineageStrategySelector strategySelector;
  protected final LineageGraphCache cache;

  private final LineageDepthWalk depthWalk =
      new LineageDepthWalk(
          this::walkHop,
          this::documentsById,
          this::documentsByHash,
          LineageEntities::firstExisting);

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
   * Orders a node's upstream edges the way the downstream search sorts hits (lower-cased name, then
   * fqnHash) and the UI lays them out, so a next page continues where the last one ended
   * (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
   */
  protected List<EsLineageData> sortUpstreamByName(List<EsLineageData> upstreamEntities) {
    return upstreamEntities.stream()
        .map(data -> Map.entry(childSortKey(fromFqn(data), fromFqnHash(data)), data))
        .sorted(Map.Entry.comparingByKey())
        .map(Map.Entry::getValue)
        .toList();
  }

  /**
   * The key a node's children are ordered by: lower-cased name, then fqnHash. The separator sorts
   * below every character, so a name orders before any longer name it prefixes.
   */
  static String childSortKey(String fqn, String fqnHash) {
    String hash = nullOrEmpty(fqnHash) ? FullyQualifiedName.buildHash(fqn) : fqnHash;
    return entityNameOf(fqn) + '\u0000' + hash;
  }

  private static String fromFqn(EsLineageData data) {
    String fqn = data.getFromEntity() == null ? null : data.getFromEntity().getFullyQualifiedName();
    return fqn == null ? "" : fqn;
  }

  private static String fromFqnHash(EsLineageData data) {
    return data.getFromEntity() == null ? null : data.getFromEntity().getFqnHash();
  }

  /** Lower-cased like the {@code name.keyword} normalizer the downstream search sorts on. */
  static String entityNameOf(String fqn) {
    String name = "";
    if (!nullOrEmpty(fqn)) {
      String[] parts = FullyQualifiedName.split(fqn);
      name = FullyQualifiedName.unquoteName(parts[parts.length - 1]).toLowerCase(Locale.ROOT);
    }
    return name;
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
      depthWalk.forget();
    }
  }

  /** Drops the entire lineage graph cache. */
  public void invalidateAllLineageCache() {
    cache.invalidateAll();
    depthWalk.forget();
  }

  /**
   * Drops what a deleted, soft-deleted or restored asset can leave stale: every cached lineage page,
   * since any root's page may list the asset, and every walk.
   */
  public void invalidateLineageCacheAfterDelete() {
    cache.invalidateEveryRoot();
    depthWalk.forget();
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

  /** Whole documents for at most one search window of entity ids, keyed by id. */
  protected abstract Map<String, Map<String, Object>> documentsById(
      Set<String> ids, List<String> includeFields, Boolean includeDeleted) throws IOException;

  /** Whole documents for at most one search window of FQN hashes, keyed by FQN. */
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

  /** The nodes a walk reaches; see {@link LineageDepthWalk#depths}. */
  protected LineageDepths walkDepths(LineageWalkKey key, Set<String> counted) throws IOException {
    return depthWalk.depths(key, counted);
  }

  /**
   * Builds one entity-count page into {@code result} and returns its direction's counts by depth.
   * The page is cut, by depth then name, from the walked nodes that match the request's node-level
   * filter; whole documents and edges are loaded for that page only.
   */
  protected Map<Integer, Integer> entityCountPage(
      SearchLineageResult result, EntityCountLineageRequest request, Set<String> counted)
      throws IOException {
    boolean nodeFilter = hasNodeLevelFilters(request.getQueryFilter());
    int depth =
        nodeFilter
            ? getTraversalDepth(request.getNodeDepth(), request.getMaxDepth())
            : readDepth(request.getNodeDepth(), request.getMaxDepth());
    LineageDepths depths = walkDepths(walkKey(request, request.getDirection(), depth), counted);
    Collection<String> shown = shownNodes(depths, depth, request.getQueryFilter(), counted);
    Map<String, Integer> depthByFqn = new HashMap<>();
    shown.forEach(fqn -> depthByFqn.put(fqn, depths.depthOf(fqn)));
    List<String> page =
        paginateList(
            sortEntityFqnsByDepthThenName(new ArrayList<>(shown), depthByFqn),
            Optional.ofNullable(request.getFrom()).orElse(0),
            Optional.ofNullable(request.getSize()).orElse(50));

    // A page node's edges toward the root are drawn from wherever in the walk they start, so a
    // node a filter shows keeps them even when its neighbour on that side is filtered out.
    Set<String> walked = new HashSet<>(depths.within(depth, counted));
    walked.add(request.getFqn());
    Map<String, Map<String, Object>> documents =
        depthWalk.pageDocuments(
            page,
            request.getIncludeSourceFields().stream().toList(),
            rootDocument(request, result),
            depths);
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
      addEdgesTowardRoot(result, request, page, walked, depths);
    }
    LineageUtil.replaceWithEntityLevelTagsBatch(pageEntityDocuments(result));
    return depths.countByDepth(shown);
  }

  /** The root's document as it was loaded, which the page keeps. */
  private static Map<String, Map<String, Object>> rootDocument(
      EntityCountLineageRequest request, SearchLineageResult result) {
    NodeInformation root = result.getNodes().get(request.getFqn());
    return root == null ? Map.of() : Map.of(request.getFqn(), JsonUtils.getMap(root.getEntity()));
  }

  /** The fields that place an upstream page node's edge toward the root, held by its child. */
  private static final List<String> CHILD_EDGE_FIELDS =
      List.of("id", Entity.FIELD_ENTITY_TYPE, FQN_FIELD, "upstreamLineage");

  /**
   * Draws each upstream page node's edges to its walked children. An edge is held by its child's
   * document, so the children are read: the root, and the walked nodes with an edge from the page.
   * The search keeps only walked nodes, so a widely used parent's other children, outside this
   * lineage, are never read.
   */
  private void addEdgesTowardRoot(
      SearchLineageResult result,
      EntityCountLineageRequest request,
      List<String> page,
      Set<String> walked,
      LineageDepths depths)
      throws IOException {
    if (!page.isEmpty()) {
      List<Map<String, Object>> children = new ArrayList<>(rootDocument(request, result).values());
      Set<String> pageHashes =
          page.stream().map(FullyQualifiedName::buildHash).collect(Collectors.toSet());
      for (String walkedOnly : walkedNodeFilters(walked, request.getFqn(), depths)) {
        children.addAll(
            walkHop(
                LineageDirection.DOWNSTREAM,
                hopTerms(Set.of(DOWNSTREAM_NODE_KEY), pageHashes, null),
                walkedOnly,
                Boolean.TRUE.equals(request.getIncludeDeleted()),
                CHILD_EDGE_FIELDS));
      }
      Set<String> pageFqns = new HashSet<>(page);
      children.stream()
          .filter(child -> walked.contains(String.valueOf(child.get(FQN_FIELD))))
          .forEach(child -> addEntityCountEdges(result, child, request, pageFqns));
    }
  }

  /**
   * Filters that keep only the walked nodes other than the root, in batches a terms query takes: by
   * id, or by FQN hash for a node the walk read without an id.
   */
  private static List<String> walkedNodeFilters(
      Set<String> walked, String rootFqn, LineageDepths depths) {
    List<String> ids = new ArrayList<>();
    List<String> hashes = new ArrayList<>();
    walked.stream()
        .filter(fqn -> !fqn.equals(rootFqn))
        .forEach(
            fqn ->
                Optional.ofNullable(depths.idOf(fqn))
                    .ifPresentOrElse(
                        ids::add, () -> hashes.add(FullyQualifiedName.buildHash(fqn))));
    return Stream.concat(
            batches(ids).stream().map(batch -> termsFilter(DOCUMENT_ID, batch)),
            batches(hashes).stream()
                .map(batch -> termsFilter(FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, batch)))
        .toList();
  }

  private static String termsFilter(String field, Set<String> values) {
    return JsonUtils.pojoToJson(
        Map.of(
            "query",
            Map.of("bool", Map.of("filter", List.of(Map.of("terms", Map.of(field, values)))))));
  }

  /**
   * Counts by depth, in one direction, of the nodes a walk reaches within {@code key.depth()} that
   * match {@code queryFilter}'s node-level filter and {@code counted} holds.
   */
  protected Map<Integer, Integer> walkedDepthCounts(
      LineageWalkKey key, String queryFilter, Set<String> counted) throws IOException {
    LineageDepths depths = walkDepths(key, counted);
    return depths.countByDepth(shownNodes(depths, key.depth(), queryFilter, counted));
  }

  /**
   * The pagination info of an entity-count page: its own direction's counts as the page counted
   * them, the other direction's walked to the depth the request asks there.
   */
  protected LineagePaginationInfo entityCountPaginationInfo(
      EntityCountLineageRequest request,
      Map<Integer, Integer> pageDirectionCounts,
      LineageVisibility visibility)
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
                    walkKey(request, direction, depth),
                    request.getQueryFilter(),
                    visibility.countedIn(direction)));
      }
      counts.put(direction, directionCounts);
    }
    return buildPaginationInfo(
        counts.get(LineageDirection.UPSTREAM), counts.get(LineageDirection.DOWNSTREAM));
  }

  public LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType)
      throws IOException {
    return getLineagePaginationInfo(
        fqn, upstreamDepth, downstreamDepth, queryFilter, includeDeleted, entityType, null, null);
  }

  public LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime)
      throws IOException {
    return getLineagePaginationInfo(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        includeDeleted,
        entityType,
        startTime,
        endTime,
        null);
  }

  /** Counts from {@code rootId} when the caller resolved it, else from the root found by FQN. */
  public LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime,
      UUID resolvedRootId)
      throws IOException {
    return getLineagePaginationInfo(
        new SearchLineageRequest()
            .withFqn(fqn)
            .withUpstreamDepth(upstreamDepth)
            .withDownstreamDepth(downstreamDepth)
            .withQueryFilter(queryFilter)
            .withIncludeDeleted(includeDeleted)
            .withEntityType(entityType)
            .withStartTime(startTime)
            .withEndTime(endTime)
            .withRootId(resolvedRootId),
        LineageVisibility.EVERYTHING);
  }

  /**
   * The pagination info of the lineage {@code counted} describes (its root, depths, filter and time
   * window), counting in each direction only the nodes {@code visibility} counts there. Counts from
   * its root id when the caller resolved it, else from the root found by FQN.
   */
  public LineagePaginationInfo getLineagePaginationInfo(
      SearchLineageRequest counted, LineageVisibility visibility) throws IOException {
    SearchLineageRequest rooted =
        JsonUtils.deepCopy(counted, SearchLineageRequest.class).withRootId(resolvedRootId(counted));
    return buildPaginationInfo(
        directionCounts(rooted, LineageDirection.UPSTREAM, counted.getUpstreamDepth(), visibility),
        directionCounts(
            rooted, LineageDirection.DOWNSTREAM, counted.getDownstreamDepth(), visibility));
  }

  private UUID resolvedRootId(SearchLineageRequest counted) throws IOException {
    return counted.getRootId() != null
        ? counted.getRootId()
        : LineageUtil.selectLineageRoot(
                rootCandidates(
                    counted.getFqn(), counted.getEntityType(), LineageUtil.ROOT_SOURCE_FIELDS))
            .map(AbstractLineageGraphBuilder::rootIdOf)
            .orElse(null);
  }

  /** One direction's counts of a rooted lineage, by depth, with the root at depth 0. */
  private Map<Integer, Integer> directionCounts(
      SearchLineageRequest rooted,
      LineageDirection direction,
      int depth,
      LineageVisibility visibility)
      throws IOException {
    Map<Integer, Integer> counts = new HashMap<>(Map.of(0, 1));
    if (depth > 0) {
      counts.putAll(
          walkedDepthCounts(
              new LineageWalkKey(
                  rooted.getFqn(),
                  rooted.getRootId(),
                  direction,
                  depth,
                  getStructuralFilterOnly(rooted.getQueryFilter()),
                  Boolean.TRUE.equals(rooted.getIncludeDeleted()),
                  isConnectedVia(rooted.getEntityType()),
                  rooted.getStartTime(),
                  rooted.getEndTime()),
              rooted.getQueryFilter(),
              visibility.countedIn(direction)));
    }
    return counts;
  }

  /** The documents a lineage root may be, by its FQN and, when given, its entity type. */
  protected abstract List<Map<String, Object>> rootCandidates(
      String fqn, String entityType, List<String> fields) throws IOException;

  /** The walk key for {@code direction} of an entity-count request, its page and its counts. */
  protected LineageWalkKey walkKey(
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

  private Collection<String> shownNodes(
      LineageDepths depths, int depth, String queryFilter, Set<String> counted) throws IOException {
    List<String> reached = depths.within(depth, counted);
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

  /** What a domain-only caller's walk is narrowed by. */
  static final String DOMAINS_FQN_FIELD = "domains.fullyQualifiedName";

  protected LineageVisibility.Graph searchScopedGraph(
      SearchLineageRequest request,
      BiFunction<SearchLineageResult, Set<String>, LineageVisibility> resolveVisibility,
      LineageWalk searchPage,
      LineageWalk walkLineage,
      BiFunction<SearchLineageResult, SearchLineageRequest, SearchLineageResult> filterColumns)
      throws IOException {
    boolean filtered = pagesFromWholeLineage(request);
    SearchLineageRequest fullRequest =
        filtered ? filteredWalkRequest(request) : pagingCountWalkRequest(request);
    fullRequest.getIncludeSourceFields().add(DOMAINS_FQN_FIELD);
    SearchLineageResult walk = walkLineage.walk(fullRequest);
    return filtered
        ? filteredGraph(request, walk, resolveVisibility, filterColumns)
        : pagedGraph(request, walk, resolveVisibility, searchPage);
  }

  /**
   * A filtered page, cut from {@code walk} and decided on it: the page is selected first, so its
   * own nodes are decided first, as a depth-based page's are.
   */
  private LineageVisibility.Graph filteredGraph(
      SearchLineageRequest request,
      SearchLineageResult walk,
      BiFunction<SearchLineageResult, Set<String>, LineageVisibility> resolveVisibility,
      BiFunction<SearchLineageResult, SearchLineageRequest, SearchLineageResult> filterColumns)
      throws IOException {
    FilteredSelection selected = selectFiltered(request, walk);
    LineageVisibility visibility =
        resolveVisibility.apply(walk, selected.selection().shown().keySet());
    SearchLineageResult page =
        filterColumns.apply(filteredPage(request, walk, selected, visibility), request);
    return new LineageVisibility.Graph(page, visibility);
  }

  /** A page searched layer by layer, its nodes decided first and its counts taken on {@code walk}. */
  private LineageVisibility.Graph pagedGraph(
      SearchLineageRequest request,
      SearchLineageResult walk,
      BiFunction<SearchLineageResult, Set<String>, LineageVisibility> resolveVisibility,
      LineageWalk searchPage)
      throws IOException {
    SearchLineageResult page = searchPage.walk(request);
    Set<String> pageNodes =
        page == null || page.getNodes() == null ? Set.of() : page.getNodes().keySet();
    LineageVisibility visibility = resolveVisibility.apply(walk, pageNodes);
    countVisiblePaging(page, walk, visibility);
    return new LineageVisibility.Graph(page, visibility);
  }

  private static SearchLineageRequest pagingCountWalkRequest(SearchLineageRequest request) {
    SearchLineageRequest walk = JsonUtils.deepCopy(request, SearchLineageRequest.class);
    if (request.getDirection() == LineageDirection.UPSTREAM
        || (request.getDirection() == null && request.getUpstreamDepth() > 0)) {
      // The final upstream node still reports its immediate neighbours for expansion.
      walk.setUpstreamDepth(
          (int) Math.max(1, Math.min(Integer.MAX_VALUE, (long) request.getUpstreamDepth() + 1)));
    }
    if (request.getDirection() == LineageDirection.DOWNSTREAM) {
      walk.setDownstreamDepth(Math.max(1, request.getDownstreamDepth()));
    }
    return walk.withLayerFrom(0)
        .withLayerSize(MAX_SEARCH_HITS)
        .withIncludeSourceFields(new HashSet<>(GRAPH_WALK_FIELDS));
  }

  static void countVisiblePaging(
      SearchLineageResult page, SearchLineageResult walk, LineageVisibility visibility) {
    Set<String> visible = visibility.graphNodes();
    if (visible != null && page.getNodes() != null) {
      Map<String, Set<String>> upstream = visibleNeighbours(walk.getUpstreamEdges(), visible, true);
      Map<String, Set<String>> downstream =
          visibleNeighbours(walk.getDownstreamEdges(), visible, false);
      page.getNodes()
          .forEach((fqn, node) -> restrictPaging(node.getPaging(), fqn, upstream, downstream));
    }
  }

  private static Map<String, Set<String>> visibleNeighbours(
      Map<String, EsLineageData> edges, Set<String> visible, boolean upstream) {
    Map<String, Set<String>> neighbours = new HashMap<>();
    if (edges != null) {
      for (EsLineageData edge : edges.values()) {
        addVisibleNeighbour(neighbours, edge, visible, upstream);
      }
    }
    return neighbours;
  }

  private static void addVisibleNeighbour(
      Map<String, Set<String>> neighbours,
      EsLineageData edge,
      Set<String> visible,
      boolean upstream) {
    String from = LineageDomainFilter.edgeFqn(edge.getFromEntity());
    String to = LineageDomainFilter.edgeFqn(edge.getToEntity());
    String child = upstream ? from : to;
    if (child != null && visible.contains(child)) {
      String parent = upstream ? to : from;
      if (parent != null && visible.contains(parent)) {
        neighbours.computeIfAbsent(parent, key -> new HashSet<>()).add(child);
      }
    }
  }

  private static void restrictPaging(
      LayerPaging paging,
      String fqn,
      Map<String, Set<String>> upstream,
      Map<String, Set<String>> downstream) {
    if (paging != null && paging.getEntityUpstreamCount() != null) {
      paging.setEntityUpstreamCount(
          Math.min(paging.getEntityUpstreamCount(), upstream.getOrDefault(fqn, Set.of()).size()));
    }
    if (paging != null && paging.getEntityDownstreamCount() != null) {
      paging.setEntityDownstreamCount(
          Math.min(
              paging.getEntityDownstreamCount(), downstream.getOrDefault(fqn, Set.of()).size()));
    }
  }

  /**
   * The lineage that matches a node-level filter (service, domain, owner, name...). The walk covers
   * the whole graph within the requested depth, so a match is found wherever it sits. A graph page
   * is cut only after the filter is applied; any other caller gets every kept node and every edge
   * between them. See {@link FilteredLineagePage}.
   */
  protected SearchLineageResult searchFilteredLineage(
      SearchLineageRequest request, LineageWalk lineageWalk) throws IOException {
    SearchLineageResult walk = cachedOrWalk(filteredWalkRequest(request), lineageWalk);
    return filteredPage(request, walk, selectFiltered(request, walk), LineageVisibility.EVERYTHING);
  }

  /** A filtered lineage and the part of it a request shows. */
  private record FilteredSelection(
      FilteredLineagePage page, FilteredLineagePage.Selection selection) {}

  private FilteredSelection selectFiltered(SearchLineageRequest request, SearchLineageResult walk)
      throws IOException {
    Set<String> matches = matchingFqns(walk, request);
    FilteredLineagePage page = FilteredLineagePage.of(walk, request.getFqn(), matches);
    String parentFqn = request.getParentFqn() == null ? request.getFqn() : request.getParentFqn();
    FilteredLineagePage.Selection selection =
        Boolean.TRUE.equals(request.getGraphPage())
            ? page.select(parentFqn, request.getLayerFrom(), request.getLayerSize())
            : page.all();
    return new FilteredSelection(page, selection);
  }

  private SearchLineageResult filteredPage(
      SearchLineageRequest request,
      SearchLineageResult walk,
      FilteredSelection selected,
      LineageVisibility visibility)
      throws IOException {
    return filteredResult(
        selected.page(),
        selected.selection(),
        shownDocuments(selected.selection().shown().keySet(), walk, request),
        request,
        visibility.graphNodes());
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
      SearchLineageRequest request,
      Set<String> visible) {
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
                    page.downstreamCount(fqn, visible),
                    page.upstreamCount(fqn, visible),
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

  /**
   * The depth the walk that decides an entity-count request reads in its own direction: its
   * traversal depth, or its node depth when that lies past it, since a page without a node-level
   * filter is searched down to its node depth. A page with one is read only to its traversal depth,
   * so the walk may read deeper than that page: that costs more reads, and a node the caller cannot
   * view past the page's depth only makes the direction counted over its decided nodes.
   */
  public static int readDepth(Integer nodeDepth, Integer maxDepth) {
    int requested = nodeDepth == null ? 0 : nodeDepth;
    return Math.max(traversalDepth(nodeDepth, maxDepth), requested);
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
    return SearchLineagePermissionFilter.requestedDepth(request, direction);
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
