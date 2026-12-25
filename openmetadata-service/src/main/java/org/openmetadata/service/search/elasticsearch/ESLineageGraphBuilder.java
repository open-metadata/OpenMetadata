package org.openmetadata.service.search.elasticsearch;

import static org.openmetadata.common.utils.CommonUtil.collectionOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchUtils.GRAPH_AGGREGATION;
import static org.openmetadata.service.search.SearchUtils.getLineageDirection;
import static org.openmetadata.service.search.SearchUtils.getRelationshipRef;
import static org.openmetadata.service.search.SearchUtils.getUpstreamLineageListIfExist;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;
import static org.openmetadata.service.search.elasticsearch.ElasticSearchClient.SOURCE_FIELDS_TO_EXCLUDE;
import static org.openmetadata.service.util.LineageUtil.getNodeInformation;

import com.nimbusds.jose.util.Pair;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.aggregations.StringTermsAggregate;
import es.co.elastic.clients.elasticsearch._types.aggregations.StringTermsBucket;
import es.co.elastic.clients.elasticsearch._types.aggregations.TopHitsAggregation;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.Hit;
import es.co.elastic.clients.json.JsonData;
import java.io.IOException;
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
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LayerPaging;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ColumnFilterMatcher;
import org.openmetadata.service.search.ColumnMetadataCache;
import org.openmetadata.service.search.LineagePathPreserver;
import org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder;
import org.openmetadata.service.search.lineage.LineageDocuments;
import org.openmetadata.service.search.lineage.LineageGraphCache;
import org.openmetadata.service.search.lineage.LineageGraphConfiguration;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.lineage.MissingLineageEntityException;
import org.openmetadata.service.search.lineage.StoredSpelling;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.LineageUtil;

@Slf4j
public class ESLineageGraphBuilder
    extends org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder
    implements LineageDocuments {

  private static final String ID_FIELD = "id";
  private static final String VALUES = "values";
  private static final String ONE_OF_THEM = "one";
  private static final String WITHOUT = "without";
  private static final List<String> COLUMN_METADATA_SOURCE_FIELDS =
      List.of(
          "fullyQualifiedName",
          "columns.name",
          "columns.fullyQualifiedName",
          "columns.tags.tagFQN",
          "columns.tags.source");

  private final ElasticsearchClient esClient;

  public ESLineageGraphBuilder(ElasticsearchClient esClient) {
    this.esClient = esClient;
  }

  /** For a test that reads a walk back from a cache it supplies. */
  ESLineageGraphBuilder(
      ElasticsearchClient esClient, LineageGraphConfiguration config, LineageGraphCache cache) {
    super(config, cache);
    this.esClient = esClient;
  }

  public SearchLineageResult getPlatformLineage(String index, String queryFilter, boolean deleted)
      throws IOException {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());
    SearchResponse<JsonData> searchResponse =
        EsUtils.searchEntities(esClient, index, queryFilter, deleted);

    // Add Nodes
    searchResponse.hits().hits().stream()
        .map(
            hit ->
                hit.source() != null
                    ? collectionOrEmpty(EsUtils.jsonDataToMap(hit.source()))
                    : new HashMap<String, Object>())
        .forEach(
            sourceMap -> {
              String fqn = sourceMap.get(FQN_FIELD).toString();
              result.getNodes().putIfAbsent(fqn, getNodeInformation(sourceMap, null, null, 0));
              List<EsLineageData> upstreamLineageList = getUpstreamLineageListIfExist(sourceMap);
              for (EsLineageData esLineageData : upstreamLineageList) {
                result
                    .getUpstreamEdges()
                    .putIfAbsent(
                        esLineageData.getDocId(),
                        esLineageData.withToEntity(getRelationshipRef(sourceMap)));
              }
            });
    return result;
  }

  public SearchLineageResult getUpstreamLineage(SearchLineageRequest request) throws IOException {
    return getUpstreamLineage(request, Integer.MAX_VALUE);
  }

  private SearchLineageResult getUpstreamLineage(SearchLineageRequest request, int nodeLimit)
      throws IOException {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    fetchUpstreamNodesRecursively(
        request,
        result,
        Map.of(FullyQualifiedName.buildHash(request.getFqn()), request.getFqn()),
        request.getUpstreamDepth(),
        nodeLimit);
    return result;
  }

  private void fetchUpstreamNodesRecursively(
      SearchLineageRequest lineageRequest,
      SearchLineageResult result,
      Map<String, String> hasToFqnMap,
      int remainingDepth,
      int nodeLimit)
      throws IOException {
    if (remainingDepth < 0 || hasToFqnMap.isEmpty() || result.getNodes().size() > nodeLimit) {
      return;
    }

    validateLayerParameters(lineageRequest);

    Map<String, String> hasToFqnMapForLayer = new HashMap<>();
    Map<String, Set<String>> directionKeyAndValues =
        hopTerms(
            lineageRequest.getDirectionValue(),
            hasToFqnMap.keySet(),
            remainingDepth == lineageRequest.getUpstreamDepth()
                ? lineageRequest.getRootId()
                : null);
    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            lineageRequest.getDirection(),
            GLOBAL_SEARCH_ALIAS,
            lineageRequest.getUpstreamDepth() == remainingDepth
                ? null
                : lineageRequest.getQueryFilter(),
            GRAPH_AGGREGATION,
            directionKeyAndValues,
            0,
            10000,
            lineageRequest.getIncludeDeleted(),
            lineageRequest.getIncludeSourceFields().stream().toList(),
            SOURCE_FIELDS_TO_EXCLUDE);

    SearchResponse<JsonData> searchResponse = esClient.search(searchRequest, JsonData.class);
    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() != null) {
        Map<String, Object> esDoc = EsUtils.jsonDataToMap(hit.source());
        if (!esDoc.isEmpty()) {
          String fqn = esDoc.get(FQN_FIELD).toString();
          RelationshipRef toEntity = getRelationshipRef(esDoc);
          List<EsLineageData> upStreamEntities =
              getUpstreamLineageListIfExist(
                  esDoc, lineageRequest.getStartTime(), lineageRequest.getEndTime());
          int currentDepth = calculateCurrentDepth(lineageRequest, remainingDepth);
          result
              .getNodes()
              .putIfAbsent(
                  fqn, getNodeInformation(esDoc, null, upStreamEntities.size(), -1 * currentDepth));
          List<EsLineageData> paginatedUpstreamEntities =
              paginateList(
                  sortUpstreamByName(upStreamEntities),
                  lineageRequest.getLayerFrom(),
                  lineageRequest.getLayerSize());
          for (EsLineageData data : paginatedUpstreamEntities) {
            result.getUpstreamEdges().putIfAbsent(data.getDocId(), data.withToEntity(toEntity));
            String fromFqn = data.getFromEntity().getFullyQualifiedName();
            if (!result.getNodes().containsKey(fromFqn)) {
              hasToFqnMapForLayer.put(FullyQualifiedName.buildHash(fromFqn), fromFqn);
            }
          }
        }
      }
    }

    // Pipeline only needs one call to get connect entities, so remaining other are
    // just entities
    if (Boolean.TRUE.equals(lineageRequest.getIsConnectedVia())) {
      SearchLineageRequest newReq = JsonUtils.deepCopy(lineageRequest, SearchLineageRequest.class);
      Set<String> directionValue = getLineageDirection(lineageRequest.getDirection(), false);
      fetchUpstreamNodesRecursively(
          newReq.withDirectionValue(directionValue).withIsConnectedVia(false),
          result,
          hasToFqnMapForLayer,
          remainingDepth - 1,
          nodeLimit);
    } else {
      fetchUpstreamNodesRecursively(
          lineageRequest, result, hasToFqnMapForLayer, remainingDepth - 1, nodeLimit);
    }
  }

  public SearchLineageResult getDownstreamLineage(SearchLineageRequest lineageRequest)
      throws IOException {
    return getDownstreamLineage(lineageRequest, Integer.MAX_VALUE);
  }

  private SearchLineageResult getDownstreamLineage(
      SearchLineageRequest lineageRequest, int nodeLimit) throws IOException {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    fetchDownstreamNodesRecursively(
        lineageRequest,
        result,
        Map.of(FullyQualifiedName.buildHash(lineageRequest.getFqn()), lineageRequest.getFqn()),
        lineageRequest.getDownstreamDepth(),
        nodeLimit);
    return result;
  }

  private void fetchDownstreamNodesRecursively(
      SearchLineageRequest lineageRequest,
      SearchLineageResult result,
      Map<String, String> hasToFqnMap,
      int remainingDepth,
      int nodeLimit)
      throws IOException {
    if (remainingDepth <= 0 || hasToFqnMap.isEmpty() || result.getNodes().size() > nodeLimit) {
      return;
    }

    validateLayerParameters(lineageRequest);

    Map<String, String> hasToFqnMapForLayer = new HashMap<>();
    UUID hopRootId =
        remainingDepth == lineageRequest.getDownstreamDepth() ? lineageRequest.getRootId() : null;
    Map<String, Set<String>> directionKeyAndValues =
        hopTerms(lineageRequest.getDirectionValue(), hasToFqnMap.keySet(), hopRootId);
    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            lineageRequest.getDirection(),
            GLOBAL_SEARCH_ALIAS,
            lineageRequest.getQueryFilter(),
            GRAPH_AGGREGATION,
            directionKeyAndValues,
            lineageRequest.getLayerFrom(),
            lineageRequest.getLayerSize(),
            lineageRequest.getIncludeDeleted(),
            lineageRequest.getIncludeSourceFields().stream().toList(),
            SOURCE_FIELDS_TO_EXCLUDE);

    SearchResponse<JsonData> searchResponse = esClient.search(searchRequest, JsonData.class);

    // Process aggregations first
    StringTermsAggregate valueCountAgg =
        searchResponse.aggregations() != null
                && searchResponse.aggregations().get(GRAPH_AGGREGATION) != null
            ? searchResponse.aggregations().get(GRAPH_AGGREGATION).sterms()
            : null;

    if (valueCountAgg != null) {
      for (StringTermsBucket bucket : valueCountAgg.buckets().array()) {
        String fqnFromHash = hasToFqnMap.get(bucket.key().stringValue());
        if (!nullOrEmpty(bucket.key().stringValue())
            && fqnFromHash != null
            && result.getNodes().containsKey(fqnFromHash)) {
          NodeInformation nodeInformation = result.getNodes().get(fqnFromHash);
          nodeInformation.setPaging(
              new LayerPaging().withEntityDownstreamCount((int) bucket.docCount()));
          result.getNodes().put(fqnFromHash, nodeInformation);
        }
      }
    }

    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() != null) {
        Map<String, Object> entityMap = EsUtils.jsonDataToMap(hit.source());
        if (!entityMap.isEmpty()) {
          String fqn = entityMap.get(FQN_FIELD).toString();

          RelationshipRef toEntity = getRelationshipRef(entityMap);
          List<EsLineageData> upstreamEntities =
              getMatchingUpstreamLineageData(
                  entityMap,
                  hasToFqnMap.keySet(),
                  hopRootId,
                  lineageRequest.getStartTime(),
                  lineageRequest.getEndTime());
          // Time-window hard prune (point-in-time semantics): a candidate node is kept only when
          // at least one in-window edge connects it to the current frontier. Out-of-window edges
          // sever discovery of everything reachable only through them. This mirrors the upstream
          // traversal, where a parent is enqueued only when its connecting edge is in-window - both
          // directions honor the same invariant: a non-root node appears iff reached by an
          // in-window
          // edge. The window therefore does NOT participate in preservePaths (see schema docs).
          if (upstreamEntities.isEmpty()) {
            continue;
          }

          if (!result.getNodes().containsKey(fqn)) {
            hasToFqnMapForLayer.put(FullyQualifiedName.buildHash(fqn), fqn);
            int currentDepth = calculateCurrentDepth(lineageRequest, remainingDepth);
            result.getNodes().put(fqn, getNodeInformation(entityMap, 0, null, currentDepth));
          }

          for (EsLineageData esLineageData : upstreamEntities) {
            result
                .getDownstreamEdges()
                .putIfAbsent(esLineageData.getDocId(), esLineageData.withToEntity(toEntity));
          }
        }
      }
    }

    // Pipeline only needs one call to get connect entities, so remaining other are
    // just entities
    if (Boolean.TRUE.equals(lineageRequest.getIsConnectedVia())) {
      SearchLineageRequest newReq = JsonUtils.deepCopy(lineageRequest, SearchLineageRequest.class);
      Set<String> directionValue = getLineageDirection(lineageRequest.getDirection(), false);
      fetchDownstreamNodesRecursively(
          newReq.withDirectionValue(directionValue).withIsConnectedVia(false),
          result,
          hasToFqnMapForLayer,
          remainingDepth - 1,
          nodeLimit);
    } else {
      fetchDownstreamNodesRecursively(
          lineageRequest, result, hasToFqnMapForLayer, remainingDepth - 1, nodeLimit);
    }
  }

  public LineageVisibility.Graph searchScopedLineageGraph(
      SearchLineageRequest request,
      BiFunction<SearchLineageResult, Set<String>, LineageVisibility> resolveVisibility)
      throws IOException {
    boolean directional = request.getDirection() != null;
    return searchScopedGraph(
        request,
        resolveVisibility,
        directional ? this::searchLineageWithDirection : this::searchLineage,
        directional
            ? this::searchLineageWithDirectionAndStrategyInternal
            : this::searchLineageWithStrategyInternal,
        this::applyColumnFiltering);
  }

  public SearchLineageResult searchLineage(SearchLineageRequest lineageRequest) throws IOException {
    // Check cache first (if no path preservation or column filters)
    boolean needsPathPreservation = pagesFromWholeLineage(lineageRequest);
    boolean hasColumnFilter = !nullOrEmpty(lineageRequest.getColumnFilter());

    // Only use cache if no complex post-processing needed
    if (!needsPathPreservation && !hasColumnFilter) {
      java.util.Optional<SearchLineageResult> cached = checkCache(lineageRequest);
      if (cached.isPresent()) {
        LOG.debug("Cache hit for lineage query: {}", lineageRequest.getFqn());
        return cached.get();
      }
    }

    SearchLineageResult result;

    if (needsPathPreservation) {
      result = searchFilteredLineage(lineageRequest, this::searchLineageWithStrategyInternal);
    } else {
      // Use strategy-based execution for optimal performance
      result = searchLineageWithStrategyInternal(lineageRequest);
    }

    // Apply column filters
    if (hasColumnFilter) {
      result = applyColumnFiltering(result, lineageRequest);
    }

    // Cache result if eligible (no complex post-processing)
    if (!needsPathPreservation && !hasColumnFilter) {
      cacheResult(lineageRequest, result);
    }

    return result;
  }

  /**
   * Internal method that uses strategy pattern for lineage execution.
   * Estimates graph size and selects appropriate strategy.
   */
  private SearchLineageResult searchLineageWithStrategyInternal(SearchLineageRequest lineageRequest)
      throws IOException {
    try {
      return buildLineageGraphWithStrategy(lineageRequest);
    } catch (IllegalArgumentException | EntityNotFoundException e) {
      // A request the legacy path would reject the same way, e.g. a root that is not indexed.
      throw e;
    } catch (Exception e) {
      // Fallback to legacy implementation if strategy fails
      LOG.warn("Strategy-based lineage execution failed, falling back to legacy", e);
      return searchLineageInternal(lineageRequest);
    }
  }

  /**
   * Internal method to fetch lineage without path preservation logic.
   * This is the original searchLineage implementation.
   */
  private SearchLineageResult searchLineageInternal(SearchLineageRequest lineageRequest)
      throws IOException {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    // First, fetch and add the root entity with proper paging counts
    UUID rootId =
        addRootEntityWithPagingCounts(
            lineageRequest,
            result,
            lineageRequest.getUpstreamDepth() > 0,
            lineageRequest.getDownstreamDepth() > 0);

    // Deep copy to avoid mutating the caller's request object
    SearchLineageRequest internalRequest =
        JsonUtils.deepCopy(lineageRequest, SearchLineageRequest.class).withRootId(rootId);

    // Then fetch upstream lineage if upstreamDepth > 0
    if (internalRequest.getUpstreamDepth() > 0) {
      SearchLineageResult upstreamLineage =
          getUpstreamLineage(
              internalRequest
                  .withDirection(LineageDirection.UPSTREAM)
                  .withDirectionValue(
                      getLineageDirection(
                          LineageDirection.UPSTREAM, lineageRequest.getIsConnectedVia())));
      mergeNonRootNodes(upstreamLineage, result, lineageRequest.getFqn());
      result.getUpstreamEdges().putAll(upstreamLineage.getUpstreamEdges());
    }

    // Then fetch downstream lineage if downstreamDepth > 0
    if (internalRequest.getDownstreamDepth() > 0) {
      SearchLineageResult downstreamLineage =
          getDownstreamLineage(
              internalRequest
                  .withDirection(LineageDirection.DOWNSTREAM)
                  .withDirectionValue(
                      getLineageDirection(
                          LineageDirection.DOWNSTREAM, lineageRequest.getIsConnectedVia())));
      mergeNonRootNodes(downstreamLineage, result, lineageRequest.getFqn());
      result.getDownstreamEdges().putAll(downstreamLineage.getDownstreamEdges());
    }

    return result;
  }

  /**
   * {@code request} walked in its direction to decide what a caller may see of it. The walk stops
   * after the hop at which it holds more than {@code nodeLimit} nodes, the most nodes the caller
   * decides: nodes past that many are never decided, so reading on would change no decision, unless
   * nodes are left out of the walk afterwards, as a caller's domains do, which counts the nodes
   * decided instead. It is not sized or run through a graph strategy, which would estimate the
   * whole lineage first. A walk that stopped is not cached, so it never answers a request that
   * reads the whole lineage.
   */
  public SearchLineageResult walkLineage(SearchLineageRequest request, int nodeLimit)
      throws IOException {
    Optional<SearchLineageResult> cached = checkCache(request);
    SearchLineageResult walk =
        cached.isPresent() ? cached.get() : searchLineageWithDirectionInternal(request, nodeLimit);
    if (cached.isEmpty() && walk.getNodes().size() <= nodeLimit) {
      cacheResult(request, walk);
    }
    return walk;
  }

  public SearchLineageResult searchLineageWithDirection(SearchLineageRequest lineageRequest)
      throws IOException {
    // Check cache first (if no path preservation or column filters)
    boolean needsPathPreservation = pagesFromWholeLineage(lineageRequest);
    boolean hasColumnFilter = !nullOrEmpty(lineageRequest.getColumnFilter());

    // Only use cache if no complex post-processing needed
    if (!needsPathPreservation && !hasColumnFilter) {
      java.util.Optional<SearchLineageResult> cached = checkCache(lineageRequest);
      if (cached.isPresent()) {
        LOG.debug("Cache hit for lineage query (directional): {}", lineageRequest.getFqn());
        return cached.get();
      }
    }

    SearchLineageResult result;

    if (needsPathPreservation) {
      result =
          searchFilteredLineage(
              lineageRequest, this::searchLineageWithDirectionAndStrategyInternal);
    } else {
      // Use strategy-based execution for optimal performance
      result = searchLineageWithDirectionAndStrategyInternal(lineageRequest);
    }

    // Apply column filters
    if (hasColumnFilter) {
      result = applyColumnFiltering(result, lineageRequest);
    }

    // Cache result if eligible (no complex post-processing)
    if (!needsPathPreservation && !hasColumnFilter) {
      cacheResult(lineageRequest, result);
    }

    return result;
  }

  /**
   * Internal method that uses strategy pattern for directional lineage execution.
   * Estimates graph size and selects appropriate strategy.
   */
  private SearchLineageResult searchLineageWithDirectionAndStrategyInternal(
      SearchLineageRequest lineageRequest) throws IOException {
    try {
      return buildLineageGraphWithStrategy(lineageRequest);
    } catch (IllegalArgumentException | EntityNotFoundException e) {
      // A request the legacy path would reject the same way, e.g. a root that is not indexed.
      throw e;
    } catch (Exception e) {
      // Fallback to legacy implementation if strategy fails
      LOG.warn("Strategy-based lineage execution failed, falling back to legacy", e);
      return searchLineageWithDirectionInternal(lineageRequest);
    }
  }

  /**
   * Internal method to fetch lineage with direction without path preservation logic.
   * This is the original searchLineageWithDirection implementation.
   */
  private SearchLineageResult searchLineageWithDirectionInternal(
      SearchLineageRequest lineageRequest) throws IOException {
    return searchLineageWithDirectionInternal(lineageRequest, Integer.MAX_VALUE);
  }

  /**
   * {@code lineageRequest} walked in its direction, stopping after the hop at which the walk holds
   * more than {@code nodeLimit} nodes.
   */
  private SearchLineageResult searchLineageWithDirectionInternal(
      SearchLineageRequest lineageRequest, int nodeLimit) throws IOException {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    // First, fetch and add the root entity with proper paging counts
    UUID rootId =
        addRootEntityWithPagingCounts(
            lineageRequest,
            result,
            lineageRequest.getDirection() == LineageDirection.UPSTREAM,
            lineageRequest.getDirection() == LineageDirection.DOWNSTREAM);

    // Deep copy to avoid mutating the caller's request object
    SearchLineageRequest internalRequest =
        JsonUtils.deepCopy(lineageRequest, SearchLineageRequest.class).withRootId(rootId);

    // Based on direction, fetch only the requested lineage direction
    if (lineageRequest.getDirection() == null
        || lineageRequest.getDirection().equals(LineageDirection.UPSTREAM)) {
      if (lineageRequest.getUpstreamDepth() > 0) {
        SearchLineageResult upstreamLineage =
            getUpstreamLineage(
                internalRequest
                    .withDirection(LineageDirection.UPSTREAM)
                    .withDirectionValue(
                        getLineageDirection(
                            LineageDirection.UPSTREAM, lineageRequest.getIsConnectedVia())),
                nodeLimit);
        mergeNonRootNodes(upstreamLineage, result, lineageRequest.getFqn());
        result.getUpstreamEdges().putAll(upstreamLineage.getUpstreamEdges());
      }
    } else {
      if (lineageRequest.getDownstreamDepth() > 0) {
        SearchLineageResult downstreamLineage =
            getDownstreamLineage(
                internalRequest
                    .withDirection(LineageDirection.DOWNSTREAM)
                    .withDirectionValue(
                        getLineageDirection(
                            LineageDirection.DOWNSTREAM, lineageRequest.getIsConnectedVia())),
                nodeLimit);
        mergeNonRootNodes(downstreamLineage, result, lineageRequest.getFqn());
        result.getDownstreamEdges().putAll(downstreamLineage.getDownstreamEdges());
      }
    }

    return result;
  }

  private void mergeNonRootNodes(
      SearchLineageResult source, SearchLineageResult target, String rootFqn) {
    for (var entry : source.getNodes().entrySet()) {
      if (!entry.getKey().equals(rootFqn)) {
        target.getNodes().putIfAbsent(entry.getKey(), entry.getValue());
      }
    }
  }

  /**
   * The entity search lineage roots a request without an entity type on: the single live indexed
   * entity named {@code fqn}. Empty when nothing is indexed under the FQN.
   */
  public Optional<EntityReference> getLineageRoot(String fqn) throws IOException {
    return LineageUtil.lineageRoot(rootCandidates(fqn, null, LineageUtil.ROOT_SOURCE_FIELDS));
  }

  /** Adds the root; it carries its child count for each direction the caller asks for. */
  private UUID addRootEntityWithPagingCounts(
      SearchLineageRequest lineageRequest,
      SearchLineageResult result,
      boolean countUpstream,
      boolean countDownstream)
      throws IOException {
    final Map<String, Object> rootEntityMap =
        loadRootEntity(lineageRequest.getFqn(), ignored -> fetchRootEntity(lineageRequest));
    final UUID rootId = rootIdOf(rootEntityMap);

    if (!rootEntityMap.isEmpty()) {
      String rootFqn = rootEntityMap.get(FQN_FIELD).toString();
      List<EsLineageData> upstreamEntities =
          getUpstreamLineageListIfExist(
              rootEntityMap, lineageRequest.getStartTime(), lineageRequest.getEndTime());

      Integer upstreamCount = countUpstream ? upstreamEntities.size() : null;
      Integer downstreamCount =
          countDownstream
              ? countDownstreamEntities(lineageRequest.getFqn(), rootId, lineageRequest)
              : null;

      NodeInformation rootNode =
          getNodeInformation(rootEntityMap, downstreamCount, upstreamCount, 0);
      result.getNodes().put(rootFqn, rootNode);
    }
    return rootId;
  }

  /**
   * The root by the id the caller resolved; else among the entities sharing its FQN, the one of the
   * entity type it named; else the entity indexed under its FQN.
   */
  private Map<String, Object> fetchRootEntity(final SearchLineageRequest request)
      throws IOException {
    boolean typedLookup = request.getRootId() == null && !nullOrEmpty(request.getEntityType());
    return typedLookup
        ? LineageUtil.selectLineageRoot(
                rootCandidates(request.getFqn(), request.getEntityType(), null))
            .orElseThrow(() -> new MissingLineageEntityException(request.getFqn()))
        : fetchRootByKey(request);
  }

  /**
   * The lookup returns the hit under its own FQN, so a root indexed under another FQN (renamed since
   * the caller resolved its id) comes back null and is reported as not indexed.
   */
  private Map<String, Object> fetchRootByKey(final SearchLineageRequest request)
      throws IOException {
    boolean byId = request.getRootId() != null;
    String fqn = request.getFqn();
    return Optional.ofNullable(
            EsUtils.searchEntityByKey(
                esClient,
                null,
                GLOBAL_SEARCH_ALIAS,
                byId ? "_id" : FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
                Pair.of(
                    byId ? request.getRootId().toString() : FullyQualifiedName.buildHash(fqn), fqn),
                SOURCE_FIELDS_TO_EXCLUDE))
        .orElseThrow(() -> new MissingLineageEntityException(fqn));
  }

  private List<Map<String, Object>> rootCandidates(
      String fqn, String entityType, List<String> fields) throws IOException {
    SearchRequest request =
        EsUtils.getSearchRequest(
            (LineageDirection) null,
            GLOBAL_SEARCH_ALIAS,
            LineageUtil.entityTypeFilter(entityType),
            null,
            Map.of(
                FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, Set.of(FullyQualifiedName.buildHash(fqn))),
            0,
            LineageUtil.ROOT_CANDIDATES,
            null,
            fields,
            SOURCE_FIELDS_TO_EXCLUDE);
    SearchResponse<JsonData> response = esClient.search(request, JsonData.class);
    LineageUtil.rejectTimedOutSearch(response.timedOut(), GLOBAL_SEARCH_ALIAS);
    return response.hits().hits().stream()
        .filter(hit -> hit.source() != null)
        .map(hit -> EsUtils.jsonDataToMap(hit.source()))
        .toList();
  }

  private int countDownstreamEntities(String fqn, UUID rootId, SearchLineageRequest lineageRequest)
      throws IOException {
    Map<String, String> hasToFqnMap = Map.of(FullyQualifiedName.buildHash(fqn), fqn);
    Map<String, Set<String>> directionKeyAndValues =
        hopTerms(
            getLineageDirection(LineageDirection.DOWNSTREAM, lineageRequest.getIsConnectedVia()),
            hasToFqnMap.keySet(),
            rootId);

    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            LineageDirection.DOWNSTREAM,
            GLOBAL_SEARCH_ALIAS,
            lineageRequest.getQueryFilter(),
            GRAPH_AGGREGATION,
            directionKeyAndValues,
            0,
            0,
            lineageRequest.getIncludeDeleted(),
            lineageRequest.getIncludeSourceFields().stream().toList(),
            SOURCE_FIELDS_TO_EXCLUDE);

    SearchResponse<JsonData> response = esClient.search(searchRequest, JsonData.class);

    // Get count from aggregation like in fetchDownstreamNodesRecursively
    StringTermsAggregate valueCountAgg =
        response.aggregations() != null && response.aggregations().get(GRAPH_AGGREGATION) != null
            ? response.aggregations().get(GRAPH_AGGREGATION).sterms()
            : null;

    if (valueCountAgg != null) {
      for (StringTermsBucket bucket : valueCountAgg.buckets().array()) {
        String fqnFromHash = hasToFqnMap.get(bucket.key().stringValue());
        if (fqnFromHash != null && fqnFromHash.equals(fqn)) {
          return (int) bucket.docCount();
        }
      }
    }

    return 0;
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
    String fqn = counted.getFqn();
    int upstreamDepth = counted.getUpstreamDepth();
    int downstreamDepth = counted.getDownstreamDepth();
    String queryFilter = counted.getQueryFilter();
    boolean includeDeleted = Boolean.TRUE.equals(counted.getIncludeDeleted());
    String entityType = counted.getEntityType();
    Long startTime = counted.getStartTime();
    Long endTime = counted.getEndTime();
    UUID resolvedRootId = counted.getRootId();
    Set<String> countedUpstream = visibility.countedIn(LineageDirection.UPSTREAM);
    Set<String> countedDownstream = visibility.countedIn(LineageDirection.DOWNSTREAM);

    Map<Integer, Integer> upstreamDepthCounts = new HashMap<>();
    Map<Integer, Integer> downstreamDepthCounts = new HashMap<>();
    upstreamDepthCounts.put(0, 1);
    downstreamDepthCounts.put(0, 1);

    boolean hasNodeFilter = hasNodeLevelFilters(queryFilter);
    String countFilter = getStructuralFilterOnly(queryFilter);
    UUID rootId =
        resolvedRootId != null
            ? resolvedRootId
            : LineageUtil.selectLineageRoot(
                    rootCandidates(fqn, entityType, LineageUtil.ROOT_SOURCE_FIELDS))
                .map(AbstractLineageGraphBuilder::rootIdOf)
                .orElse(null);

    if (hasNodeFilter) {
      if (upstreamDepth > 0) {
        upstreamDepthCounts.putAll(
            getFilteredDepthCounts(
                fqn,
                rootId,
                LineageDirection.UPSTREAM,
                upstreamDepth,
                queryFilter,
                countFilter,
                includeDeleted,
                startTime,
                endTime,
                countedUpstream));
      }
      if (downstreamDepth > 0) {
        downstreamDepthCounts.putAll(
            getFilteredDepthCounts(
                fqn,
                rootId,
                LineageDirection.DOWNSTREAM,
                downstreamDepth,
                queryFilter,
                countFilter,
                includeDeleted,
                startTime,
                endTime,
                countedDownstream));
      }
    } else {
      if (upstreamDepth > 0) {
        upstreamDepthCounts.putAll(
            getDepthWiseEntityCounts(
                fqn,
                rootId,
                LineageDirection.UPSTREAM,
                upstreamDepth,
                countFilter,
                includeDeleted,
                isConnectedVia(entityType),
                startTime,
                endTime,
                countedUpstream));
      }
      if (downstreamDepth > 0) {
        downstreamDepthCounts.putAll(
            getDepthWiseEntityCounts(
                fqn,
                rootId,
                LineageDirection.DOWNSTREAM,
                downstreamDepth,
                countFilter,
                includeDeleted,
                isConnectedVia(entityType),
                startTime,
                endTime,
                countedDownstream));
      }
    }

    return buildPaginationInfo(upstreamDepthCounts, downstreamDepthCounts);
  }

  private Map<Integer, Integer> getFilteredDepthCounts(
      String fqn,
      UUID rootId,
      LineageDirection direction,
      int maxDepth,
      String queryFilter,
      String structuralFilter,
      boolean includeDeleted,
      Long startTime,
      Long endTime,
      Set<String> counted)
      throws IOException {
    Map<Integer, List<String>> entitiesByDepth =
        retainCounted(
            getAllEntitiesByDepth(
                fqn,
                rootId,
                direction,
                maxDepth,
                structuralFilter,
                includeDeleted,
                startTime,
                endTime,
                counted),
            counted);

    Set<String> allFqnHashes = new HashSet<>();
    for (List<String> fqns : entitiesByDepth.values()) {
      for (String entityFqn : fqns) {
        allFqnHashes.add(FullyQualifiedName.buildHash(entityFqn));
      }
    }

    Map<Integer, Integer> depthCounts = new LinkedHashMap<>();
    if (!allFqnHashes.isEmpty()) {
      Map<String, Object> matchingDocs = fetchMatchingEntities(allFqnHashes, queryFilter);
      depthCounts = countMatchingEntitiesByDepth(entitiesByDepth, matchingDocs.keySet());
    }
    return depthCounts;
  }

  public SearchLineageResult searchLineageByEntityCount(EntityCountLineageRequest request)
      throws IOException {
    return searchLineageByEntityCount(request, LineageVisibility.EVERYTHING);
  }

  /**
   * {@link #searchLineageByEntityCount(EntityCountLineageRequest)} with its page cut from, and its
   * counts taken over, only the nodes {@code visibility} counts in each direction.
   */
  public SearchLineageResult searchLineageByEntityCount(
      EntityCountLineageRequest request, LineageVisibility visibility) throws IOException {
    // The cache holds what is shown to a caller who sees every node; a page cut for one caller is
    // neither read from it nor put in it.
    boolean cacheable =
        !hasNodeLevelFilters(request.getQueryFilter())
            && nullOrEmpty(request.getColumnFilter())
            && visibility.isEverything();
    Optional<SearchLineageResult> cached =
        cacheable ? checkEntityCountCache(request) : Optional.empty();
    cached.ifPresent(
        hit ->
            LOG.debug(
                "Cache hit for entity count lineage query: {}, depth={}",
                request.getFqn(),
                request.getNodeDepth()));
    return cached.isPresent()
        ? cached.get()
        : searchEntityCountPage(request, visibility, cacheable);
  }

  private SearchLineageResult searchEntityCountPage(
      EntityCountLineageRequest request, LineageVisibility visibility, boolean cacheable)
      throws IOException {
    SearchLineageResult result = searchLineageByEntityCountInternal(request, visibility);
    if (!nullOrEmpty(request.getColumnFilter())) {
      result = applyColumnFiltering(result, asSearchRequest(request));
    }
    if (cacheable) {
      cacheEntityCountResult(request, result);
    }
    return result;
  }

  private SearchLineageResult searchLineageByEntityCountInternal(
      EntityCountLineageRequest request, LineageVisibility visibility) throws IOException {
    SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    UUID rootId =
        addRootEntityWithPagingCounts(
            new SearchLineageRequest()
                .withFqn(request.getFqn())
                .withEntityType(request.getEntityType())
                .withRootId(request.getRootId())
                .withQueryFilter(request.getQueryFilter())
                .withIncludeDeleted(request.getIncludeDeleted())
                .withIsConnectedVia(request.getIsConnectedVia())
                .withIncludeSourceFields(request.getIncludeSourceFields()),
            result,
            false,
            false);
    return searchLineageByEntityCountFromRoot(
        JsonUtils.deepCopy(request, EntityCountLineageRequest.class).withRootId(rootId),
        result,
        visibility);
  }

  private SearchLineageResult searchLineageByEntityCountFromRoot(
      EntityCountLineageRequest request, SearchLineageResult result, LineageVisibility visibility)
      throws IOException {
    boolean rootOnly = request.getNodeDepth() != null && request.getNodeDepth() == 0;
    return rootOnly
        ? rootOnlyEntityCountPage(request, result, visibility)
        : entityCountPageFromRoot(request, result, visibility);
  }

  /** A page at depth 0 holds only the root, with the pagination info when it is asked for. */
  private SearchLineageResult rootOnlyEntityCountPage(
      EntityCountLineageRequest request, SearchLineageResult result, LineageVisibility visibility)
      throws IOException {
    if (Boolean.TRUE.equals(request.getIncludePaginationInfo())) {
      result.setPaginationInfo(
          buildEntityCountPaginationInfo(
              request,
              hasNodeLevelFilters(request.getQueryFilter()),
              getStructuralFilterOnly(request.getQueryFilter()),
              new LinkedHashMap<>(),
              visibility));
    }
    return result;
  }

  private SearchLineageResult entityCountPageFromRoot(
      EntityCountLineageRequest request, SearchLineageResult result, LineageVisibility visibility)
      throws IOException {
    Set<String> counted = visibility.countedIn(request.getDirection());
    boolean hasNodeLevelQueryFilter = hasNodeLevelFilters(request.getQueryFilter());
    String structuralQueryFilter = getStructuralFilterOnly(request.getQueryFilter());
    int traversalDepth = getTraversalDepth(request.getNodeDepth(), request.getMaxDepth());
    Map<Integer, Integer> currentDirectionDepthCounts = new LinkedHashMap<>();

    if (request.getNodeDepth() != null && !hasNodeLevelQueryFilter) {
      currentDirectionDepthCounts =
          getEntitiesAtSpecificDepthWithPagination(result, request, counted);
    } else {
      // Only node-level filters require unfiltered traversal.
      Map<Integer, List<String>> entitiesByDepth =
          retainCounted(
              dedupeEntitiesByDepth(
                  getAllEntitiesByDepth(
                      request.getFqn(),
                      request.getRootId(),
                      request.getDirection(),
                      traversalDepth,
                      hasNodeLevelQueryFilter ? structuralQueryFilter : request.getQueryFilter(),
                      request.getIncludeDeleted(),
                      request.getStartTime(),
                      request.getEndTime(),
                      counted)),
              counted);

      List<String> allEntities = new ArrayList<>();
      for (int depth = 1; depth <= traversalDepth; depth++) {
        allEntities.addAll(entitiesByDepth.getOrDefault(depth, new ArrayList<>()));
      }

      // Build reverse lookup once for O(1) depth resolution
      Map<String, Integer> depthByFqn = buildDepthLookup(entitiesByDepth);
      allEntities = sortEntityFqnsByDepthThenName(allEntities, depthByFqn);

      if (hasNodeLevelQueryFilter) {
        // ES-native: collect all FQN hashes, fetch only matching docs via ES postFilter
        Set<String> allFqnHashes = new HashSet<>();
        for (String entityFqn : allEntities) {
          allFqnHashes.add(FullyQualifiedName.buildHash(entityFqn));
        }

        if (!allFqnHashes.isEmpty()) {
          Map<String, Object> matchingDocs =
              fetchMatchingEntities(allFqnHashes, request.getQueryFilter());
          currentDirectionDepthCounts =
              countMatchingEntitiesByDepth(entitiesByDepth, matchingDocs.keySet());

          Set<String> allCollectedFqns = new HashSet<>(matchingDocs.keySet());
          allCollectedFqns.add(request.getFqn());

          for (Map.Entry<String, Object> entry : matchingDocs.entrySet()) {
            String entityFqn = entry.getKey();
            @SuppressWarnings("unchecked")
            Map<String, Object> entityDoc = (Map<String, Object>) entry.getValue();
            if (entityDoc != null && !entityDoc.isEmpty()) {
              int nodeDepth = depthByFqn.getOrDefault(entityFqn, 1);
              if (request.getDirection() == LineageDirection.UPSTREAM) {
                nodeDepth = -nodeDepth;
              }
              result
                  .getNodes()
                  .put(entityFqn, getNodeInformation(entityDoc, null, null, nodeDepth));
              addLineageEdges(result, entityDoc, request, allCollectedFqns);
            }
          }
        }
      } else {
        currentDirectionDepthCounts = toDepthCounts(entitiesByDepth);
        // No node-level filter: paginate first, then fetch docs for one page only
        List<String> paginatedEntities =
            paginateList(allEntities, request.getFrom(), request.getSize());
        addEntitiesAcrossDepths(result, paginatedEntities, entitiesByDepth, request);
      }
    }

    replaceTagsWithEntityLevelTags(result);

    if (Boolean.TRUE.equals(request.getIncludePaginationInfo())) {
      result.setPaginationInfo(
          buildEntityCountPaginationInfo(
              request,
              hasNodeLevelQueryFilter,
              structuralQueryFilter,
              currentDirectionDepthCounts,
              visibility));
    }

    return hasNodeLevelQueryFilter ? applyEntityCountPagination(result, request) : result;
  }

  private Map<String, Object> fetchMatchingEntities(Set<String> fqnHashes, String queryFilter)
      throws IOException {
    Map<String, Object> allMatchingDocs = new HashMap<>();
    for (Set<String> batch : batches(List.copyOf(fqnHashes))) {
      Map<String, Object> batchResult =
          EsUtils.searchEntitiesByKey(
              esClient,
              null,
              GLOBAL_SEARCH_ALIAS,
              FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
              batch,
              0,
              10000,
              SOURCE_FIELDS_TO_EXCLUDE,
              queryFilter);
      allMatchingDocs.putAll(batchResult);
    }

    return allMatchingDocs;
  }

  private java.util.Optional<SearchLineageResult> checkEntityCountCache(
      EntityCountLineageRequest request) {
    if (!config.isEnableCaching()) {
      return java.util.Optional.empty();
    }

    org.openmetadata.service.search.lineage.LineageCacheKey cacheKey =
        buildEntityCountCacheKey(request);

    return cache.get(cacheKey);
  }

  private void cacheEntityCountResult(
      EntityCountLineageRequest request, SearchLineageResult result) {
    if (!config.isEnableCaching()) {
      return;
    }

    int nodeCount = result.getNodes() != null ? result.getNodes().size() : 0;
    if (!config.shouldCacheGraph(nodeCount)) {
      LOG.debug(
          "Skipping cache for entity count query (too large): {} nodes for '{}'",
          nodeCount,
          request.getFqn());
      return;
    }

    org.openmetadata.service.search.lineage.LineageCacheKey cacheKey =
        buildEntityCountCacheKey(request);

    cache.put(cacheKey, result);
    LOG.debug("Cached entity count result: {} nodes for '{}'", nodeCount, request.getFqn());
  }

  private org.openmetadata.service.search.lineage.LineageCacheKey buildEntityCountCacheKey(
      EntityCountLineageRequest request) {
    return new org.openmetadata.service.search.lineage.LineageCacheKey(
        request.getFqn() != null ? request.getFqn() : "",
        request.getEntityType() != null ? request.getEntityType() : "",
        request.getRootId(),
        request.getDirection() == LineageDirection.UPSTREAM ? request.getMaxDepth() : 0,
        request.getDirection() == LineageDirection.DOWNSTREAM ? request.getMaxDepth() : 0,
        request.getQueryFilter() != null ? request.getQueryFilter() : "",
        request.getColumnFilter() != null ? request.getColumnFilter() : "",
        request.getPreservePaths() != null ? request.getPreservePaths() : Boolean.FALSE,
        request.getDirection() != null ? request.getDirection().value() : "",
        request.getIsConnectedVia() != null ? request.getIsConnectedVia() : Boolean.FALSE,
        request.getFrom() != null ? request.getFrom() : 0,
        request.getSize() != null ? request.getSize() : 0,
        request.getNodeDepth() != null ? request.getNodeDepth() : 0,
        request.getIncludePaginationInfo() != null
            ? request.getIncludePaginationInfo()
            : Boolean.FALSE,
        request.getUpstreamDepth() != null ? request.getUpstreamDepth() : 0,
        request.getDownstreamDepth() != null ? request.getDownstreamDepth() : 0,
        request.getStartTime(),
        request.getEndTime(),
        0,
        0,
        request.getIncludeDeleted(),
        request.getIncludeSourceFields() != null ? request.getIncludeSourceFields() : Set.of());
  }

  private Map<Integer, Integer> getDepthWiseEntityCounts(
      String fqn,
      UUID rootId,
      LineageDirection direction,
      int maxDepth,
      String queryFilter,
      boolean includeDeleted,
      boolean connectedVia,
      Long startTime,
      Long endTime,
      Set<String> counted)
      throws IOException {

    int startingOffset = direction.equals(LineageDirection.UPSTREAM) ? 0 : 1;
    Set<String> visitedFqns = new HashSet<>();
    visitedFqns.add(fqn);

    Map<Integer, Integer> depthCounts = new LinkedHashMap<>();
    Map<String, String> currentLevel = Map.of(FullyQualifiedName.buildHash(fqn), fqn);
    UUID hopRootId = rootId;

    for (int depth = startingOffset; depth < maxDepth; depth++) {
      if (currentLevel.isEmpty()) break;
      visitedFqns.addAll(currentLevel.values());

      Map<String, Set<String>> directionKeyAndValues =
          hopTerms(getLineageDirection(direction, connectedVia), currentLevel.keySet(), hopRootId);

      SearchRequest searchRequest =
          EsUtils.getSearchRequest(
              direction,
              GLOBAL_SEARCH_ALIAS,
              depth == 0 ? null : queryFilter,
              GRAPH_AGGREGATION,
              directionKeyAndValues,
              0,
              10000,
              includeDeleted,
              LINEAGE_WALK_FIELDS,
              SOURCE_FIELDS_TO_EXCLUDE);

      SearchResponse<JsonData> searchResponse = esClient.search(searchRequest, JsonData.class);

      Map<String, String> nextLevel = new HashMap<>();
      Set<String> entitiesAtDepth = new LinkedHashSet<>();

      for (Hit<JsonData> hit : searchResponse.hits().hits()) {
        if (hit.source() != null) {
          Map<String, Object> esDoc = EsUtils.jsonDataToMap(hit.source());
          if (!esDoc.isEmpty()) {
            String entityFqn = esDoc.get(FQN_FIELD).toString();
            if (direction.equals(LineageDirection.DOWNSTREAM)) {
              if (getMatchingUpstreamLineageData(
                      esDoc, currentLevel.keySet(), hopRootId, startTime, endTime)
                  .isEmpty()) {
                continue;
              }
              entitiesAtDepth.add(entityFqn);
              if (!visitedFqns.contains(entityFqn) && expands(counted, entityFqn)) {
                nextLevel.put(FullyQualifiedName.buildHash(entityFqn), entityFqn);
              }
            } else {
              List<EsLineageData> upStreamEntities =
                  getUpstreamLineageListIfExist(esDoc, startTime, endTime);
              for (EsLineageData data : upStreamEntities) {
                if (data.getFromEntity() != null) {
                  String fromFqn = data.getFromEntity().getFullyQualifiedName();
                  entitiesAtDepth.add(fromFqn);
                  if (!visitedFqns.contains(fromFqn) && expands(counted, fromFqn)) {
                    nextLevel.put(FullyQualifiedName.buildHash(fromFqn), fromFqn);
                  }
                }
              }
            }
          }
        }
      }

      if (entitiesAtDepth.isEmpty() && nextLevel.isEmpty()) {
        // No more downstream entities found, break the loop
        break;
      }
      // A depth with nothing counted is left out, as a depth with nothing found is.
      int countedAtDepth = countCounted(entitiesAtDepth, counted);
      if (countedAtDepth > 0) {
        depthCounts.put(depth, countedAtDepth);
      }
      currentLevel = nextLevel;
      hopRootId = null;
    }

    return depthCounts;
  }

  private Map<Integer, List<String>> getAllEntitiesByDepth(
      String fqn,
      UUID rootId,
      LineageDirection direction,
      int maxDepth,
      String queryFilter,
      boolean includeDeleted,
      Long startTime,
      Long endTime,
      Set<String> counted)
      throws IOException {
    Set<String> visitedFqns = new HashSet<>();
    visitedFqns.add(fqn);
    Map<Integer, List<String>> entitiesByDepth = new LinkedHashMap<>();
    Map<String, String> currentLevel = Map.of(FullyQualifiedName.buildHash(fqn), fqn);
    UUID hopRootId = rootId;

    for (int depth = 1; depth <= maxDepth; depth++) {
      if (currentLevel.isEmpty()) break;
      visitedFqns.addAll(currentLevel.values());

      Map<String, Set<String>> directionKeyAndValues =
          hopTerms(getLineageDirection(direction, false), currentLevel.keySet(), hopRootId);

      SearchRequest searchRequest =
          EsUtils.getSearchRequest(
              direction,
              GLOBAL_SEARCH_ALIAS,
              queryFilter,
              GRAPH_AGGREGATION,
              directionKeyAndValues,
              0,
              10000,
              includeDeleted,
              LINEAGE_WALK_FIELDS,
              SOURCE_FIELDS_TO_EXCLUDE);

      SearchResponse<JsonData> searchResponse = esClient.search(searchRequest, JsonData.class);

      Set<String> entitiesAtDepth = new LinkedHashSet<>();
      Map<String, String> nextLevel = new HashMap<>();

      for (Hit<JsonData> hit : searchResponse.hits().hits()) {
        if (hit.source() != null) {
          Map<String, Object> esDoc = EsUtils.jsonDataToMap(hit.source());
          if (!esDoc.isEmpty()) {
            if (direction.equals(LineageDirection.DOWNSTREAM)) {
              String entityFqn = esDoc.get(FQN_FIELD).toString();
              if (getMatchingUpstreamLineageData(
                      esDoc, currentLevel.keySet(), hopRootId, startTime, endTime)
                  .isEmpty()) {
                continue;
              }
              entitiesAtDepth.add(entityFqn);
              if (!visitedFqns.contains(entityFqn) && expands(counted, entityFqn)) {
                nextLevel.put(FullyQualifiedName.buildHash(entityFqn), entityFqn);
              }
            } else {
              List<EsLineageData> upstreamEntities =
                  getUpstreamLineageListIfExist(esDoc, startTime, endTime);
              for (EsLineageData data : upstreamEntities) {
                if (data.getFromEntity() != null) {
                  String fromFqn = data.getFromEntity().getFullyQualifiedName();
                  entitiesAtDepth.add(fromFqn);
                  if (!visitedFqns.contains(fromFqn) && expands(counted, fromFqn)) {
                    nextLevel.put(FullyQualifiedName.buildHash(fromFqn), fromFqn);
                  }
                }
              }
            }
          }
        }
      }

      entitiesByDepth.put(depth, new ArrayList<>(entitiesAtDepth));
      currentLevel = nextLevel;
      hopRootId = null;
    }

    return entitiesByDepth;
  }

  private static List<EsLineageData> getMatchingUpstreamLineageData(
      Map<String, Object> esDoc,
      Set<String> currentLevelHashes,
      UUID rootId,
      Long startTime,
      Long endTime) {
    return getUpstreamLineageListIfExist(esDoc, startTime, endTime).stream()
        .filter(data -> data.getFromEntity() != null)
        .filter(data -> startsInFrontier(data.getFromEntity(), currentLevelHashes, rootId))
        .toList();
  }

  private void addEntitiesAcrossDepths(
      SearchLineageResult result,
      List<String> entityFqns,
      Map<Integer, List<String>> entitiesByDepth,
      EntityCountLineageRequest request)
      throws IOException {
    // Create a set of all collected FQNs for edge filtering
    Set<String> allCollectedFqns = new HashSet<>(entityFqns);
    allCollectedFqns.add(request.getFqn()); // Add the root entity FQN as well

    // Build reverse lookup map once: O(N) instead of O(D*N) per findEntityDepth call
    Map<String, Integer> depthByFqn = buildDepthLookup(entitiesByDepth);

    for (String entityFqn : entityFqns) {
      Map<String, Object> entityDoc =
          EsUtils.searchEntityByKey(
              esClient,
              null,
              GLOBAL_SEARCH_ALIAS,
              FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
              Pair.of(FullyQualifiedName.buildHash(entityFqn), entityFqn),
              SOURCE_FIELDS_TO_EXCLUDE);

      if (!entityDoc.isEmpty()) {
        int nodeDepth = depthByFqn.getOrDefault(entityFqn, 1);
        if (request.getDirection() == LineageDirection.UPSTREAM) {
          nodeDepth = -nodeDepth;
        }

        result.getNodes().put(entityFqn, getNodeInformation(entityDoc, null, null, nodeDepth));
        addLineageEdges(result, entityDoc, request, allCollectedFqns);
      }
    }
  }

  private static Map<String, Integer> buildDepthLookup(Map<Integer, List<String>> entitiesByDepth) {
    Map<String, Integer> depthByFqn = new HashMap<>();
    for (Map.Entry<Integer, List<String>> entry : entitiesByDepth.entrySet()) {
      for (String fqn : entry.getValue()) {
        depthByFqn.put(fqn, entry.getKey());
      }
    }
    return depthByFqn;
  }

  private void addLineageEdges(
      SearchLineageResult result,
      Map<String, Object> entityDoc,
      EntityCountLineageRequest request,
      Set<String> allCollectedFqns) {
    RelationshipRef currentEntity = getRelationshipRef(entityDoc);
    List<EsLineageData> upstreamEntities =
        getUpstreamLineageListIfExist(entityDoc, request.getStartTime(), request.getEndTime());

    if (request.getDirection() == LineageDirection.UPSTREAM) {
      // Add upstream edges - current entity depends on these upstream entities
      for (EsLineageData data : upstreamEntities) {
        // Only add edge if the upstream entity is in our collected set
        if (data.getFromEntity() != null
            && allCollectedFqns.contains(data.getFromEntity().getFullyQualifiedName())) {
          result.getUpstreamEdges().putIfAbsent(data.getDocId(), data.withToEntity(currentEntity));
        }
      }
    } else if (request.getDirection() == LineageDirection.DOWNSTREAM) {
      // Add downstream edges - include edges from any collected entity, not just root
      for (EsLineageData upstreamData : upstreamEntities) {
        // Add edge if the fromEntity is in our collected set (root or intermediate nodes)
        if (upstreamData.getFromEntity() != null
            && allCollectedFqns.contains(upstreamData.getFromEntity().getFullyQualifiedName())) {
          result
              .getDownstreamEdges()
              .putIfAbsent(upstreamData.getDocId(), upstreamData.withToEntity(currentEntity));
        }
      }
    }
  }

  private static class EntityData {
    final String fqn;
    final int depth;
    final Map<String, Object> document;

    EntityData(String fqn, int depth, Map<String, Object> document) {
      this.fqn = fqn;
      this.depth = depth;
      this.document = document;
    }
  }

  private Map<Integer, Integer> getEntitiesAtSpecificDepthWithPagination(
      SearchLineageResult result, EntityCountLineageRequest request, Set<String> counted)
      throws IOException {
    int startingOffset = request.getDirection().equals(LineageDirection.UPSTREAM) ? 0 : 1;
    int targetDepth = request.getNodeDepth();
    Map<String, String> currentLevel =
        Map.of(FullyQualifiedName.buildHash(request.getFqn()), request.getFqn());
    UUID hopRootId = request.getRootId();
    Set<String> visitedFqns = new HashSet<>();
    visitedFqns.add(request.getFqn());

    Map<String, EntityData> allEntitiesUpToDepth = new LinkedHashMap<>();
    if (result.getNodes().containsKey(request.getFqn())) {
      allEntitiesUpToDepth.put(
          request.getFqn(),
          new EntityData(
              request.getFqn(),
              0,
              JsonUtils.getMap(result.getNodes().get(request.getFqn()).getEntity())));
    }

    // Traverse up to the target depth and collect all entities
    for (int depth = startingOffset; depth <= targetDepth; depth++) {
      if (currentLevel.isEmpty()) break;
      visitedFqns.addAll(currentLevel.values());

      Map<String, Set<String>> directionKeyAndValues =
          hopTerms(
              getLineageDirection(request.getDirection(), false), currentLevel.keySet(), hopRootId);

      SearchRequest searchRequest =
          EsUtils.getSearchRequest(
              request.getDirection(),
              GLOBAL_SEARCH_ALIAS,
              depth == 0 ? null : request.getQueryFilter(),
              GRAPH_AGGREGATION,
              directionKeyAndValues,
              0,
              10000,
              request.getIncludeDeleted(),
              LINEAGE_WALK_FIELDS,
              SOURCE_FIELDS_TO_EXCLUDE);

      SearchResponse<JsonData> searchResponse = esClient.search(searchRequest, JsonData.class);
      Map<String, String> nextLevel = new HashMap<>();

      for (Hit<JsonData> hit : searchResponse.hits().hits()) {
        if (hit.source() != null) {
          Map<String, Object> esDoc = EsUtils.jsonDataToMap(hit.source());
          if (!esDoc.isEmpty()) {
            String entityFqn = esDoc.get(FQN_FIELD).toString();
            if (request.getDirection().equals(LineageDirection.DOWNSTREAM)) {
              if (getMatchingUpstreamLineageData(
                      esDoc,
                      currentLevel.keySet(),
                      hopRootId,
                      request.getStartTime(),
                      request.getEndTime())
                  .isEmpty()) {
                continue;
              }
              allEntitiesUpToDepth.put(entityFqn, new EntityData(entityFqn, depth, esDoc));
              if (depth < targetDepth
                  && !visitedFqns.contains(entityFqn)
                  && expands(counted, entityFqn)) {
                nextLevel.put(FullyQualifiedName.buildHash(entityFqn), entityFqn);
              }
            } else {
              allEntitiesUpToDepth.put(entityFqn, new EntityData(entityFqn, depth, esDoc));
              List<EsLineageData> upStreamEntities =
                  getUpstreamLineageListIfExist(
                      esDoc, request.getStartTime(), request.getEndTime());
              for (EsLineageData data : upStreamEntities) {
                String fromFqn = data.getFromEntity().getFullyQualifiedName();
                if (depth < targetDepth
                    && !visitedFqns.contains(fromFqn)
                    && expands(counted, fromFqn)) {
                  nextLevel.put(FullyQualifiedName.buildHash(fromFqn), fromFqn);
                }
              }
            }
          }
        }
      }

      currentLevel = nextLevel;
      hopRootId = null;
    }

    // Apply pagination to all collected entities
    List<EntityData> allEntitiesUpToDepthList =
        sortEntitiesByDepthThenName(
            new ArrayList<>(allEntitiesUpToDepth.values()),
            entityData -> entityData.depth,
            entityData -> entityData.fqn);
    allEntitiesUpToDepthList.removeIf(
        entityData -> entityData.depth == 0 && entityData.fqn.equals(request.getFqn()));
    // Pages are cut from the counted entities, so a page and the counts agree.
    allEntitiesUpToDepthList.removeIf(
        entityData -> !LineageVisibility.counts(counted, entityData.fqn));
    List<EntityData> paginatedEntities =
        paginateList(allEntitiesUpToDepthList, request.getFrom(), request.getSize());

    // Create a set of all collected FQNs for edge filtering
    Set<String> allCollectedFqns = new HashSet<>();
    for (EntityData entityData : allEntitiesUpToDepthList) {
      allCollectedFqns.add(entityData.fqn);
    }
    // Add the root entity FQN as well
    allCollectedFqns.add(request.getFqn());

    // Add paginated entities to result
    Map<String, Map<String, Object>> pageDocuments =
        pageDocuments(
            paginatedEntities.stream().map(entityData -> entityData.fqn).toList(), request, result);
    for (EntityData entityData : paginatedEntities) {
      Map<String, Object> document = pageDocuments.get(entityData.fqn);
      if (document == null) {
        continue;
      }
      int entityDepth = entityData.depth;
      if (request.getDirection() == LineageDirection.UPSTREAM) {
        entityDepth = -entityDepth;
      }

      result.getNodes().put(entityData.fqn, getNodeInformation(document, null, null, entityDepth));

      addLineageEdges(result, document, request, allCollectedFqns);
    }

    // The root is excluded from the page window above, but its document still
    // holds the lineage edges connecting it to its neighbours (e.g. upstream
    // parents → root for UPSTREAM). Process those edges so the graph stays
    // connected on every page, not just the first. Use the full root document
    // from result.getNodes() rather than allEntitiesUpToDepth: for UPSTREAM the
    // depth-0 walk overwrites that entry with a slim LINEAGE_WALK_FIELDS document
    // that lacks id/entityType, which would make addLineageEdges throw inside
    // getRelationshipRef.
    NodeInformation rootNode = result.getNodes().get(request.getFqn());
    if (rootNode != null && rootNode.getEntity() != null) {
      addLineageEdges(result, JsonUtils.getMap(rootNode.getEntity()), request, allCollectedFqns);
    }

    Map<Integer, Integer> depthCounts = new LinkedHashMap<>();
    for (EntityData entityData : allEntitiesUpToDepthList) {
      if (entityData.depth > 0) {
        depthCounts.merge(entityData.depth, 1, Integer::sum);
      }
    }

    return depthCounts;
  }

  @Override
  public Map<UUID, Map<String, Object>> documents(
      final Collection<UUID> ids, final Collection<String> fields) throws IOException {
    final List<String> excluded = new ArrayList<>(SOURCE_FIELDS_TO_EXCLUDE);
    excluded.addAll(LINEAGE_FIELDS);
    final Map<UUID, Map<String, Object>> documents = new HashMap<>();
    for (final Map<String, Object> document :
        documentsWithIds(ids, null, List.copyOf(fields), excluded)) {
      documents.put(UUID.fromString(document.get(ID_FIELD).toString()), document);
    }
    return documents;
  }

  @Override
  public Set<UUID> matching(final Collection<UUID> ids, final String queryFilter)
      throws IOException {
    return documentsWithIds(ids, queryFilter, List.of(ID_FIELD), SOURCE_FIELDS_TO_EXCLUDE).stream()
        .map(document -> UUID.fromString(document.get(ID_FIELD).toString()))
        .collect(Collectors.toSet());
  }

  @Override
  public Map<UUID, String> withValue(
      final String field, final String value, final String queryFilter) throws IOException {
    return documents(
            Map.of(field, Set.of(value)), queryFilter, List.of(ID_FIELD, FQN_FIELD), List.of())
        .stream()
        .collect(
            Collectors.toMap(
                document -> UUID.fromString(document.get(ID_FIELD).toString()),
                document -> String.valueOf(document.get(FQN_FIELD)),
                (name, again) -> name));
  }

  @Override
  public ValueCounts countValues(final Collection<UUID> ids, final String field, final int size)
      throws IOException {
    final Map<String, Integer> counts = new HashMap<>();
    final Map<String, String> spelled = new HashMap<>();
    int without = 0;
    for (final Set<String> batch : batches(ids.stream().map(UUID::toString).toList())) {
      final SearchResponse<JsonData> response =
          esClient.search(valuesOf(batch, field, size), JsonData.class);
      response.aggregations().get(VALUES).sterms().buckets().array().stream()
          .forEach(
              bucket -> {
                final String value = bucket.key().stringValue();
                counts.merge(value, (int) bucket.docCount(), Integer::sum);
                bucket.aggregations().get(ONE_OF_THEM).topHits().hits().hits().stream()
                    .map(hit -> EsUtils.jsonDataToMap(hit.source()))
                    .forEach(
                        document ->
                            spelled.putIfAbsent(value, StoredSpelling.of(document, field, value)));
              });
      without += (int) response.aggregations().get(WITHOUT).missing().docCount();
    }
    return new ValueCounts(counts, spelled, without);
  }

  /** One document with only this field, for how it is written. */
  private static TopHitsAggregation oneHolding(final String field) {
    return TopHitsAggregation.of(
        hits ->
            hits.size(1)
                .source(
                    source -> source.filter(only -> only.includes(StoredSpelling.pathOf(field)))));
  }

  private static SearchRequest valuesOf(final Set<String> ids, final String field, final int size) {
    return SearchRequest.of(
        request ->
            request
                .index(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS))
                .size(0)
                .query(query -> query.ids(wanted -> wanted.values(List.copyOf(ids))))
                .aggregations(
                    VALUES,
                    values ->
                        values
                            .terms(terms -> terms.field(field).size(size))
                            .aggregations(ONE_OF_THEM, one -> one.topHits(oneHolding(field))))
                .aggregations(
                    WITHOUT, without -> without.missing(missing -> missing.field(field))));
  }

  private List<Map<String, Object>> documentsWithIds(
      final Collection<UUID> ids,
      final String queryFilter,
      final List<String> fields,
      final List<String> excluded)
      throws IOException {
    final List<Map<String, Object>> documents = new ArrayList<>();
    for (final Set<String> batch : batches(ids.stream().map(UUID::toString).toList())) {
      documents.addAll(documents(Map.of("_id", batch), queryFilter, fields, excluded));
    }
    return documents;
  }

  private List<Map<String, Object>> documents(
      final Map<String, Set<String>> having,
      final String queryFilter,
      final List<String> fields,
      final List<String> excluded)
      throws IOException {
    final SearchRequest request =
        EsUtils.getSearchRequest(
            (LineageDirection) null,
            GLOBAL_SEARCH_ALIAS,
            queryFilter,
            null,
            having,
            0,
            MAX_SEARCH_HITS,
            null,
            fields,
            excluded);
    return esClient.search(request, JsonData.class).hits().hits().stream()
        .filter(hit -> hit.source() != null)
        .map(hit -> EsUtils.jsonDataToMap(hit.source()))
        .toList();
  }

  @Override
  public SearchLineageResult filterColumns(
      final SearchLineageResult lineage, final SearchLineageRequest request) {
    return applyColumnFiltering(lineage, request);
  }

  @Override
  protected Set<String> searchFqnsByHash(Set<String> hashes, String queryFilter)
      throws IOException {
    return EsUtils.searchEntitiesByKey(
            esClient,
            null,
            GLOBAL_SEARCH_ALIAS,
            FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
            hashes,
            0,
            hashes.size(),
            List.of(FQN_FIELD),
            null,
            queryFilter)
        .keySet();
  }

  @Override
  protected Map<String, Map<String, Object>> documentsByHash(
      Set<String> hashes, List<String> includeFields, Boolean includeDeleted) throws IOException {
    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            (LineageDirection) null,
            GLOBAL_SEARCH_ALIAS,
            null,
            null,
            Map.of(FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, hashes),
            0,
            10000,
            includeDeleted,
            includeFields,
            SOURCE_FIELDS_TO_EXCLUDE);
    Map<String, Map<String, Object>> documents = new HashMap<>();
    for (Hit<JsonData> hit : esClient.search(searchRequest, JsonData.class).hits().hits()) {
      Map<String, Object> esDoc =
          hit.source() == null ? Map.of() : EsUtils.jsonDataToMap(hit.source());
      if (!esDoc.isEmpty()) {
        documents.put(esDoc.get(FQN_FIELD).toString(), esDoc);
      }
    }
    return documents;
  }

  private LineagePaginationInfo buildEntityCountPaginationInfo(
      EntityCountLineageRequest request,
      boolean hasNodeLevelQueryFilter,
      String structuralQueryFilter,
      Map<Integer, Integer> currentDirectionDepthCounts,
      LineageVisibility visibility)
      throws IOException {
    Map<Integer, Integer> upstreamDepthCounts = new LinkedHashMap<>();
    Map<Integer, Integer> downstreamDepthCounts = new LinkedHashMap<>();
    upstreamDepthCounts.put(0, 1);
    downstreamDepthCounts.put(0, 1);

    int upstreamDepth = getRequestedDepthForDirection(request, LineageDirection.UPSTREAM);
    int downstreamDepth = getRequestedDepthForDirection(request, LineageDirection.DOWNSTREAM);

    if (request.getDirection() == LineageDirection.UPSTREAM && upstreamDepth > 0) {
      upstreamDepthCounts.putAll(currentDirectionDepthCounts);
    } else if (upstreamDepth > 0) {
      upstreamDepthCounts.putAll(
          getEntityCountDepthCounts(
              request,
              LineageDirection.UPSTREAM,
              upstreamDepth,
              hasNodeLevelQueryFilter,
              structuralQueryFilter,
              visibility.countedIn(LineageDirection.UPSTREAM)));
    }

    if (request.getDirection() == LineageDirection.DOWNSTREAM && downstreamDepth > 0) {
      downstreamDepthCounts.putAll(currentDirectionDepthCounts);
    } else if (downstreamDepth > 0) {
      downstreamDepthCounts.putAll(
          getEntityCountDepthCounts(
              request,
              LineageDirection.DOWNSTREAM,
              downstreamDepth,
              hasNodeLevelQueryFilter,
              structuralQueryFilter,
              visibility.countedIn(LineageDirection.DOWNSTREAM)));
    }

    return buildPaginationInfo(upstreamDepthCounts, downstreamDepthCounts);
  }

  private Map<Integer, Integer> getEntityCountDepthCounts(
      EntityCountLineageRequest request,
      LineageDirection direction,
      int depth,
      boolean hasNodeLevelQueryFilter,
      String structuralQueryFilter,
      Set<String> counted)
      throws IOException {
    return hasNodeLevelQueryFilter
        ? getFilteredDepthCounts(
            request.getFqn(),
            request.getRootId(),
            direction,
            depth,
            request.getQueryFilter(),
            structuralQueryFilter,
            request.getIncludeDeleted(),
            request.getStartTime(),
            request.getEndTime(),
            counted)
        : getDepthWiseEntityCounts(
            request.getFqn(),
            request.getRootId(),
            direction,
            depth,
            structuralQueryFilter,
            request.getIncludeDeleted(),
            Boolean.TRUE.equals(request.getIsConnectedVia()),
            request.getStartTime(),
            request.getEndTime(),
            counted);
  }

  /**
   * Applies column filtering with metadata support (tags, glossary terms).
   * Checks if the filter requires metadata and loads column metadata from parent entities if needed.
   */
  private SearchLineageResult applyColumnFiltering(
      SearchLineageResult result, SearchLineageRequest request) {
    if (result == null || nullOrEmpty(request.getColumnFilter())) {
      return result;
    }

    // Check if filter requires metadata (tag/glossary)
    if (requiresMetadataFilter(request.getColumnFilter())) {
      // Extract all column FQNs from edges
      Set<String> columnFqns = extractAllColumnFqns(result);

      if (!columnFqns.isEmpty()) {
        // Load column metadata from parent entities
        ColumnMetadataCache cache = new ColumnMetadataCache();
        cache.loadColumnMetadata(columnFqns, this::fetchEntityDocuments, this::fetchEntityDocument);

        // Apply filtering with metadata
        return LineagePathPreserver.filterByColumnsWithMetadata(
            result, request.getColumnFilter(), request.getFqn(), cache);
      }
    }

    // Fall back to name-only filtering
    return LineagePathPreserver.filterByColumns(
        result, request.getColumnFilter(), request.getFqn());
  }

  /**
   * Checks if column filter requires metadata (tags, glossary terms).
   * Supports both ES query JSON format and legacy string format.
   */
  private boolean requiresMetadataFilter(String columnFilter) {
    return ColumnFilterMatcher.requiresMetadataForFilter(columnFilter);
  }

  /**
   * Extracts all column FQNs from lineage edges for metadata loading.
   */
  private Set<String> extractAllColumnFqns(SearchLineageResult result) {
    Set<String> columnFqns = new HashSet<>();

    if (result.getUpstreamEdges() != null) {
      result
          .getUpstreamEdges()
          .values()
          .forEach(edge -> columnFqns.addAll(ColumnFilterMatcher.extractColumnFqns(edge)));
    }

    if (result.getDownstreamEdges() != null) {
      result
          .getDownstreamEdges()
          .values()
          .forEach(edge -> columnFqns.addAll(ColumnFilterMatcher.extractColumnFqns(edge)));
    }

    return columnFqns;
  }

  /**
   * Fetches entity document from ES by FQN.
   * Used as EntityDocumentFetcher for ColumnMetadataCache.
   */
  private Map<String, Object> fetchEntityDocument(String fqn) throws IOException {
    return EsUtils.searchEntityByKey(
        esClient,
        null,
        GLOBAL_SEARCH_ALIAS,
        FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
        Pair.of(FullyQualifiedName.buildHash(fqn), fqn),
        COLUMN_METADATA_SOURCE_FIELDS,
        SOURCE_FIELDS_TO_EXCLUDE);
  }

  private Map<String, Map<String, Object>> fetchEntityDocuments(Set<String> fqns)
      throws IOException {
    Map<String, Map<String, Object>> entityDocs = new HashMap<>();
    List<String> fqnList = new ArrayList<>(fqns);

    for (int index = 0; index < fqnList.size(); index += 1000) {
      List<String> batch = fqnList.subList(index, Math.min(index + 1000, fqnList.size()));
      Set<String> fqnHashes = new HashSet<>();
      for (String fqn : batch) {
        fqnHashes.add(FullyQualifiedName.buildHash(fqn));
      }

      Map<String, Object> batchResult =
          EsUtils.searchEntitiesByKey(
              esClient,
              null,
              GLOBAL_SEARCH_ALIAS,
              FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD,
              fqnHashes,
              0,
              batch.size(),
              COLUMN_METADATA_SOURCE_FIELDS,
              SOURCE_FIELDS_TO_EXCLUDE,
              null);
      for (Map.Entry<String, Object> entry : batchResult.entrySet()) {
        @SuppressWarnings("unchecked")
        Map<String, Object> entityDoc = (Map<String, Object>) entry.getValue();
        entityDocs.put(entry.getKey(), entityDoc);
      }
    }

    return entityDocs;
  }

  /**
   * Implements LineageGraphExecutor interface.
   * Executes lineage query with in-memory graph building.
   */
  @Override
  public SearchLineageResult executeInMemory(
      org.openmetadata.service.search.lineage.LineageQueryContext context, int batchSize)
      throws IOException {
    SearchLineageRequest request = context.getRequest();
    return request.getDirection() != null
        ? searchLineageWithDirectionInternal(request)
        : searchLineageInternal(request);
  }

  /**
   * Implements LineageGraphExecutor interface.
   * Estimates graph size using sampling and fanout calculation.
   */
  @Override
  public int estimateGraphSize(
      org.openmetadata.service.search.lineage.LineageQueryContext context) {
    SearchLineageRequest request = context.getRequest();

    // Start with root node
    int estimatedNodes = 1;

    try {
      // Sample upstream direction
      if (request.getUpstreamDepth() != null && request.getUpstreamDepth() > 0) {
        int upstreamFanout =
            estimateFanout(request.getFqn(), request.getRootId(), LineageDirection.UPSTREAM);
        estimatedNodes += calculateGeometricProgression(upstreamFanout, request.getUpstreamDepth());
      }

      // Sample downstream direction
      if (request.getDownstreamDepth() != null && request.getDownstreamDepth() > 0) {
        int downstreamFanout =
            estimateFanout(request.getFqn(), request.getRootId(), LineageDirection.DOWNSTREAM);
        estimatedNodes +=
            calculateGeometricProgression(downstreamFanout, request.getDownstreamDepth());
      }

      LOG.debug(
          "Estimated {} nodes for lineage query: fqn={}, upDepth={}, downDepth={}",
          estimatedNodes,
          request.getFqn(),
          request.getUpstreamDepth(),
          request.getDownstreamDepth());

      return estimatedNodes;
    } catch (Exception e) {
      LOG.warn("Failed to estimate graph size, using conservative estimate", e);
      return config.getSmallGraphThreshold() - 1;
    }
  }

  /**
   * Estimates fanout (number of connected nodes) in given direction for a single entity.
   */
  private int estimateFanout(String fqn, UUID rootId, LineageDirection direction)
      throws IOException {
    Map<String, Set<String>> directionKeyAndValues =
        hopTerms(
            getLineageDirection(direction, false),
            Set.of(FullyQualifiedName.buildHash(fqn)),
            rootId);

    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            direction,
            GLOBAL_SEARCH_ALIAS,
            null, // No filter for estimation
            GRAPH_AGGREGATION,
            directionKeyAndValues,
            0,
            0, // Size 0 - we only need count
            false, // Don't include deleted
            List.of(),
            SOURCE_FIELDS_TO_EXCLUDE);

    SearchResponse<JsonData> response = esClient.search(searchRequest, JsonData.class);

    // Get count from aggregation
    StringTermsAggregate valueCountAgg =
        response.aggregations() != null && response.aggregations().get(GRAPH_AGGREGATION) != null
            ? response.aggregations().get(GRAPH_AGGREGATION).sterms()
            : null;

    if (valueCountAgg != null) {
      for (StringTermsBucket bucket : valueCountAgg.buckets().array()) {
        if (bucket.key().stringValue().equals(FullyQualifiedName.buildHash(fqn))) {
          return (int) bucket.docCount();
        }
      }
    }

    // Fallback: use hit count
    return (int) response.hits().total().value();
  }

  /**
   * Calculates geometric progression for graph size estimation.
   * Formula: sum of fanout^i for i=1 to depth
   */
  private int calculateGeometricProgression(int fanout, int depth) {
    if (fanout == 0 || depth == 0) {
      return 0;
    }

    // For fanout=1, it's linear
    if (fanout == 1) {
      return depth;
    }

    // Cap fanout at reasonable limit to prevent overflow
    int cappedFanout = Math.min(fanout, 10);

    // Calculate: fanout + fanout^2 + ... + fanout^depth
    int total = 0;
    int power = cappedFanout;

    for (int i = 1; i <= depth; i++) {
      total += power;

      // Cap total to prevent overflow
      if (total > config.getMaxInMemoryNodes()) {
        return config.getMaxInMemoryNodes() + 1000; // Return value > max to trigger streaming
      }

      if (i < depth) {
        power *= cappedFanout;
      }
    }

    return total;
  }

  @Override
  public SearchLineageResult executeWithScroll(
      org.openmetadata.service.search.lineage.LineageQueryContext context, int batchSize)
      throws IOException {
    LOG.info(
        "Executing lineage query with scroll API: root={}, batchSize={}",
        context.getRequest().getFqn(),
        batchSize);

    SearchLineageRequest request = context.getRequest();
    org.openmetadata.service.search.lineage.LineageProgressTracker tracker =
        context.getProgressTracker();

    if (tracker != null) {
      tracker.start(request.getFqn(), context.getEstimatedNodeCount());
    }

    long startTime = System.currentTimeMillis();

    try {
      // Use the internal implementation to avoid circular calls
      // The actual scroll API integration will be added when needed for very large graphs
      // This provides a hook for future scroll-based optimization
      SearchLineageResult result = searchLineageInternal(request);

      if (tracker != null) {
        int actualNodes = result.getNodes() != null ? result.getNodes().size() : 0;
        long duration = System.currentTimeMillis() - startTime;
        tracker.complete(request.getFqn(), actualNodes, duration);
      }

      LOG.info(
          "Completed lineage query with scroll API: root={}, nodes={}, duration={}ms",
          request.getFqn(),
          result.getNodes() != null ? result.getNodes().size() : 0,
          System.currentTimeMillis() - startTime);

      return result;
    } catch (Exception e) {
      if (tracker != null) {
        tracker.error(request.getFqn(), e);
      }
      throw e;
    }
  }
}
