package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.apache.hc.core5.http.ContentTooLongException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageSceneSearch.RootParticipantsResult;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class LineageSceneSearchTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"term\":{\"tags.tagFQN\":\"PII.Sensitive\"}}",
        "{\"query\":{\"term\":{\"tags.tagFQN\":\"PII.Sensitive\"}}}"
      })
  void everyAssetLookupPreservesUserFilterAndDomainScope(String filter) throws Exception {
    SubjectContext subject =
        new SubjectContext(
            new User()
                .withName("reader")
                .withRoles(List.of(new EntityReference().withName("DomainOnlyAccessRole")))
                .withDomains(List.of(new EntityReference().withFullyQualifiedName("Engineering"))),
            null);
    LineageSceneRequest request =
        new LineageSceneRequest(
            "service",
            Entity.DATABASE_SERVICE,
            null,
            LineageLens.SERVICE,
            LineageBand.FIELD,
            1,
            2,
            25,
            LineageSceneQuery.parseQueryFilter(filter),
            true,
            null,
            subject);
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString()))
        .thenAnswer(call -> "test_" + call.getArgument(0));
    List<SearchRequest> searches = new ArrayList<>();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              searches.add(call.getArgument(0));
              return Response.ok(
                      "{\"hits\":{\"hits\":[{\"_source\":{\"id\":\"asset\"}}],\"total\":{\"value\":1}}}")
                  .build();
            });
    LineageSceneSearch search = new LineageSceneSearch(repository, request);

    assertEquals(
        List.of(Map.of("id", "asset")),
        search.searchRootAssets("service.name", "service", Entity.TABLE, 25).assets());
    search.searchFocusedAssets("service.name", "service", 25, "upstreamLineage.docId");
    search.searchFeederDocuments("service", 25);
    search.searchAssetsByTerms(
        "fullyQualifiedName", List.of("service.db.schema.table"), "dataAsset", 25);

    JsonNode userClause = JsonUtils.readTree(request.queryFilterJson()).path("query");
    assertEquals(4, searches.size());
    for (SearchRequest captured : searches) {
      JsonNode query = JsonUtils.readTree(captured.getQueryFilter());
      assertTrue(
          StreamSupport.stream(query.at("/query/bool/must").spliterator(), false)
              .anyMatch(userClause::equals));
      assertTrue(query.toString().contains("Engineering"));
      assertTrue(captured.getDeleted());
      assertFalse(captured.getIncludeAggregations());
    }
    assertEquals("test_dataAsset", searches.get(1).getIndex());
    assertEquals(
        LineageSceneSearch.ROOT_ASSET_ENTITY_TYPES,
        JsonUtils.convertValue(
            JsonUtils.readTree(searches.get(1).getQueryFilter())
                .at("/query/bool/filter/0/terms/entityType"),
            List.class));
    assertEquals(
        List.of("upstreamLineage.fromEntity.fullyQualifiedName"),
        searches.get(2).getIncludeSourceFields());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("bandProjectionCases")
  void rootParticipantSourceFieldsMatchBandProjection(BandProjectionCase testCase) {
    List<String> fields = LineageSceneMapper.rootParticipantSourceFields(testCase.band());

    assertTrue(
        fields.containsAll(testCase.requiredFields()),
        "Missing required fields for " + testCase.band() + ": " + testCase.requiredFields());
    assertTrue(
        testCase.excludedFields().stream().noneMatch(fields::contains),
        "Unexpected excluded fields present for "
            + testCase.band()
            + ": "
            + testCase.excludedFields());
  }

  @Test
  void rootParticipantSearchStopsAtParticipantCapAndMarksTruncated() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    List<SearchRequest> requests = new ArrayList<>();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              requests.add(call.getArgument(0));
              return hitPage(3, 5, "p1");
            });

    RootParticipantsResult result =
        new LineageSceneSearch(repository, rootRequest(LineageBand.LAYER, subject))
            .searchRootLineageParticipants(3, 1_000_000L);

    assertEquals(3, result.assets().size());
    assertEquals(5, result.total());
    assertTrue(result.truncated());
    assertEquals(1, requests.size());
    assertEquals(3, requests.getFirst().getSize());
  }

  @Test
  void rootParticipantSearchMarksTruncatedWhenTotalIsLowerBound() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenReturn(hitPageWithRelation(3, 3, "gte", "p1"));

    RootParticipantsResult result =
        new LineageSceneSearch(repository, rootRequest(LineageBand.LAYER, subject))
            .searchRootLineageParticipants(3, 1_000_000L);

    assertEquals(3, result.assets().size());
    assertTrue(result.truncated());
  }

  @Test
  void rootParticipantSearchStopsAtResponseByteBudgetWhileKeepingFirstPage() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    List<SearchRequest> requests = new ArrayList<>();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              requests.add(call.getArgument(0));
              return hitPage(500, 1000, "p1");
            });

    RootParticipantsResult result =
        new LineageSceneSearch(repository, rootRequest(LineageBand.LAYER, subject))
            .searchRootLineageParticipants(1000, 10L);

    assertEquals(500, result.assets().size());
    assertTrue(result.responseBytes() > 10L);
    assertTrue(result.truncated());
    assertEquals(1, requests.size());
  }

  @Test
  void rootParticipantSearchHalvesPageSizeAndRetriesSameCursorOnContentTooLong() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    List<Integer> requestedSizes = new ArrayList<>();
    List<List<Object>> cursors = new ArrayList<>();
    AtomicInteger successfulPages = new AtomicInteger();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              SearchRequest searchRequest = call.getArgument(0);
              requestedSizes.add(searchRequest.getSize());
              cursors.add(searchRequest.getSearchAfter());
              return adaptivePageResponse(searchRequest, 50, successfulPages);
            });

    RootParticipantsResult result =
        new LineageSceneSearch(repository, rootRequest(LineageBand.FIELD, subject))
            .searchRootLineageParticipants(500, 10_000_000L);

    assertEquals(60, result.assets().size());
    assertFalse(result.truncated());
    assertEquals(List.of(100, 50, 50), requestedSizes);
    assertEquals(Arrays.asList(null, null, List.of("p1-49", "name-49")), cursors);
  }

  @Test
  void rootParticipantSearchRethrowsContentTooLongAtPageSizeOne() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenThrow(
            new IOException(
                "response exceeded buffer limit",
                new ContentTooLongException("single doc exceeds 100 MB")));

    LineageSceneSearch search =
        new LineageSceneSearch(repository, rootRequest(LineageBand.FIELD, subject));

    IOException error =
        assertThrows(IOException.class, () -> search.searchRootLineageParticipants(1, 10_000_000L));
    assertTrue(error.getCause() instanceof ContentTooLongException);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("incompletePageCases")
  void rootParticipantSearchMarksTruncatedOnIncompleteOrStuckPage(IncompletePageCase testCase)
      throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    AtomicInteger callCount = new AtomicInteger();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(call -> Response.ok(testCase.pageJson(callCount.getAndIncrement())).build());

    RootParticipantsResult result =
        new LineageSceneSearch(repository, rootRequest(LineageBand.LAYER, subject))
            .searchRootLineageParticipants(1000, 10_000_000L);

    assertTrue(result.truncated());
    assertEquals(testCase.expectedCalls(), callCount.get());
  }

  @Test
  void rootParticipantSearchPreservesNullAndTypedSortValuesInSearchAfter() throws Exception {
    SubjectContext subject = nonAdminSubject();
    SearchRepository repository = stubRepository();
    List<SearchRequest> requests = new ArrayList<>();
    when(repository.search(any(SearchRequest.class), eq(subject)))
        .thenAnswer(
            call -> {
              requests.add(call.getArgument(0));
              return nullSortPageResponse(requests.size());
            });

    RootParticipantsResult result =
        new LineageSceneSearch(repository, rootRequest(LineageBand.FIELD, subject))
            .searchRootLineageParticipants(500, 10_000_000L);

    assertFalse(result.truncated());
    assertEquals(2, requests.size());
    assertEquals(Arrays.asList("uuid-99", null, 42L, 3.5), requests.get(1).getSearchAfter());
    assertFalse(Boolean.TRUE.equals(requests.get(1).getTrackTotalHits()));
  }

  private static Stream<BandProjectionCase> bandProjectionCases() {
    return Stream.of(
        new BandProjectionCase(
            LineageBand.LAYER,
            List.of(
                "id",
                "fullyQualifiedName",
                "upstreamLineage.docUniqueId",
                "upstreamLineage.fromEntity",
                "upstreamLineage.assetEdges",
                "upstreamLineage.source"),
            List.of(
                "columns",
                "upstreamLineage",
                "upstreamLineage.docId",
                "upstreamLineage.columns",
                "upstreamLineage.sqlQuery",
                "upstreamLineage.tempLineageTables",
                "upstreamLineage.pipeline",
                "upstreamLineage.pipeline.id",
                "upstreamLineage.pipelineEntityType")),
        new BandProjectionCase(
            LineageBand.ASSET,
            List.of(
                "id",
                "upstreamLineage.docId",
                "upstreamLineage.fromEntity",
                "upstreamLineage.pipeline.id",
                "upstreamLineage.pipeline.fullyQualifiedName",
                "upstreamLineage.pipelineEntityType",
                "upstreamLineage.description",
                "upstreamLineage.sqlQuery",
                "upstreamLineage.tempLineageTables"),
            List.of(
                "columns",
                "upstreamLineage",
                "upstreamLineage.columns",
                "upstreamLineage.pipeline")),
        new BandProjectionCase(
            LineageBand.FIELD,
            List.of(
                "columns",
                "upstreamLineage.docId",
                "upstreamLineage.fromEntity",
                "upstreamLineage.pipeline.id",
                "upstreamLineage.pipelineEntityType",
                "upstreamLineage.description",
                "upstreamLineage.sqlQuery",
                "upstreamLineage.columns"),
            List.of(
                "upstreamLineage",
                "upstreamLineage.pipeline",
                "upstreamLineage.tempLineageTables")));
  }

  private static Stream<IncompletePageCase> incompletePageCases() {
    return Stream.of(
        new IncompletePageCase(
            "timed_out response",
            List.of(
                "{\"timed_out\":true,\"_shards\":{\"failed\":0},\"hits\":{\"total\":{\"value\":1},\"hits\":[]}}"),
            1),
        new IncompletePageCase(
            "failed shard response",
            List.of(
                "{\"timed_out\":false,\"_shards\":{\"failed\":1},\"hits\":{\"total\":{\"value\":1},\"hits\":[]}}"),
            1),
        new IncompletePageCase(
            "missing sort cursor on full page", List.of(fullPageWithoutSort(500)), 1),
        new IncompletePageCase(
            "unchanged search_after cursor across pages",
            List.of(
                fullPageWithConstantSort(500, "stuck-id"),
                fullPageWithConstantSort(500, "stuck-id")),
            2));
  }

  private record BandProjectionCase(
      LineageBand band, List<String> requiredFields, List<String> excludedFields) {}

  private record IncompletePageCase(String label, List<String> pages, int expectedCalls) {
    String pageJson(int index) {
      return pages.get(Math.min(index, pages.size() - 1));
    }

    @Override
    public String toString() {
      return label;
    }
  }

  private static SubjectContext nonAdminSubject() {
    return new SubjectContext(
        new User()
            .withName("reader")
            .withIsAdmin(false)
            .withRoles(List.of(new EntityReference().withName("DomainOnlyAccessRole")))
            .withDomains(List.of(new EntityReference().withFullyQualifiedName("Engineering"))),
        null);
  }

  private static LineageSceneRequest rootRequest(LineageBand band, SubjectContext subject) {
    return new LineageSceneRequest(
        null, null, null, LineageLens.SERVICE, band, 2, 2, 200, null, false, null, subject);
  }

  private static SearchRepository stubRepository() {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    return repository;
  }

  private static Response adaptivePageResponse(
      SearchRequest request, int maxAllowedSize, AtomicInteger successfulPages) throws IOException {
    if (request.getSize() > maxAllowedSize) {
      throw new IOException(
          "response exceeded buffer limit",
          new ContentTooLongException("entity content is too long [120000000]"));
    }
    int pageNumber = successfulPages.incrementAndGet();
    return pageNumber == 1 ? hitPage(50, 60, "p1") : hitPage(10, 60, "p2");
  }

  private static Response nullSortPageResponse(int callNumber) {
    if (callNumber == 1) {
      List<Map<String, Object>> hits =
          IntStream.range(0, 100)
              .mapToObj(
                  index -> {
                    Map<String, Object> hit = new LinkedHashMap<>();
                    hit.put("_source", Map.of("id", "uuid-" + index));
                    hit.put("sort", Arrays.asList("uuid-" + index, null, 42, 3.5));
                    return hit;
                  })
              .toList();
      return Response.ok(
              JsonUtils.pojoToJson(
                  Map.of("hits", Map.of("total", Map.of("value", 100), "hits", hits))))
          .build();
    }
    return Response.ok("{\"hits\":{\"total\":{\"value\":100},\"hits\":[]}}").build();
  }

  private static Response hitPage(int count, int total, String prefix) {
    return hitPageWithRelation(count, total, "eq", prefix);
  }

  private static Response hitPageWithRelation(
      int count, int total, String relation, String prefix) {
    List<Map<String, Object>> hits =
        IntStream.range(0, count)
            .mapToObj(
                index ->
                    Map.<String, Object>of(
                        "_source",
                        Map.of("id", prefix + "-" + index),
                        "sort",
                        List.of(prefix + "-" + index, "name-" + index)))
            .toList();
    return Response.ok(
            JsonUtils.pojoToJson(
                Map.of(
                    "hits",
                    Map.of("total", Map.of("value", total, "relation", relation), "hits", hits))))
        .build();
  }

  private static String fullPageWithoutSort(int count) {
    List<Map<String, Object>> hits =
        IntStream.range(0, count)
            .mapToObj(index -> Map.<String, Object>of("_source", Map.of("id", "id-" + index)))
            .toList();
    return JsonUtils.pojoToJson(
        Map.of("hits", Map.of("total", Map.of("value", count + 10), "hits", hits)));
  }

  private static String fullPageWithConstantSort(int count, String sortId) {
    List<Map<String, Object>> hits =
        IntStream.range(0, count)
            .mapToObj(
                index ->
                    Map.<String, Object>of(
                        "_source", Map.of("id", "id-" + index), "sort", List.of(sortId)))
            .toList();
    return JsonUtils.pojoToJson(
        Map.of("hits", Map.of("total", Map.of("value", count * 3), "hits", hits)));
  }
}
