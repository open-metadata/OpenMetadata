package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.hc.core5.http.ContentTooLongException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageSceneLoader.FetchedLineage;
import org.openmetadata.service.lineage.LineageSceneLoader.LoadedScene;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class LineageSceneLoaderTest {
  private static final String FOCUS = "service.database.schema";
  private static final String FILTER = "{\"term\":{\"tags.tagFQN\":\"PII.Sensitive\"}}";
  private static final List<String> FEEDER_SOURCE_FIELDS =
      List.of("upstreamLineage.fromEntity.fullyQualifiedName");

  @Test
  void focusedInventoryUsesOneParticipantAndOneFillQueryAcrossAssetTypes() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    List<SearchRequest> searches = new ArrayList<>();
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), isNull()))
        .thenAnswer(
            call -> {
              SearchRequest request = call.getArgument(0);
              searches.add(request);
              JsonNode query = JsonUtils.readTree(request.getQueryFilter());
              assertTrue(query.toString().contains("PII.Sensitive"));
              if (request.getIncludeSourceFields().equals(FEEDER_SOURCE_FIELDS)) {
                return response(
                    List.of(
                        Map.of(
                            "upstreamLineage",
                            List.of(
                                Map.of(
                                    "fromEntity",
                                    Map.of("fullyQualifiedName", FOCUS + ".feeder"))))));
              }
              if (query.findValue("terms") != null
                  && query.findValue("terms").has("fullyQualifiedName")) {
                return response(List.of(asset("feeder", Entity.TABLE)));
              }
              if (query.findValue("exists") != null) {
                return response(List.of(asset("participant", Entity.TABLE)));
              }
              return response(
                  List.of(
                      asset("participant", Entity.TABLE),
                      asset("feeder", Entity.TABLE),
                      asset("inventory", Entity.STORED_PROCEDURE)));
            });
    when(repository.searchLineage(any(SearchLineageRequest.class), isNull()))
        .thenAnswer(
            call -> {
              SearchLineageRequest request = call.getArgument(0);
              assertTrue(request.getQueryFilter().contains("PII.Sensitive"));
              assertEquals(1, request.getUpstreamDepth());
              assertEquals(2, request.getDownstreamDepth());
              // A scene is a page: a filter is applied to the whole lineage, then cut at its size.
              assertEquals(Boolean.TRUE, request.getGraphPage());
              return LineageSceneLoader.emptyLineage();
            });

    LoadedScene loaded = new LineageSceneLoader(repository, request()).load();

    assertEquals(
        Set.of(FOCUS + ".participant", FOCUS + ".feeder", FOCUS + ".inventory"),
        loaded.lineage().getNodes().keySet());
    assertFalse(loaded.sampled());
    assertEquals(4, searches.size());
    assertTrue(searches.stream().allMatch(search -> "dataAsset".equals(search.getIndex())));
    for (SearchRequest search : List.of(searches.getFirst(), searches.getLast())) {
      assertEquals(
          LineageSceneSearch.ROOT_ASSET_ENTITY_TYPES,
          JsonUtils.convertValue(
              JsonUtils.readTree(search.getQueryFilter())
                  .at("/query/bool/filter/0/terms/entityType"),
              List.class));
    }
  }

  @Test
  void failedChildLookupMarksTheLoadedSceneSampledAndKeepsSuccessfulResults() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), isNull()))
        .thenAnswer(
            call -> {
              SearchRequest search = call.getArgument(0);
              return response(
                  search.getIncludeSourceFields().equals(FEEDER_SOURCE_FIELDS)
                      ? List.of()
                      : List.of(asset("success", Entity.TABLE), asset("failed", Entity.TABLE)));
            });
    when(repository.searchLineage(any(SearchLineageRequest.class), isNull()))
        .thenAnswer(
            call -> {
              SearchLineageRequest search = call.getArgument(0);
              if (search.getFqn().endsWith(".failed")) {
                throw new IOException("search unavailable");
              }
              return LineageSceneLoader.emptyLineage()
                  .withNodes(
                      Map.of(
                          "neighbor",
                          new NodeInformation().withEntity(asset("neighbor", Entity.TABLE))));
            });

    LoadedScene loaded = new LineageSceneLoader(repository, request()).load();

    assertTrue(loaded.sampled());
    assertTrue(loaded.lineage().getNodes().containsKey("neighbor"));
    assertTrue(loaded.lineage().getNodes().containsKey(FOCUS + ".success"));
  }

  @Test
  void focusAndChildWalksStartAtTheirOwnIds() throws Exception {
    UUID focusId = UUID.randomUUID();
    UUID childId = UUID.randomUUID();
    SearchRepository repository = mock(SearchRepository.class);
    List<SearchLineageRequest> walks = new ArrayList<>();
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), isNull()))
        .thenAnswer(
            call ->
                response(
                    ((SearchRequest) call.getArgument(0))
                            .getIncludeSourceFields()
                            .equals(FEEDER_SOURCE_FIELDS)
                        ? List.of()
                        : List.of(
                            Map.of(
                                "id",
                                childId.toString(),
                                "fullyQualifiedName",
                                FOCUS + ".child",
                                "entityType",
                                Entity.TABLE))));
    when(repository.searchLineage(any(SearchLineageRequest.class), isNull()))
        .thenAnswer(
            call -> {
              walks.add(call.getArgument(0));
              return LineageSceneLoader.emptyLineage();
            });

    new LineageSceneLoader(repository, request(FOCUS + ".table", Entity.TABLE, focusId)).load();
    new LineageSceneLoader(repository, request()).load();

    assertEquals(focusId, walks.getFirst().getRootId());
    assertEquals(childId, walks.getLast().getRootId());
    assertEquals(FOCUS + ".child", walks.getLast().getFqn());
  }

  @Test
  void crossLinksOfAFocusedPageAreDrawnAsEdges() {
    EsLineageData tree = new EsLineageData().withDocId("tree");
    EsLineageData cross = new EsLineageData().withDocId("cross");
    SearchLineageResult page =
        LineageSceneLoader.emptyLineage()
            .withDownstreamEdges(new LinkedHashMap<>(Map.of("tree", tree)))
            .withCrossEdges(new HashMap<>(Map.of("cross", cross)));

    SearchLineageResult drawn = LineageSceneLoader.withCrossLinksAsEdges(page);

    assertEquals(Map.of("tree", tree, "cross", cross), drawn.getDownstreamEdges());
    assertNull(drawn.getCrossEdges());
  }

  // Regression test for #40988: non-admin unfocused root scenes must page dataAsset with
  // band-specific _source includes via repository.search rather than issuing one unbounded
  // searchPlatformLineage(size=10000) call.
  @Test
  void nonAdminRootLineagePagesParticipantsAndHydratesMissingUpstreamAssets() throws Exception {
    UUID downstreamId = UUID.randomUUID();
    UUID upstreamId = UUID.randomUUID();
    String downstreamFqn = "snowflake.shop.public.orders";
    String upstreamFqn = "snowflake.shop.public.raw_orders";
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    List<SearchRequest> captured = new ArrayList<>();
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              SearchRequest searchRequest = call.getArgument(0);
              captured.add(searchRequest);
              return nonAdminRootResponse(
                  captured.size(), downstreamId, downstreamFqn, upstreamId, upstreamFqn);
            });

    FetchedLineage fetched =
        new LineageSceneLoader(repository, rootRequest(LineageBand.LAYER, subject)).fetchLineage();

    assertFalse(fetched.sampled());
    assertEquals(Set.of(downstreamFqn, upstreamFqn), fetched.lineage().getNodes().keySet());
    assertFalse(
        fetched.lineage().getNodes().get(downstreamFqn).getEntity().containsKey("upstreamLineage"),
        "raw upstreamLineage must be stripped from participant node maps after edge extraction");
    EsLineageData edge = fetched.lineage().getUpstreamEdges().get("edge-1");
    assertEquals(upstreamFqn, edge.getFromEntity().getFullyQualifiedName());
    assertEquals(downstreamFqn, edge.getToEntity().getFullyQualifiedName());
    assertEquals(downstreamId, edge.getToEntity().getId());
    assertEquals(2, captured.size());
    assertEquals("dataAsset", captured.getFirst().getIndex());
    assertEquals(LineageSceneSearch.ID_KEYWORD_SORT_FIELD, captured.getFirst().getSortFieldParam());
    assertEquals(LineageSceneSearch.SORT_ORDER_ASC, captured.getFirst().getSortOrder());
    assertTrue(Boolean.TRUE.equals(captured.getFirst().getTrackTotalHits()));
    assertEquals(
        LineageSceneMapper.rootParticipantSourceFields(LineageBand.LAYER),
        captured.getFirst().getIncludeSourceFields());
    assertFalse(captured.getFirst().getIncludeSourceFields().contains("columns"));
    assertFalse(captured.getFirst().getIncludeSourceFields().contains("upstreamLineage.sqlQuery"));
    assertFalse(Boolean.TRUE.equals(captured.getLast().getTrackTotalHits()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("bandHydrationCases")
  void hydrationUsesBandSpecificBatchSize(BandHydrationCase testCase) throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    List<Integer> batchSizes = new ArrayList<>();
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              SearchRequest searchRequest = call.getArgument(0);
              batchSizes.add(searchRequest.getSize());
              return hydratedResponseForTerms(searchRequest);
            });
    SearchLineageResult lineage = missingUpstreamLineage(testCase.missingCount());

    boolean truncated =
        new LineageSceneLoader(repository, rootRequest(testCase.band(), subject))
            .hydrateMissingRootLineageAssets(lineage, LineageSceneSearch.MAX_ROOT_RESPONSE_BYTES);

    assertFalse(truncated);
    assertEquals(testCase.expectedBatchSizes(), batchSizes);
    assertEquals(testCase.missingCount(), lineage.getNodes().size());
  }

  @Test
  void hydrationSplitsOversizedBatchOnContentTooLongException() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    List<Integer> attemptedSizes = new ArrayList<>();
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              SearchRequest searchRequest = call.getArgument(0);
              attemptedSizes.add(searchRequest.getSize());
              return oversizedBatchResponse(searchRequest, 2);
            });
    SearchLineageResult lineage = missingUpstreamLineage(4);

    boolean truncated =
        new LineageSceneLoader(repository, rootRequest(LineageBand.FIELD, subject))
            .hydrateMissingRootLineageAssets(lineage, LineageSceneSearch.MAX_ROOT_RESPONSE_BYTES);

    assertFalse(truncated);
    assertEquals(List.of(4, 2, 2), attemptedSizes);
    assertEquals(4, lineage.getNodes().size());
  }

  @Test
  void hydrationStopsAndMarksSampledWhenResponseByteBudgetIsExhausted() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    List<Integer> batchSizes = new ArrayList<>();
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              SearchRequest searchRequest = call.getArgument(0);
              batchSizes.add(searchRequest.getSize());
              return hydratedResponseForTerms(searchRequest);
            });
    SearchLineageResult lineage = missingUpstreamLineage(60);

    boolean truncated =
        new LineageSceneLoader(repository, rootRequest(LineageBand.FIELD, subject))
            .hydrateMissingRootLineageAssets(lineage, 100L);

    assertTrue(truncated);
    assertEquals(List.of(50), batchSizes);
    assertEquals(50, lineage.getNodes().size());
  }

  @Test
  void hydrationBudgetRetainsReservedMinimumWhenParticipantScanExceedsCap() {
    assertEquals(50L * 1024 * 1024, LineageSceneLoader.hydrationResponseBudget(14L * 1024 * 1024));
    assertEquals(
        LineageSceneSearch.ROOT_HYDRATION_MIN_BUDGET_BYTES,
        LineageSceneLoader.hydrationResponseBudget(
            LineageSceneSearch.ROOT_PARTICIPANT_RESPONSE_BUDGET_BYTES));
    assertEquals(
        LineageSceneSearch.ROOT_HYDRATION_MIN_BUDGET_BYTES,
        LineageSceneLoader.hydrationResponseBudget(70L * 1024 * 1024));
  }

  @Test
  void hydrationRethrowsContentTooLongAtBatchSizeOne() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenThrow(new ContentTooLongException("single hydrated doc exceeds 100 MB"));
    SearchLineageResult lineage = missingUpstreamLineage(1);
    LineageSceneLoader loader =
        new LineageSceneLoader(repository, rootRequest(LineageBand.FIELD, subject));

    assertThrows(
        ContentTooLongException.class,
        () ->
            loader.hydrateMissingRootLineageAssets(
                lineage, LineageSceneSearch.MAX_ROOT_RESPONSE_BYTES));
  }

  @Test
  void loadPropagatesParticipantTruncationIntoSampledFlag() throws Exception {
    UUID tableId = UUID.randomUUID();
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenReturn(
            Response.ok(
                    JsonUtils.pojoToJson(
                        Map.of(
                            "timed_out",
                            true,
                            "_shards",
                            Map.of("failed", 0),
                            "hits",
                            Map.of(
                                "total",
                                Map.of("value", 1),
                                "hits",
                                List.of(
                                    Map.of(
                                        "_source",
                                        Map.of(
                                            "id",
                                            tableId.toString(),
                                            "fullyQualifiedName",
                                            "snowflake.shop.public.orders",
                                            "entityType",
                                            Entity.TABLE,
                                            "service",
                                            Map.of(
                                                "id",
                                                UUID.randomUUID().toString(),
                                                "type",
                                                Entity.DATABASE_SERVICE,
                                                "name",
                                                "snowflake",
                                                "fullyQualifiedName",
                                                "snowflake"))))))))
                .build());
    when(repository.genericAggregation(anyString(), eq("dataAsset"), any(), eq(subject)))
        .thenReturn(new DataQualityReport().withData(List.of()));

    LoadedScene loaded =
        new LineageSceneLoader(repository, rootRequest(LineageBand.LAYER, subject)).load();

    assertTrue(loaded.sampled());
    assertEquals(Set.of("snowflake.shop.public.orders"), loaded.lineage().getNodes().keySet());
  }

  @Test
  void hydrationMarksSampledOnPartialShardFailure() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenReturn(
            Response.ok(
                    "{\"timed_out\":true,\"_shards\":{\"failed\":1},\"hits\":{\"total\":{\"value\":1},\"hits\":[]}}")
                .build());
    SearchLineageResult lineage = missingUpstreamLineage(2);

    boolean truncated =
        new LineageSceneLoader(repository, rootRequest(LineageBand.ASSET, subject))
            .hydrateMissingRootLineageAssets(lineage, LineageSceneSearch.MAX_ROOT_RESPONSE_BYTES);

    assertTrue(truncated);
  }

  private static Stream<BandHydrationCase> bandHydrationCases() {
    return Stream.of(
        new BandHydrationCase(LineageBand.ASSET, 260, List.of(250, 10)),
        new BandHydrationCase(LineageBand.FIELD, 60, List.of(50, 10)));
  }

  private record BandHydrationCase(
      LineageBand band, int missingCount, List<Integer> expectedBatchSizes) {}

  private static SubjectContext nonAdminSubject() {
    return new SubjectContext(
        new User()
            .withName("analyst")
            .withIsAdmin(false)
            .withRoles(List.of(new EntityReference().withName("DomainOnlyAccessRole")))
            .withDomains(List.of(new EntityReference().withFullyQualifiedName("Engineering"))),
        null);
  }

  private static LineageSceneRequest rootRequest(LineageBand band, SubjectContext subject) {
    return new LineageSceneRequest(
        null, null, null, LineageLens.SERVICE, band, 2, 2, 200, null, false, null, subject);
  }

  private static Response nonAdminRootResponse(
      int callNumber,
      UUID downstreamId,
      String downstreamFqn,
      UUID upstreamId,
      String upstreamFqn) {
    if (callNumber == 1) {
      Map<String, Object> downstream = new LinkedHashMap<>();
      downstream.put("id", downstreamId.toString());
      downstream.put("fullyQualifiedName", downstreamFqn);
      downstream.put("entityType", Entity.TABLE);
      downstream.put(
          "upstreamLineage",
          List.of(
              Map.of(
                  "docUniqueId",
                  "edge-1",
                  "fromEntity",
                  Map.of(
                      "id",
                      upstreamId.toString(),
                      "type",
                      Entity.TABLE,
                      "fullyQualifiedName",
                      upstreamFqn))));
      return responseWithSort(List.of(Map.of("_source", downstream, "sort", List.of("id-1"))), 1);
    }
    Map<String, Object> upstream =
        Map.of(
            "id",
            upstreamId.toString(),
            "fullyQualifiedName",
            upstreamFqn,
            "entityType",
            Entity.TABLE);
    return response(List.of(upstream));
  }

  private static SearchLineageResult missingUpstreamLineage(int count) {
    SearchLineageResult lineage = LineageSceneLoader.emptyLineage();
    IntStream.range(0, count)
        .forEach(
            index -> {
              String fqn = "svc.db.schema.upstream_" + index;
              lineage
                  .getUpstreamEdges()
                  .put(
                      "edge-" + index,
                      new EsLineageData()
                          .withDocId("edge-" + index)
                          .withFromEntity(
                              new RelationshipRef()
                                  .withId(UUID.randomUUID())
                                  .withType(Entity.TABLE)
                                  .withFullyQualifiedName(fqn)));
            });
    return lineage;
  }

  private static Response oversizedBatchResponse(SearchRequest searchRequest, int maxBatchSize)
      throws IOException {
    if (searchRequest.getSize() > maxBatchSize) {
      throw new IOException(
          "response exceeded buffer limit",
          new ContentTooLongException("entity content is too long [120000000]"));
    }
    return hydratedResponseForTerms(searchRequest);
  }

  private static Response hydratedResponseForTerms(SearchRequest searchRequest) {
    JsonNode termsNode =
        JsonUtils.readTree(searchRequest.getQueryFilter())
            .at("/query/bool/must/0/terms/fullyQualifiedName");
    List<Map<String, Object>> assets = new ArrayList<>();
    termsNode.forEach(
        fqn ->
            assets.add(
                Map.of(
                    "id",
                    UUID.randomUUID().toString(),
                    "fullyQualifiedName",
                    fqn.asText(),
                    "entityType",
                    Entity.TABLE)));
    return response(assets);
  }

  private static Response responseWithSort(List<Map<String, Object>> hits, int total) {
    return Response.ok(
            JsonUtils.pojoToJson(
                Map.of("hits", Map.of("total", Map.of("value", total), "hits", hits))))
        .build();
  }

  private static LineageSceneRequest request() {
    return request(FOCUS, Entity.DATABASE_SCHEMA, null);
  }

  private static LineageSceneRequest request(String focusFqn, String entityType, UUID focusId) {
    return new LineageSceneRequest(
        focusFqn,
        entityType,
        focusId,
        LineageLens.SERVICE,
        LineageBand.ASSET,
        1,
        2,
        10,
        LineageSceneQuery.parseQueryFilter(FILTER),
        false,
        null,
        null);
  }

  private static Map<String, Object> asset(String name, String type) {
    return Map.of("id", name, "fullyQualifiedName", FOCUS + "." + name, "entityType", type);
  }

  private static Response response(List<Map<String, Object>> assets) {
    return Response.ok(
            JsonUtils.pojoToJson(
                Map.of(
                    "hits",
                    Map.of(
                        "total", Map.of("value", assets.size()),
                        "hits", assets.stream().map(asset -> Map.of("_source", asset)).toList()))))
        .build();
  }
}
