package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_NODE_KEY;
import static org.openmetadata.service.search.SearchUtils.PIPELINE_AS_EDGE_KEY;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.InMemoryCacheProvider;
import org.openmetadata.service.util.FullyQualifiedName;

class AbstractLineageGraphBuilderTest {

  private TestableLineageGraphBuilder builder;

  private static final String ROOT_FQN = "svc.db.schema.root_table";

  @BeforeEach
  void setUp() {
    InMemoryCacheProvider cacheProvider = new InMemoryCacheProvider();
    CacheConfig cacheConfig = new CacheConfig();
    cacheConfig.provider = CacheConfig.Provider.redis;
    cacheConfig.lineageTtlSeconds = 60;
    cacheConfig.redis.keyspace = "om:test";
    LineageGraphConfiguration config = LineageGraphConfiguration.getDefault();
    builder =
        new TestableLineageGraphBuilder(
            config, new RedisLineageGraphCache(config, () -> cacheProvider, () -> cacheConfig));
  }

  // --- applyEntityCountPagination tests ---

  @Test
  void applyEntityCountPaginationReturnsNullForNullResult() {
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(10);

    SearchLineageResult result = builder.applyEntityCountPagination(null, request);

    assertNull(result);
  }

  @Test
  void applyEntityCountPaginationReturnsResultWithNullNodes() {
    SearchLineageResult input = new SearchLineageResult();
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(10);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertNull(result.getNodes());
  }

  @Test
  void applyEntityCountPaginationFiltersNodesByDepthLessThanOrEqual() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("svc.db.schema.depth1", nodeAtDepth(1));
    nodes.put("svc.db.schema.depth2", nodeAtDepth(2));
    nodes.put("svc.db.schema.depth3", nodeAtDepth(3));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(50).withNodeDepth(2);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    assertTrue(result.getNodes().containsKey("svc.db.schema.depth1"));
    assertTrue(result.getNodes().containsKey("svc.db.schema.depth2"));
    assertFalse(result.getNodes().containsKey("svc.db.schema.depth3"));
  }

  @Test
  void applyEntityCountPaginationUsesAbsoluteValueForNegativeDepth() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("svc.db.schema.upstream1", nodeAtDepth(-1));
    nodes.put("svc.db.schema.upstream2", nodeAtDepth(-2));
    nodes.put("svc.db.schema.upstream3", nodeAtDepth(-3));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest()
            .withFqn(ROOT_FQN)
            .withFrom(0)
            .withSize(50)
            .withNodeDepth(-2);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    assertTrue(result.getNodes().containsKey("svc.db.schema.upstream1"));
    assertTrue(result.getNodes().containsKey("svc.db.schema.upstream2"));
    assertFalse(result.getNodes().containsKey("svc.db.schema.upstream3"));
  }

  @Test
  void applyEntityCountPaginationAlwaysIncludesRootInDepthFilter() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("svc.db.schema.depth2", nodeAtDepth(2));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(50).withNodeDepth(1);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    assertFalse(result.getNodes().containsKey("svc.db.schema.depth2"));
  }

  @Test
  void applyEntityCountPaginationPaginatesWithFromAndSize() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("a_depth1", nodeAtDepth(1));
    nodes.put("b_depth1", nodeAtDepth(1));
    nodes.put("c_depth2", nodeAtDepth(2));
    nodes.put("d_depth2", nodeAtDepth(2));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(2);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    int nonRootNodes = result.getNodes().size() - 1;
    assertEquals(2, nonRootNodes);
  }

  @Test
  void applyEntityCountPaginationReturnsOnlyRootWhenFromExceedsSize() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("svc.db.schema.depth1", nodeAtDepth(1));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(100).withSize(10);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertEquals(1, result.getNodes().size());
    assertTrue(result.getNodes().containsKey(ROOT_FQN));
  }

  @Test
  void applyEntityCountPaginationDefaultsFromAndSizeWhenNull() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    for (int i = 0; i < 60; i++) {
      nodes.put("node_" + i, nodeAtDepth(1));
    }

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request = new EntityCountLineageRequest().withFqn(ROOT_FQN);
    request.setFrom(null);
    request.setSize(null);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    int nonRootNodes = result.getNodes().size() - 1;
    assertEquals(50, nonRootNodes);
  }

  @Test
  void applyEntityCountPaginationSortsByDepthThenName() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("z_depth1", nodeAtDepth(1));
    nodes.put("a_depth2", nodeAtDepth(2));
    nodes.put("a_depth1", nodeAtDepth(1));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(2);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    assertTrue(result.getNodes().containsKey("a_depth1"));
    assertTrue(result.getNodes().containsKey("z_depth1"));
    assertFalse(result.getNodes().containsKey("a_depth2"));
  }

  @Test
  void applyEntityCountPaginationFiltersEdgesToMatchNodes() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("included_node", nodeAtDepth(1));
    nodes.put("excluded_node", nodeAtDepth(2));

    Map<String, EsLineageData> upstreamEdges = new HashMap<>();
    upstreamEdges.put("edge1", edge(ROOT_FQN, "included_node"));
    upstreamEdges.put("edge2", edge("included_node", "excluded_node"));

    Map<String, EsLineageData> downstreamEdges = new HashMap<>();
    downstreamEdges.put("edge3", edge(ROOT_FQN, "included_node"));
    downstreamEdges.put("edge4", edge("included_node", "excluded_node"));

    SearchLineageResult input = new SearchLineageResult();
    input.setNodes(nodes);
    input.setUpstreamEdges(upstreamEdges);
    input.setDownstreamEdges(downstreamEdges);

    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(1);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertNotNull(result.getUpstreamEdges());
    assertTrue(result.getUpstreamEdges().containsKey("edge1"));
    assertFalse(result.getUpstreamEdges().containsKey("edge2"));

    assertNotNull(result.getDownstreamEdges());
    assertTrue(result.getDownstreamEdges().containsKey("edge3"));
    assertFalse(result.getDownstreamEdges().containsKey("edge4"));
  }

  @Test
  void applyEntityCountPaginationHandlesNodeWithNullDepth() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put(
        "null_depth_node",
        new NodeInformation().withEntity(Map.of("fullyQualifiedName", "null_depth_node")));

    SearchLineageResult input = resultWithNodes(nodes);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(50).withNodeDepth(1);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getNodes().containsKey(ROOT_FQN));
    assertTrue(result.getNodes().containsKey("null_depth_node"));
  }

  @Test
  void applyEntityCountPaginationDepthFilterWithEdges() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT_FQN, nodeAtDepth(0));
    nodes.put("depth1", nodeAtDepth(1));
    nodes.put("depth2", nodeAtDepth(2));

    Map<String, EsLineageData> upstream = new HashMap<>();
    upstream.put("e1", edge(ROOT_FQN, "depth1"));
    upstream.put("e2", edge("depth1", "depth2"));

    SearchLineageResult input = new SearchLineageResult();
    input.setNodes(nodes);
    input.setUpstreamEdges(upstream);
    input.setDownstreamEdges(new HashMap<>());

    EntityCountLineageRequest request =
        new EntityCountLineageRequest().withFqn(ROOT_FQN).withFrom(0).withSize(50).withNodeDepth(1);

    SearchLineageResult result = builder.applyEntityCountPagination(input, request);

    assertTrue(result.getUpstreamEdges().containsKey("e1"));
    assertFalse(result.getUpstreamEdges().containsKey("e2"));
  }

  // --- Helper methods ---

  private NodeInformation nodeAtDepth(int depth) {
    return new NodeInformation()
        .withEntity(Map.of("fullyQualifiedName", "entity_" + depth))
        .withNodeDepth(depth);
  }

  private SearchLineageResult resultWithNodes(Map<String, NodeInformation> nodes) {
    SearchLineageResult result = new SearchLineageResult();
    result.setNodes(nodes);
    result.setUpstreamEdges(new HashMap<>());
    result.setDownstreamEdges(new HashMap<>());
    return result;
  }

  private EsLineageData edge(String fromFqn, String toFqn) {
    EsLineageData edgeData = new EsLineageData();
    edgeData.setFromEntity(
        new RelationshipRef().withId(UUID.randomUUID()).withFullyQualifiedName(fromFqn));
    edgeData.setToEntity(
        new RelationshipRef().withId(UUID.randomUUID()).withFullyQualifiedName(toFqn));
    return edgeData;
  }

  // --- paginateList tests ---

  @Test
  void sortUpstreamByNamePagesByEntityName() {
    List<EsLineageData> upstream =
        List.of(
            edge("svc.db.sales.zeta", ROOT_FQN),
            edge("svc.db.raw.Beta", ROOT_FQN),
            edge("svc.db.\"a.b\".gamma", ROOT_FQN),
            edge("svc.db.\"stage.1\".alpha", ROOT_FQN),
            edge("svc.db.archive.delta", ROOT_FQN));

    List<String> pageOne =
        builder.paginateList(builder.sortUpstreamByName(upstream), 0, 3).stream()
            .map(data -> data.getFromEntity().getFullyQualifiedName())
            .toList();
    List<String> pageTwo =
        builder.paginateList(builder.sortUpstreamByName(upstream), 3, 3).stream()
            .map(data -> data.getFromEntity().getFullyQualifiedName())
            .toList();

    assertEquals(
        List.of("svc.db.\"stage.1\".alpha", "svc.db.raw.Beta", "svc.db.archive.delta"), pageOne);
    assertEquals(List.of("svc.db.\"a.b\".gamma", "svc.db.sales.zeta"), pageTwo);
  }

  @Test
  void sortUpstreamByNameBreaksNameTiesByFqnHashLikeTheDownstreamSearch() {
    // Hex hashes sort after "0" and before "g", whatever the MD5 of the unhashed FQN is.
    EsLineageData raw = edge("svc.db.raw.orders", ROOT_FQN);
    raw.getFromEntity().setFqnHash("0");
    EsLineageData staging = edge("svc.db.staging.orders", ROOT_FQN);
    staging.getFromEntity().setFqnHash("g");
    EsLineageData unhashed = edge("svc.db.mart.orders", ROOT_FQN);

    List<String> sorted =
        builder.sortUpstreamByName(List.of(staging, unhashed, raw)).stream()
            .map(data -> data.getFromEntity().getFullyQualifiedName())
            .toList();

    assertEquals(
        List.of("svc.db.raw.orders", "svc.db.mart.orders", "svc.db.staging.orders"), sorted);
  }

  @Test
  void entityNameOfUnquotesTheLastSegment() {
    assertEquals("orders.v2", AbstractLineageGraphBuilder.entityNameOf("svc.db.s.\"Orders.v2\""));
    assertEquals("", AbstractLineageGraphBuilder.entityNameOf(null));
  }

  @Test
  void paginateListReturnsEmptyForNullList() {
    assertEquals(new ArrayList<>(), builder.paginateList(null, 0, 10));
  }

  @Test
  void paginateListReturnsEmptyForEmptyList() {
    assertEquals(new ArrayList<>(), builder.paginateList(new ArrayList<>(), 0, 10));
  }

  @Test
  void paginateListReturnsEmptyWhenFromExceedsList() {
    assertEquals(new ArrayList<>(), builder.paginateList(List.of("a", "b"), 5, 10));
  }

  @Test
  void paginateListReturnsCorrectSublist() {
    List<String> result = builder.paginateList(List.of("a", "b", "c", "d", "e"), 1, 2);
    assertEquals(List.of("b", "c"), result);
  }

  @Test
  void paginateListClampsToEndOfList() {
    List<String> result = builder.paginateList(List.of("a", "b", "c"), 1, 100);
    assertEquals(List.of("b", "c"), result);
  }

  @Test
  void paginateListFromZeroSizeEqualsListSize() {
    List<String> result = builder.paginateList(List.of("a", "b", "c"), 0, 3);
    assertEquals(List.of("a", "b", "c"), result);
  }

  // --- calculateCurrentDepth tests ---

  @Test
  void calculateCurrentDepthReturnsZeroForNullDirection() {
    SearchLineageRequest request = new SearchLineageRequest().withUpstreamDepth(5);
    assertEquals(0, builder.calculateCurrentDepth(request, 3));
  }

  @Test
  void calculateCurrentDepthComputesUpstreamDepth() {
    SearchLineageRequest request =
        new SearchLineageRequest().withDirection(LineageDirection.UPSTREAM).withUpstreamDepth(5);
    // currentDepth = configuredMaxDepth - remainingDepth = 5 - 3 = 2
    assertEquals(2, builder.calculateCurrentDepth(request, 3));
  }

  @Test
  void calculateCurrentDepthComputesDownstreamDepth() {
    SearchLineageRequest request =
        new SearchLineageRequest()
            .withDirection(LineageDirection.DOWNSTREAM)
            .withDownstreamDepth(5);
    // currentDepth = (downstreamDepth + 1) - remainingDepth = 6 - 3 = 3
    assertEquals(3, builder.calculateCurrentDepth(request, 3));
  }

  // --- validateLayerParameters tests ---

  @Test
  void validateLayerParametersAcceptsValidParams() {
    SearchLineageRequest request = new SearchLineageRequest().withLayerFrom(0).withLayerSize(10);
    builder.validateLayerParameters(request);
  }

  @Test
  void validateLayerParametersThrowsForNegativeLayerFrom() {
    SearchLineageRequest request = new SearchLineageRequest().withLayerFrom(-1).withLayerSize(10);
    assertThrows(IllegalArgumentException.class, () -> builder.validateLayerParameters(request));
  }

  @Test
  void validateLayerParametersThrowsForNegativeLayerSize() {
    SearchLineageRequest request = new SearchLineageRequest().withLayerFrom(0).withLayerSize(-1);
    assertThrows(IllegalArgumentException.class, () -> builder.validateLayerParameters(request));
  }

  @Test
  void hasNodeLevelFiltersClassifiesStructuralAndNodeFilters() {
    assertFalse(builder.hasNodeLevelFilters("{\"term\":{\"deleted\":false}}"));
    assertFalse(builder.hasNodeLevelFilters("{\"term\":{\"id.keyword\":\"123\"}}"));
    assertTrue(
        builder.hasNodeLevelFilters("{\"term\":{\"tags.tagFQN.keyword\":\"PII.Sensitive\"}}"));
    assertTrue(builder.hasNodeLevelFilters("{\"wildcard\":{\"name\":{\"value\":\"*sales*\"}}}"));
    assertTrue(builder.hasNodeLevelFilters("{\"term\":{\"ownerName\":\"harsha\"}}"));
    assertTrue(builder.hasNodeLevelFilters("{\"term\":{\"domains.name.keyword\":\"Finance\"}}"));
  }

  @Test
  void getTraversalDepthPrefersSelectedDepthWhenProvided() {
    assertEquals(3, builder.getTraversalDepth(3, 10000));
    assertEquals(4, builder.getTraversalDepth(-4, 10000));
    assertEquals(6, builder.getTraversalDepth(null, 6));
    assertEquals(2, builder.getTraversalDepth(2, null));
  }

  @Test
  void sortEntityFqnsByDepthThenNameOrdersDepthFirstThenAlphabetically() {
    Map<String, Integer> depthByFqn =
        Map.of("svc.db.schema.b", 2, "svc.db.schema.a", 1, "svc.db.schema.c", 1);

    List<String> sorted =
        builder.sortEntityFqnsByDepthThenName(
            List.of("svc.db.schema.b", "svc.db.schema.c", "svc.db.schema.a"), depthByFqn);

    assertEquals(List.of("svc.db.schema.a", "svc.db.schema.c", "svc.db.schema.b"), sorted);
  }

  @Test
  void sortEntitiesByDepthThenNameOrdersGenericPayloadDeterministically() {
    record DepthCarrier(String fqn, int depth) {}

    List<DepthCarrier> sorted =
        builder.sortEntitiesByDepthThenName(
            List.of(
                new DepthCarrier("svc.db.schema.c", 2),
                new DepthCarrier("svc.db.schema.b", 1),
                new DepthCarrier("svc.db.schema.a", 1)),
            DepthCarrier::depth,
            DepthCarrier::fqn);

    assertEquals(
        List.of("svc.db.schema.a", "svc.db.schema.b", "svc.db.schema.c"),
        sorted.stream().map(DepthCarrier::fqn).toList());
  }

  /**
   * A filtered graph page is selected from the walk before its nodes are decided, so its own nodes
   * are decided first, as a depth-based page's are, and the ceiling cannot leave them out.
   */
  @Test
  void aFilteredGraphPageDecidesItsOwnNodesFirst() throws IOException {
    String mid = "svc.db.schema.mid_table";
    String match = "svc.db.schema.match_table";
    SearchLineageResult walk =
        new SearchLineageResult()
            .withNodes(
                new HashMap<>(
                    Map.of(
                        ROOT_FQN, new NodeInformation().withNodeDepth(0),
                        mid, new NodeInformation().withNodeDepth(1),
                        match, new NodeInformation().withNodeDepth(2))))
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(
                new HashMap<>(
                    Map.of("1", downstreamEdge(ROOT_FQN, mid), "2", downstreamEdge(mid, match))));
    builder.searchFqnsMatches = Set.of(match);
    SearchLineageRequest request =
        new SearchLineageRequest()
            .withFqn(ROOT_FQN)
            .withDirection(LineageDirection.DOWNSTREAM)
            .withUpstreamDepth(0)
            .withDownstreamDepth(2)
            .withPreservePaths(true)
            .withGraphPage(true)
            .withLayerFrom(0)
            .withLayerSize(10)
            .withQueryFilter(
                "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"tags.tagFQN\":\"PII.Sensitive\"}}]}}}");
    List<Set<String>> decidedFirst = new ArrayList<>();

    builder.searchScopedGraph(
        request,
        (walked, pageNodes) -> {
          decidedFirst.add(pageNodes);
          return LineageVisibility.EVERYTHING;
        },
        pageRequest -> new SearchLineageResult(),
        walkRequest -> walk,
        (result, ignored) -> result);

    assertEquals(List.of(Set.of(ROOT_FQN, mid, match)), decidedFirst);
  }

  private static EsLineageData downstreamEdge(String from, String to) {
    return new EsLineageData()
        .withFromEntity(new RelationshipRef().withFullyQualifiedName(from))
        .withToEntity(new RelationshipRef().withFullyQualifiedName(to));
  }

  private NodeInformation nodeWithEntity(String fqn, Map<String, Object> entity) {
    return new NodeInformation().withEntity(entity).withNodeDepth(1);
  }

  private static class TestableLineageGraphBuilder extends AbstractLineageGraphBuilder {

    TestableLineageGraphBuilder(LineageGraphConfiguration config, LineageGraphCache cache) {
      super(config, cache);
    }

    int searchFqnsCalls = 0;
    Set<String> lastSearchedHashes = Set.of();
    Set<String> searchFqnsMatches = Set.of();
    Map<String, Map<String, Object>> docsByHash = Map.of();

    @Override
    protected Map<String, Map<String, Object>> documentsByHash(
        Set<String> hashes, List<String> includeFields, Boolean includeDeleted) {
      Map<String, Map<String, Object>> result = new HashMap<>();
      docsByHash.forEach(
          (fqn, doc) -> {
            if (hashes.contains(FullyQualifiedName.buildHash(fqn))) {
              result.put(fqn, doc);
            }
          });
      return result;
    }

    @Override
    protected List<Map<String, Object>> walkHop(
        LineageDirection direction,
        Map<String, Set<String>> terms,
        String queryFilter,
        boolean includeDeleted,
        List<String> fields) {
      return List.of();
    }

    @Override
    protected Set<String> searchFqnsByHash(Set<String> hashes, String queryFilter) {
      searchFqnsCalls++;
      lastSearchedHashes = Set.copyOf(hashes);
      return searchFqnsMatches;
    }

    @Override
    protected Map<String, Map<String, Object>> documentsById(
        Set<String> ids, List<String> includeFields, Boolean includeDeleted) {
      return Map.of();
    }

    @Override
    protected Set<String> searchMatchingIds(Set<String> ids, String queryFilter) {
      return Set.of();
    }

    public SearchLineageResult searchFilteredLineageForTest(
        SearchLineageRequest request, LineageWalk lineageWalk) throws IOException {
      return super.searchFilteredLineage(request, lineageWalk);
    }

    TestableLineageGraphBuilder() {
      super();
    }

    @Override
    public int estimateGraphSize(LineageQueryContext context) {
      return 0;
    }

    @Override
    public SearchLineageResult executeInMemory(LineageQueryContext context, int batchSize)
        throws IOException {
      return new SearchLineageResult();
    }

    @Override
    public SearchLineageResult executeWithScroll(LineageQueryContext context, int batchSize)
        throws IOException {
      return new SearchLineageResult();
    }

    public List<String> sortEntityFqnsByDepthThenName(
        List<String> entityFqns, Map<String, Integer> depthByFqn) {
      return super.sortEntityFqnsByDepthThenName(entityFqns, depthByFqn);
    }

    public <T> List<T> sortEntitiesByDepthThenName(
        List<T> entities,
        java.util.function.ToIntFunction<T> depthExtractor,
        java.util.function.Function<T, String> fqnExtractor) {
      return super.sortEntitiesByDepthThenName(entities, depthExtractor, fqnExtractor);
    }

    public void cacheResultForTest(SearchLineageRequest request, SearchLineageResult result) {
      super.cacheResult(request, result);
    }

    public java.util.Optional<SearchLineageResult> checkCacheForTest(SearchLineageRequest request) {
      return super.checkCache(request);
    }
  }

  @Test
  void invalidateLineageCacheForFqnDropsEntryKeyedByThatFqn() {
    SearchLineageRequest request =
        new SearchLineageRequest().withFqn("svc.db.target").withUpstreamDepth(3);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(request, result);
    assertTrue(builder.checkCacheForTest(request).isPresent(), "Precondition: entry cached");

    builder.invalidateLineageCacheForFqn("svc.db.target");

    assertFalse(
        builder.checkCacheForTest(request).isPresent(),
        "Entry whose root FQN matches must be evicted");
  }

  @Test
  void invalidateLineageCacheForFqnDropsAllVariantsForThatRoot() {
    SearchLineageRequest depth1 =
        new SearchLineageRequest().withFqn("svc.db.root").withUpstreamDepth(1);
    SearchLineageRequest depth3 =
        new SearchLineageRequest().withFqn("svc.db.root").withUpstreamDepth(3);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());
    result.getNodes().put("svc.db.target", new NodeInformation().withNodeDepth(1));

    builder.cacheResultForTest(depth1, result);
    builder.cacheResultForTest(depth3, result);

    builder.invalidateLineageCacheForFqn("svc.db.root");

    assertFalse(
        builder.checkCacheForTest(depth1).isPresent(),
        "All cached variants for the invalidated root FQN must be evicted");
    assertFalse(
        builder.checkCacheForTest(depth3).isPresent(),
        "All cached variants for the invalidated root FQN must be evicted");
  }

  @Test
  void invalidateLineageCacheForFqnLeavesUnrelatedEntriesAlone() {
    SearchLineageRequest request =
        new SearchLineageRequest().withFqn("svc.db.kept").withUpstreamDepth(3);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());
    result.getNodes().put("svc.db.kept", new NodeInformation().withNodeDepth(0));

    builder.cacheResultForTest(request, result);

    builder.invalidateLineageCacheForFqn("svc.db.unrelated");

    assertTrue(
        builder.checkCacheForTest(request).isPresent(),
        "Unrelated cache entry must survive FQN-targeted invalidation");
  }

  @Test
  void invalidateLineageCacheForFqnIgnoresNullOrBlank() {
    SearchLineageRequest request =
        new SearchLineageRequest().withFqn("svc.db.kept").withUpstreamDepth(3);
    builder.cacheResultForTest(request, new SearchLineageResult().withNodes(new HashMap<>()));

    builder.invalidateLineageCacheForFqn(null);
    builder.invalidateLineageCacheForFqn("");

    assertTrue(builder.checkCacheForTest(request).isPresent());
  }

  // --- Cache key differentiation tests (bug: omitted fields caused collisions) ---

  @Test
  void cacheKeyDifferentiatesByLayerFrom() {
    SearchLineageRequest requestA =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withLayerFrom(0);
    SearchLineageRequest requestB =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withLayerFrom(100);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(requestA, result);

    assertFalse(
        builder.checkCacheForTest(requestB).isPresent(),
        "Requests differing only in layerFrom must not share a cache entry");
  }

  @Test
  void cacheKeyDifferentiatesByLayerSize() {
    SearchLineageRequest requestA =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withLayerSize(50);
    SearchLineageRequest requestB =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withLayerSize(999);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(requestA, result);

    assertFalse(
        builder.checkCacheForTest(requestB).isPresent(),
        "Requests differing only in layerSize must not share a cache entry");
  }

  @Test
  void cacheKeyDifferentiatesByIncludeDeleted() {
    SearchLineageRequest requestA =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withIncludeDeleted(true);
    SearchLineageRequest requestB =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withIncludeDeleted(false);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(requestA, result);

    assertFalse(
        builder.checkCacheForTest(requestB).isPresent(),
        "Requests differing only in includeDeleted must not share a cache entry");
  }

  @Test
  void cacheKeyDifferentiatesByIncludeDeletedNullVsFalse() {
    SearchLineageRequest requestNull =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3);
    SearchLineageRequest requestFalse =
        new SearchLineageRequest().withFqn(ROOT_FQN).withUpstreamDepth(3).withIncludeDeleted(false);
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(requestNull, result);

    assertFalse(
        builder.checkCacheForTest(requestFalse).isPresent(),
        "Requests differing in includeDeleted (null vs false) must not share a cache entry");
  }

  @Test
  void cacheKeyDifferentiatesByIncludeSourceFields() {
    SearchLineageRequest requestA =
        new SearchLineageRequest()
            .withFqn(ROOT_FQN)
            .withUpstreamDepth(3)
            .withIncludeSourceFields(Set.of("columns"));
    SearchLineageRequest requestB =
        new SearchLineageRequest()
            .withFqn(ROOT_FQN)
            .withUpstreamDepth(3)
            .withIncludeSourceFields(Set.of("columns", "tags"));
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(requestA, result);

    assertFalse(
        builder.checkCacheForTest(requestB).isPresent(),
        "Requests differing only in includeSourceFields must not share a cache entry");
  }

  @Test
  void cacheKeySameRequestProducesCacheHit() {
    SearchLineageRequest request =
        new SearchLineageRequest()
            .withFqn(ROOT_FQN)
            .withUpstreamDepth(3)
            .withLayerFrom(10)
            .withLayerSize(50)
            .withIncludeDeleted(true)
            .withIncludeSourceFields(Set.of("columns"));
    SearchLineageResult result = new SearchLineageResult().withNodes(new HashMap<>());

    builder.cacheResultForTest(request, result);

    assertTrue(
        builder.checkCacheForTest(request).isPresent(), "Same request must produce a cache hit");
  }

  @Test
  void firstHopFromAResolvedRootMatchesItsIdNotItsFqn() {
    UUID rootId = UUID.randomUUID();
    Set<String> hashes = Set.of("root-hash");
    Set<String> keys =
        Set.of(FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, DOWNSTREAM_NODE_KEY, PIPELINE_AS_EDGE_KEY);

    assertEquals(
        Map.of(
            "_id", Set.of(rootId.toString()),
            "upstreamLineage.fromEntity.id.keyword", Set.of(rootId.toString()),
            "upstreamLineage.pipeline.id.keyword", Set.of(rootId.toString())),
        AbstractLineageGraphBuilder.hopTerms(keys, hashes, rootId));
    assertEquals(
        Map.of(DOWNSTREAM_NODE_KEY, hashes),
        AbstractLineageGraphBuilder.hopTerms(Set.of(DOWNSTREAM_NODE_KEY), hashes, null));
  }

  @Test
  void firstHopFromAResolvedRootRejectsAKeyWithNoIdField() {
    Set<String> keys = Set.of("upstreamEntityRelationship.entity.fqnHash.keyword");

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () -> AbstractLineageGraphBuilder.hopTerms(keys, Set.of("h"), UUID.randomUUID()));

    assertTrue(error.getMessage().contains("upstreamEntityRelationship.entity.fqnHash.keyword"));
  }

  @Test
  void edgeStartsInFrontierByRootIdWhenTheRootIsResolved() {
    UUID rootId = UUID.randomUUID();
    RelationshipRef sameFqnOtherEntity =
        new RelationshipRef().withId(UUID.randomUUID()).withFqnHash("root-hash");
    RelationshipRef root = new RelationshipRef().withId(rootId).withFqnHash("root-hash");

    assertFalse(
        AbstractLineageGraphBuilder.startsInFrontier(
            sameFqnOtherEntity, Set.of("root-hash"), rootId));
    assertTrue(AbstractLineageGraphBuilder.startsInFrontier(root, Set.of("root-hash"), rootId));
    assertTrue(
        AbstractLineageGraphBuilder.startsInFrontier(
            sameFqnOtherEntity, Set.of("root-hash"), null));
  }

  @Test
  void searchFilteredLineageCachesWalkAndResolvesSoleFqnRevealWithoutSearchQuery()
      throws IOException {
    String leafFqn = "svc.db.schema.far_leaf";
    String otherFqn = "svc.db.schema.other";
    UUID rootId = UUID.randomUUID();
    SearchLineageResult walkedGraph =
        new SearchLineageResult()
            .withNodes(
                new HashMap<>(
                    Map.of(
                        ROOT_FQN,
                            new NodeInformation()
                                .withEntity(Map.of("fullyQualifiedName", ROOT_FQN))
                                .withNodeDepth(0),
                        leafFqn,
                            new NodeInformation()
                                .withEntity(Map.of("fullyQualifiedName", leafFqn))
                                .withNodeDepth(1),
                        otherFqn,
                            new NodeInformation()
                                .withEntity(Map.of("fullyQualifiedName", otherFqn))
                                .withNodeDepth(1))))
            .withDownstreamEdges(
                new HashMap<>(
                    Map.of(
                        "e1",
                        new EsLineageData()
                            .withDocId("e1")
                            .withFromEntity(new RelationshipRef().withFullyQualifiedName(ROOT_FQN))
                            .withToEntity(new RelationshipRef().withFullyQualifiedName(leafFqn)),
                        "e2",
                        new EsLineageData()
                            .withDocId("e2")
                            .withFromEntity(new RelationshipRef().withFullyQualifiedName(ROOT_FQN))
                            .withToEntity(new RelationshipRef().withFullyQualifiedName(otherFqn)))))
            .withUpstreamEdges(new HashMap<>());
    builder.docsByHash = Map.of(leafFqn, Map.of("fullyQualifiedName", leafFqn));

    int[] walkCount = {0};
    AbstractLineageGraphBuilder.LineageWalk countingWalk =
        req -> {
          walkCount[0]++;
          return walkedGraph;
        };

    SearchLineageRequest revealRequest =
        new SearchLineageRequest()
            .withFqn(ROOT_FQN)
            .withEntityType("table")
            .withRootId(rootId)
            .withUpstreamDepth(1)
            .withDownstreamDepth(2)
            .withIncludeDeleted(false)
            .withPreservePaths(true)
            .withGraphPage(true)
            .withLayerFrom(0)
            .withLayerSize(50)
            .withIncludeSourceFields(Set.of("fullyQualifiedName"))
            .withQueryFilter(
                "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"fullyQualifiedName\":\""
                    + leafFqn
                    + "\"}}]}}}");

    SearchLineageResult first = builder.searchFilteredLineageForTest(revealRequest, countingWalk);
    SearchLineageResult second = builder.searchFilteredLineageForTest(revealRequest, countingWalk);

    assertEquals(1, walkCount[0], "Second filtered reveal should reuse the cached whole walk");
    assertEquals(0, builder.searchFqnsCalls, "Sole FQN reveal must not query ES with all hashes");
    assertEquals(Set.of(ROOT_FQN, leafFqn), first.getNodes().keySet());
    assertEquals(Set.of(ROOT_FQN, leafFqn), second.getNodes().keySet());
  }

  @Test
  void searchFilteredLineageNarrowsCombinedFqnRevealToSingleHash() throws IOException {
    String leafFqn = "svc.db.schema.far_leaf";
    String otherFqn = "svc.db.schema.other";
    SearchLineageResult walkedGraph =
        new SearchLineageResult()
            .withNodes(
                new HashMap<>(
                    Map.of(
                        ROOT_FQN,
                            new NodeInformation()
                                .withEntity(Map.of("fullyQualifiedName", ROOT_FQN))
                                .withNodeDepth(0),
                        leafFqn,
                            new NodeInformation()
                                .withEntity(Map.of("fullyQualifiedName", leafFqn))
                                .withNodeDepth(1),
                        otherFqn,
                            new NodeInformation()
                                .withEntity(Map.of("fullyQualifiedName", otherFqn))
                                .withNodeDepth(1))))
            .withDownstreamEdges(
                new HashMap<>(
                    Map.of(
                        "e1",
                        new EsLineageData()
                            .withDocId("e1")
                            .withFromEntity(new RelationshipRef().withFullyQualifiedName(ROOT_FQN))
                            .withToEntity(new RelationshipRef().withFullyQualifiedName(leafFqn)))))
            .withUpstreamEdges(new HashMap<>());
    builder.searchFqnsMatches = Set.of(leafFqn);
    builder.docsByHash = Map.of(leafFqn, Map.of("fullyQualifiedName", leafFqn));

    SearchLineageRequest revealWithFilter =
        new SearchLineageRequest()
            .withFqn(ROOT_FQN)
            .withUpstreamDepth(1)
            .withDownstreamDepth(2)
            .withIncludeDeleted(false)
            .withPreservePaths(true)
            .withGraphPage(true)
            .withLayerFrom(0)
            .withLayerSize(50)
            .withIncludeSourceFields(Set.of("fullyQualifiedName"))
            .withQueryFilter(
                "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"serviceType\":\"Looker\"}},"
                    + "{\"term\":{\"fullyQualifiedName\":\""
                    + leafFqn
                    + "\"}}]}}}");

    SearchLineageResult result =
        builder.searchFilteredLineageForTest(revealWithFilter, req -> walkedGraph);

    assertEquals(1, builder.searchFqnsCalls);
    assertEquals(Set.of(FullyQualifiedName.buildHash(leafFqn)), builder.lastSearchedHashes);
    assertEquals(Set.of(ROOT_FQN, leafFqn), result.getNodes().keySet());
  }
}
