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
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.Hit;
import es.co.elastic.clients.json.JsonData;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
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
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ColumnFilterMatcher;
import org.openmetadata.service.search.ColumnMetadataCache;
import org.openmetadata.service.search.LineagePathPreserver;
import org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder;
import org.openmetadata.service.search.lineage.LineageGraphCache;
import org.openmetadata.service.search.lineage.LineageGraphConfiguration;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.lineage.MissingLineageEntityException;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.LineageUtil;

@Slf4j
public class ESLineageGraphBuilder
    extends org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder {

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

    String countFilter = getStructuralFilterOnly(queryFilter);
    UUID rootId =
        resolvedRootId != null
            ? resolvedRootId
            : LineageUtil.selectLineageRoot(
                    rootCandidates(fqn, entityType, LineageUtil.ROOT_SOURCE_FIELDS))
                .map(AbstractLineageGraphBuilder::rootIdOf)
                .orElse(null);
    boolean connectedVia = isConnectedVia(entityType);
    if (upstreamDepth > 0) {
      upstreamDepthCounts.putAll(
          walkedDepthCounts(
              new LineageWalkKey(
                  fqn,
                  rootId,
                  LineageDirection.UPSTREAM,
                  upstreamDepth,
                  countFilter,
                  includeDeleted,
                  connectedVia,
                  startTime,
                  endTime),
              queryFilter,
              countedUpstream));
    }
    if (downstreamDepth > 0) {
      downstreamDepthCounts.putAll(
          walkedDepthCounts(
              new LineageWalkKey(
                  fqn,
                  rootId,
                  LineageDirection.DOWNSTREAM,
                  downstreamDepth,
                  countFilter,
                  includeDeleted,
                  connectedVia,
                  startTime,
                  endTime),
              queryFilter,
              countedDownstream));
    }

    return buildPaginationInfo(upstreamDepthCounts, downstreamDepthCounts);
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
      result = applyColumnFiltering(result, convertToSearchLineageRequest(request));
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
          entityCountPaginationInfo(request, new LinkedHashMap<>(), visibility));
    }
    return result;
  }

  private SearchLineageResult entityCountPageFromRoot(
      EntityCountLineageRequest request, SearchLineageResult result, LineageVisibility visibility)
      throws IOException {
    Map<Integer, Integer> pageDirectionCounts =
        entityCountPage(result, request, visibility.countedIn(request.getDirection()));
    if (Boolean.TRUE.equals(request.getIncludePaginationInfo())) {
      result.setPaginationInfo(entityCountPaginationInfo(request, pageDirectionCounts, visibility));
    }
    return result;
  }

  private SearchLineageRequest convertToSearchLineageRequest(EntityCountLineageRequest request) {
    // Convert EntityCountLineageRequest to SearchLineageRequest for filter application
    return new SearchLineageRequest()
        .withFqn(request.getFqn())
        .withUpstreamDepth(
            request.getDirection() == LineageDirection.UPSTREAM ? request.getMaxDepth() : 0)
        .withDownstreamDepth(
            request.getDirection() == LineageDirection.DOWNSTREAM ? request.getMaxDepth() : 0)
        .withQueryFilter(request.getQueryFilter())
        .withColumnFilter(request.getColumnFilter())
        .withPreservePaths(request.getPreservePaths())
        .withIncludeDeleted(request.getIncludeDeleted())
        .withIsConnectedVia(request.getIsConnectedVia())
        .withIncludeSourceFields(request.getIncludeSourceFields());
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

  @Override
  protected List<Map<String, Object>> walkHop(
      LineageDirection direction,
      Map<String, Set<String>> terms,
      String queryFilter,
      boolean includeDeleted,
      List<String> fields)
      throws IOException {
    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            direction,
            GLOBAL_SEARCH_ALIAS,
            queryFilter,
            null,
            terms,
            0,
            MAX_SEARCH_HITS,
            includeDeleted,
            fields,
            SOURCE_FIELDS_TO_EXCLUDE);
    List<Map<String, Object>> documents = new ArrayList<>();
    for (Hit<JsonData> hit : esClient.search(searchRequest, JsonData.class).hits().hits()) {
      Map<String, Object> document =
          hit.source() == null ? Map.of() : EsUtils.jsonDataToMap(hit.source());
      if (!document.isEmpty()) {
        documents.add(document);
      }
    }
    return documents;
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

  @Override
  protected Map<String, Map<String, Object>> documentsById(
      Set<String> ids, List<String> includeFields, Boolean includeDeleted) throws IOException {
    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            (LineageDirection) null,
            GLOBAL_SEARCH_ALIAS,
            null,
            null,
            Map.of(DOCUMENT_ID, ids),
            0,
            ids.size(),
            includeDeleted,
            includeFields,
            SOURCE_FIELDS_TO_EXCLUDE);
    Map<String, Map<String, Object>> documents = new HashMap<>();
    for (Hit<JsonData> hit : esClient.search(searchRequest, JsonData.class).hits().hits()) {
      if (hit.source() != null) {
        documents.put(hit.id(), EsUtils.jsonDataToMap(hit.source()));
      }
    }
    return documents;
  }

  @Override
  protected Set<String> searchMatchingIds(Set<String> ids, String queryFilter) throws IOException {
    SearchRequest searchRequest =
        EsUtils.getSearchRequest(
            (LineageDirection) null,
            GLOBAL_SEARCH_ALIAS,
            queryFilter,
            null,
            Map.of(DOCUMENT_ID, ids),
            0,
            ids.size(),
            null,
            List.of(FQN_FIELD),
            null);
    SearchResponse<JsonData> response = esClient.search(searchRequest, JsonData.class);
    LineageUtil.rejectTimedOutSearch(response.timedOut(), GLOBAL_SEARCH_ALIAS);
    Set<String> matches = new HashSet<>();
    for (Hit<JsonData> hit : response.hits().hits()) {
      matches.add(hit.id());
    }
    return matches;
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
