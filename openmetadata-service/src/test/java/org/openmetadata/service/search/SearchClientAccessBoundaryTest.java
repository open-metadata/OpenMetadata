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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.json.Json;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.LineChart;
import org.openmetadata.schema.dataInsight.custom.LineChartMetric;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchAccessBoundaryScanner.ReadBoundaryViolations;
import org.openmetadata.service.search.SearchAccessBoundaryScanner.ScanReport;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Per-file count ratchet guard preventing new callers (or allowlisted files growing) from bypassing
 * {@link SearchClient}'s {@link AccessScope} read boundary via direct ES/OS client imports,
 * low-level escape hatches, unchecked {@link AccessScope#system(String)} calls, method references,
 * literal-null / null-variable subjects, or legacy subjectless reads, across both {@code
 * openmetadata-service} and {@code openmetadata-mcp}.
 */
class SearchClientAccessBoundaryTest {

  private static final Map<String, Integer> RAW_CLIENT_IMPORT_LIMITS =
      Map.ofEntries(
          Map.entry("org/openmetadata/service/apps/bundles/insights/DataInsightsApp.java", 1),
          Map.entry(
              "org/openmetadata/service/apps/bundles/insights/search/elasticsearch/ElasticSearchDataInsightsClient.java",
              3),
          Map.entry(
              "org/openmetadata/service/apps/bundles/insights/search/opensearch/OpenSearchDataInsightsClient.java",
              2),
          Map.entry(
              "org/openmetadata/service/apps/bundles/insights/workflows/dataAssets/processors/DataInsightsElasticSearchProcessor.java",
              1),
          Map.entry(
              "org/openmetadata/service/apps/bundles/insights/workflows/dataAssets/processors/DataInsightsOpenSearchProcessor.java",
              1),
          Map.entry(
              "org/openmetadata/service/apps/bundles/searchIndex/ElasticSearchBulkSink.java", 8),
          Map.entry("org/openmetadata/service/apps/bundles/searchIndex/OpenSearchBulkSink.java", 9),
          Map.entry(
              "org/openmetadata/service/apps/bundles/searchIndex/OpenSearchIndexSink.java", 5),
          Map.entry("org/openmetadata/service/lineage/LineageSceneQuery.java", 7),
          Map.entry("org/openmetadata/service/lineage/LineageSceneRequest.java", 1),
          Map.entry("org/openmetadata/service/resources/databases/DatabaseSchemaResource.java", 1),
          Map.entry("org/openmetadata/service/resources/lineage/LineageResource.java", 1),
          Map.entry("org/openmetadata/service/resources/search/SearchResource.java", 2),
          Map.entry("org/openmetadata/service/search/OntologyChunkIndex.java", 6),
          Map.entry("org/openmetadata/service/search/OntologyTermBulkWrite.java", 5),
          Map.entry("org/openmetadata/service/search/SearchIndexRetryWorker.java", 2),
          Map.entry("org/openmetadata/service/workflows/searchIndex/ReindexingUtil.java", 1));

  private static final Map<String, Integer> ESCAPE_CALL_LIMITS =
      Map.ofEntries(
          Map.entry("org/openmetadata/service/aicontext/PersonaContextRuleValidation.java", 1),
          Map.entry("org/openmetadata/service/apps/bundles/insights/DataInsightsApp.java", 2),
          Map.entry(
              "org/openmetadata/service/apps/bundles/insights/workflows/dataAssets/TestCaseSnapshotStore.java",
              5),
          Map.entry("org/openmetadata/service/jdbi3/ColumnRepository.java", 2),
          Map.entry(
              "org/openmetadata/service/resources/testsupport/TestSupportSearchResource.java", 2),
          Map.entry("org/openmetadata/service/search/SearchRepository.java", 1),
          Map.entry("org/openmetadata/service/search/fitness/SearchRestProbe.java", 1),
          Map.entry("org/openmetadata/service/util/OpenMetadataOperations.java", 1));

  private static final Map<String, Integer> LEGACY_SUBJECTLESS_READ_LIMITS =
      Map.ofEntries(
          Map.entry("org/openmetadata/service/aicontext/PersonaContextBuilder.java", 1),
          Map.entry(
              "org/openmetadata/service/governance/workflows/elements/triggers/impl/FetchEntitiesImpl.java",
              1),
          Map.entry("org/openmetadata/service/jdbi3/DataInsightSystemChartRepository.java", 1),
          Map.entry("org/openmetadata/service/jdbi3/KpiRepository.java", 3),
          Map.entry("org/openmetadata/service/jdbi3/TestCaseRepository.java", 2),
          Map.entry("org/openmetadata/service/jdbi3/TestSuiteRepository.java", 3),
          Map.entry("org/openmetadata/service/search/DefaultInheritedFieldEntitySearch.java", 1),
          Map.entry("org/openmetadata/service/search/SearchRepository.java", 6));

  private static final Map<String, Integer> SYSTEM_SCOPE_CALL_LIMITS =
      Map.ofEntries(
          Map.entry("org/openmetadata/service/jdbi3/DataInsightSystemChartRepository.java", 1),
          Map.entry("org/openmetadata/service/jdbi3/GlossaryTermRepository.java", 1),
          Map.entry("org/openmetadata/service/search/SearchRepository.java", 1),
          Map.entry("org/openmetadata/service/workflows/searchIndex/ReindexingUtil.java", 1));

  @Test
  void enforcePerFileCountRatchetsAcrossOpenMetadataService() throws IOException {
    ScanReport report = SearchAccessBoundaryScanner.scanDirectory(Path.of("src/main/java"));

    List<String> rawImportExceedances =
        SearchAccessBoundaryScanner.findCountExceedances(
            report.rawImportCounts(), RAW_CLIENT_IMPORT_LIMITS);
    assertTrue(
        rawImportExceedances.isEmpty(),
        "New or additional raw ES/OS client imports outside search engine packages: "
            + rawImportExceedances);

    List<String> escapeExceedances =
        SearchAccessBoundaryScanner.findCountExceedances(
            report.escapeCallCounts(), ESCAPE_CALL_LIMITS);
    assertTrue(
        escapeExceedances.isEmpty(),
        "New or additional getHighLevelClient / getLowLevelClient / rawSearchRequest calls: "
            + escapeExceedances);

    assertTrue(
        report.literalNullCallsByFile().isEmpty(),
        "Use SearchClient.forScope(AccessScope.system(...)) or AccessScope.forUser(...) instead of"
            + " passing null as SubjectContext/AccessScope: "
            + report.literalNullCallsByFile());

    assertTrue(
        report.methodReferenceCallsByFile().isEmpty(),
        "Avoid unscoped search read method references (use ScopedSearchClient instead): "
            + report.methodReferenceCallsByFile());

    Map<String, Integer> legacyCounts = toCountMap(report.legacySubjectlessCallsByFile());
    List<String> legacyExceedances =
        SearchAccessBoundaryScanner.findCountExceedances(
            legacyCounts, LEGACY_SUBJECTLESS_READ_LIMITS);
    assertTrue(
        legacyExceedances.isEmpty(),
        "New or additional legacy subjectless search/pagination/aggregation/DI reads: "
            + legacyExceedances
            + " | details="
            + report.legacySubjectlessCallsByFile());

    List<String> systemScopeExceedances =
        SearchAccessBoundaryScanner.findCountExceedances(
            report.systemScopeCallCounts(), SYSTEM_SCOPE_CALL_LIMITS);
    assertTrue(
        systemScopeExceedances.isEmpty(),
        "New AccessScope.system(...) call sites require explicit review and ratchet entry: "
            + systemScopeExceedances);
  }

  @Test
  void enforceZeroEscapeBoundaryAcrossOpenMetadataMcp() throws IOException {
    Path mcpJavaRoot = Path.of("../openmetadata-mcp/src/main/java");
    if (Files.isDirectory(mcpJavaRoot)) {
      ScanReport report = SearchAccessBoundaryScanner.scanDirectory(mcpJavaRoot);

      assertTrue(
          report.rawImportCounts().isEmpty(),
          "openmetadata-mcp must not import raw ES/OS clients: " + report.rawImportCounts());
      assertTrue(
          report.escapeCallCounts().isEmpty(),
          "openmetadata-mcp must not call low-level search client escape hatches: "
              + report.escapeCallCounts());
      assertTrue(
          report.literalNullCallsByFile().isEmpty(),
          "openmetadata-mcp must not pass null SubjectContext/AccessScope to search reads: "
              + report.literalNullCallsByFile());
      assertTrue(
          report.legacySubjectlessCallsByFile().isEmpty(),
          "openmetadata-mcp must not invoke legacy subjectless search reads: "
              + report.legacySubjectlessCallsByFile());
      assertTrue(
          report.methodReferenceCallsByFile().isEmpty(),
          "openmetadata-mcp must not use unscoped search method references: "
              + report.methodReferenceCallsByFile());
      assertTrue(
          report.systemScopeCallCounts().isEmpty(),
          "openmetadata-mcp must not create unchecked AccessScope.system(...) reads: "
              + report.systemScopeCallCounts());
    }
  }

  @Test
  void scannerDetectsPaginationNullVariablesMethodRefsLexicalScopesAndCountRatchets() {
    String legacyAndBypassSample =
        """
        class NewCaller {
          void run(SearchClient client, AggregationRequest req, DataInsightCustomChart chart,
              SearchRequest searchReq, SearchSettings settings, SearchSortFilter sort)
              throws Exception {
            client.aggregate(req);
            client.buildDIChart(chart, 0L, 1L, true);
            client.buildDIChart(chart, 0L, 1L);
            client.previewSearch(searchReq, null, settings);
            client.previewSearch(searchReq, (SubjectContext) null, settings);
            client.getEntityTypeCounts(searchReq, "table");
            client.genericAggregation("*", "table", agg);
            client.listWithOffset("{}", 10, 0, "table", sort, "*", null);
            client.listWithOffset("{}", 10, 0, "table", sort, "*", null, null);
            client.listWithOffset("{}", 10, 0, "table", sort, "*", null, null, List.of());
            client.listWithDeepPagination("table", "*", "{}", new String[0], sort, 10, null);
            client.listWithDeepPagination("table", "*", "{}", new String[0], sort, 10, null, null);
            SubjectContext missing = null;
            client.search(searchReq, missing);
            var ref = client::aggregate;
          }
        }
        """;
    ReadBoundaryViolations findings =
        SearchAccessBoundaryScanner.findReadBoundaryViolations(legacyAndBypassSample);
    assertEquals(6, findings.literalNullCalls().size(), () -> findings.toString());
    assertTrue(findings.literalNullCalls().stream().anyMatch(s -> s.contains("listWithOffset(8")));
    assertTrue(findings.literalNullCalls().stream().anyMatch(s -> s.contains("listWithOffset(9")));
    assertTrue(
        findings.literalNullCalls().stream().anyMatch(s -> s.contains("listWithDeepPagination(8")));
    assertTrue(findings.literalNullCalls().stream().anyMatch(s -> s.contains("search(2")));
    assertEquals(7, findings.legacySubjectlessCalls().size(), () -> findings.toString());
    assertTrue(
        findings.legacySubjectlessCalls().stream().anyMatch(s -> s.contains("listWithOffset(7")));
    assertTrue(
        findings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("listWithDeepPagination(7")));
    assertEquals(List.of("client::aggregate"), findings.methodReferenceCalls());

    // Same-named ScopedSearchClient in one method must not exempt an unscoped SearchClient in
    // another method or block, nor a shadowing parameter over a ScopedSearchClient field.
    String sameNamedAcrossScopes =
        """
        class SameNameAcrossMethods {
          private final ScopedSearchClient fieldClient;

          void scopedMethod(ScopedSearchClient client, AggregationRequest req,
              SearchSortFilter sort) throws Exception {
            client.aggregate(req);
            client.listWithOffset("{}", 10, 0, "table", sort, "*", null);
            client.listWithDeepPagination("table", "*", "{}", new String[0], sort, 10, null);
            if (req != null) {
              ScopedSearchClient local = client;
              local.aggregate(req);
            }
            SearchClient local = getClient();
            local.aggregate(req);
          }

          void unscopedMethod(SearchClient client, AggregationRequest req) throws Exception {
            client.aggregate(req);
          }

          void shadowingMethod(SearchClient fieldClient, AggregationRequest req) throws Exception {
            this.fieldClient.aggregate(req);
            fieldClient.aggregate(req);
          }
        }
        """;
    ReadBoundaryViolations scopeFindings =
        SearchAccessBoundaryScanner.findReadBoundaryViolations(sameNamedAcrossScopes);
    assertTrue(scopeFindings.literalNullCalls().isEmpty(), () -> scopeFindings.toString());
    assertEquals(3, scopeFindings.legacySubjectlessCalls().size(), () -> scopeFindings.toString());
    assertTrue(
        scopeFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("local.aggregate")));
    assertTrue(
        scopeFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("client.aggregate")));
    assertTrue(
        scopeFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("fieldClient.aggregate")));

    // Per-file count ratchet fails when an allowlisted file increases its count by even 1
    List<String> exceedances =
        SearchAccessBoundaryScanner.findCountExceedances(
            Map.of("A.java", 2, "B.java", 1), Map.of("A.java", 1));
    assertEquals(2, exceedances.size(), () -> exceedances.toString());
    assertTrue(exceedances.stream().anyMatch(s -> s.contains("A.java (actual=2, allowed=1)")));
    assertTrue(exceedances.stream().anyMatch(s -> s.contains("B.java (actual=1, allowed=0)")));
  }

  @Test
  void customBackendDefaultsFailClosedWithServiceUnavailableForNonAdminAndNullSubjects()
      throws IOException {
    SearchClient clientStub =
        (SearchClient)
            java.lang.reflect.Proxy.newProxyInstance(
                SearchClient.class.getClassLoader(),
                new Class<?>[] {SearchClient.class},
                (proxy, method, args) -> {
                  if (method.isDefault()) {
                    return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                  }
                  if (method.getReturnType().equals(SearchResultListMapper.class)) {
                    return new SearchResultListMapper(List.of(), 0L);
                  }
                  return Response.ok("ok").build();
                });

    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(false), null);

    assertThrows(NullPointerException.class, () -> clientStub.forScope(null));
    assertThrows(
        NullPointerException.class,
        () ->
            clientStub.searchByFieldWithOptions(
                "name", "orders", "table", false, 0, 10, List.of(), null, false, null));
    assertThrows(
        NullPointerException.class,
        () ->
            clientStub.listWithDeepPagination(
                "table", "*", "{}", new String[0], null, 10, null, null));

    // Null SubjectContext variable passed directly to subject-bearing default MUST fail closed
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            clientStub.aggregate(
                new AggregationRequest().withIndex("table").withFieldName("id"),
                (SubjectContext) null));
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            clientStub.aggregate(
                "*", "table", new SearchAggregation(null, List.of()), null, (SubjectContext) null));
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            clientStub.getEntityTypeCounts(
                new SearchRequest().withQuery("*"), "table", (SubjectContext) null));
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            clientStub.buildDIChart(
                new DataInsightCustomChart(), 0L, 1L, true, (SubjectContext) null));

    ScopedSearchClient userScoped = clientStub.forScope(AccessScope.forUser(nonAdmin));
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            userScoped.searchByFieldWithOptions(
                "name", "orders", "table", false, 0, 10, List.of(), null, false));
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            userScoped.searchByTerms(
                "name", List.of("orders"), "table", false, 0, 10, List.of(), false));
    assertThrows(
        ServiceUnavailableException.class,
        () -> userScoped.listWithDeepPagination("table", "*", "{}", new String[0], null, 10, null));
    assertThrows(
        ServiceUnavailableException.class,
        () ->
            userScoped.aggregate(new AggregationRequest().withIndex("table").withFieldName("id")));
    assertThrows(
        ServiceUnavailableException.class,
        () -> userScoped.aggregate("*", "table", new SearchAggregation(null, List.of()), null));
    assertThrows(
        ServiceUnavailableException.class,
        () -> userScoped.getEntityTypeCounts(new SearchRequest().withQuery("*"), "table"));
    assertThrows(
        ServiceUnavailableException.class,
        () -> userScoped.buildDIChart(new DataInsightCustomChart(), 0L, 1L, true));

    // Explicit AccessScope.system(...) succeeds against the stub for system-allowed defaults
    ScopedSearchClient systemScoped = clientStub.forScope(AccessScope.system("unit-test"));
    assertEquals(
        200,
        systemScoped
            .aggregate(new AggregationRequest().withIndex("table").withFieldName("id"))
            .getStatus());
    assertEquals(
        0L,
        systemScoped
            .listWithDeepPagination("table", "*", "{}", new String[0], null, 10, null)
            .getTotal());
  }

  @Test
  void scopedClientEnforcesPrivateSearchFieldRefusalDiChartsAndUniformDisabledColumnGuard()
      throws IOException {
    SearchClient delegate = mock(SearchClient.class);
    SearchRepository repository = mock(SearchRepository.class);
    IndexMapping userMapping =
        IndexMapping.builder().indexName("user_search_index").alias("user").build();
    when(repository.getIndexMapping(Entity.USER)).thenReturn(userMapping);
    when(repository.getIndexOrAliasName(Entity.USER)).thenReturn("user_search_index");
    when(repository.getIndexOrAliasName("user_search_index")).thenReturn("user_search_index");
    when(repository.targetsDisabledColumnIndex(Entity.TABLE_COLUMN)).thenReturn(true);

    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(false), null);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(repository);

      // Default SearchClient.forScope constructor now shares the exact same disabled-column guard
      // as SearchRepository.forScope
      ScopedSearchClient scoped = new ScopedSearchClient(delegate, AccessScope.forUser(nonAdmin));

      assertThrows(
          SearchException.class,
          () ->
              scoped.aggregate(
                  new AggregationRequest().withIndex(Entity.USER).withFieldName("email.keyword")));
      assertThrows(
          SearchException.class,
          () -> scoped.search(new SearchRequest().withIndex(Entity.USER).withQuery("email:a@b")));
      assertThrows(
          SearchException.class,
          () -> scoped.searchByField("email", "*@example.com", Entity.USER, false, 0, 10));
      assertThrows(
          SearchException.class,
          () ->
              scoped.searchByFieldWithOptions(
                  "name", "alice", Entity.USER, false, 0, 10, List.of(), "email", false));
      assertThrows(
          SearchException.class,
          () ->
              scoped.searchByTerms(
                  "email", List.of("a@b.com"), Entity.USER, false, 0, 10, List.of(), false));
      assertThrows(
          SearchException.class,
          () -> scoped.listWithOffset("{}", 10, 0, Entity.USER, null, "email:a@b", null));
      assertThrows(
          SearchException.class,
          () ->
              scoped.listWithDeepPagination(
                  Entity.USER, "*", "{}", new String[] {"email"}, null, 10, null));
      assertThrows(
          SearchException.class,
          () ->
              scoped.aggregate(
                  "email:a@b", Entity.USER, new SearchAggregation(null, List.of()), null));

      // Live DataInsight chart targeting user index with private axis is refused before delegation
      DataInsightCustomChart privateAxisChart =
          new DataInsightCustomChart()
              .withName("user_emails")
              .withChartDetails(
                  JsonUtils.convertValue(
                      new LineChart()
                          .withSearchIndex("user_search_index")
                          .withxAxisField("email.keyword")
                          .withMetrics(List.of(new LineChartMetric().withFormula("count(k='id')"))),
                      LinkedHashMap.class));
      assertThrows(
          SearchException.class, () -> scoped.buildDIChart(privateAxisChart, 0L, 1000L, true));

      // Private field in nested aggregation tree
      SearchAggregation emailTermsAgg =
          SearchAggregation.fromTree(SearchAggregation.terms("byEmail", "email.keyword"));
      assertThrows(
          SearchException.class, () -> scoped.aggregate("*", Entity.USER, emailTermsAgg, null));
      assertThrows(
          SearchException.class, () -> scoped.genericAggregation("*", Entity.USER, emailTermsAgg));

      // Disabled column index guard works uniformly through SearchClient.forScope as well
      Response disabledSearch =
          scoped.search(new SearchRequest().withIndex(Entity.TABLE_COLUMN).withQuery("*"));
      assertEquals(200, disabledSearch.getStatus());
      assertFalse(String.valueOf(disabledSearch.getEntity()).isEmpty());

      Response disabledAgg =
          scoped.aggregate(
              new AggregationRequest().withIndex(Entity.TABLE_COLUMN).withFieldName("name"));
      assertEquals(200, disabledAgg.getStatus());

      Response disabledPreview =
          scoped.previewSearch(
              new SearchRequest().withIndex(Entity.TABLE_COLUMN).withQuery("*"),
              new SearchSettings());
      assertEquals(200, disabledPreview.getStatus());

      assertEquals(
          200, scoped.searchByField("name", "*", Entity.TABLE_COLUMN, false, 0, 10).getStatus());
      assertEquals(
          200,
          scoped
              .searchByFieldWithOptions(
                  "name", "*", Entity.TABLE_COLUMN, false, 0, 10, List.of("name"), null, false)
              .getStatus());
      assertEquals(
          200,
          scoped
              .searchByTerms(
                  "name",
                  List.of("col1"),
                  Entity.TABLE_COLUMN,
                  false,
                  0,
                  10,
                  List.of("name"),
                  false)
              .getStatus());
      assertEquals(
          200,
          scoped
              .getEntityTypeCounts(new SearchRequest().withQuery("*"), Entity.TABLE_COLUMN)
              .getStatus());
      assertTrue(
          scoped
              .searchForExport(new SearchRequest().withIndex(Entity.TABLE_COLUMN).withQuery("*"))
              .getResults()
              .isEmpty());
      assertTrue(
          scoped
              .listWithOffset(
                  "{}",
                  10,
                  0,
                  Entity.TABLE_COLUMN,
                  new SearchSortFilter(null, null, null, null),
                  "*",
                  null)
              .getResults()
              .isEmpty());
      assertTrue(
          scoped
              .listWithDeepPagination(
                  Entity.TABLE_COLUMN,
                  "*",
                  null,
                  null,
                  new SearchSortFilter(null, null, null, null),
                  10,
                  null)
              .getResults()
              .isEmpty());
      assertTrue(
          scoped
              .aggregate(
                  "*",
                  Entity.TABLE_COLUMN,
                  SearchAggregation.fromTree(SearchAggregation.terms("byName", "name.keyword")),
                  null)
              .isEmpty());
      assertTrue(
          scoped
              .genericAggregation(
                  "*",
                  Entity.TABLE_COLUMN,
                  SearchAggregation.fromTree(SearchAggregation.terms("byName", "name.keyword")))
              .getData()
              .isEmpty());
      DataInsightCustomChart disabledColumnChart =
          new DataInsightCustomChart()
              .withName("column_count")
              .withChartDetails(
                  JsonUtils.convertValue(
                      new LineChart()
                          .withSearchIndex(Entity.TABLE_COLUMN)
                          .withxAxisField("name.keyword")
                          .withMetrics(List.of(new LineChartMetric().withFormula("count(k='id')"))),
                      LinkedHashMap.class));
      assertTrue(scoped.buildDIChart(disabledColumnChart, 0L, 1000L, true).getResults().isEmpty());
      verifyNoInteractions(delegate);

      // Safe aggregation tree with top_hits passes through with email excluded without mutating
      // caller nodes
      AccessScope userScope = AccessScope.forUser(nonAdmin);
      when(delegate.aggregateScoped(eq("*"), eq(Entity.USER), any(), eq(null), eq(userScope)))
          .thenReturn(Json.createObjectBuilder().build());
      when(delegate.genericAggregation(eq("*"), eq(Entity.USER), any(), eq(nonAdmin)))
          .thenReturn(new DataQualityReport());

      SearchAggregationNode safeTree = SearchAggregation.terms("byName", "name.keyword");
      SearchAggregationNode safeTopHits =
          SearchAggregation.topHits("sample", 1, "name.keyword", "asc");
      safeTree.addChild(safeTopHits);
      SearchAggregation safeAgg = SearchAggregation.fromTree(safeTree);

      scoped.aggregate("*", Entity.USER, safeAgg, null);
      ArgumentCaptor<SearchAggregation> aggCaptor =
          ArgumentCaptor.forClass(SearchAggregation.class);
      verify(delegate)
          .aggregateScoped(eq("*"), eq(Entity.USER), aggCaptor.capture(), eq(null), eq(userScope));
      SearchAggregationNode delegatedTopHits =
          aggCaptor.getValue().getAggregationTree().getChildren().getFirst();
      assertEquals(
          "email",
          delegatedTopHits.getValue().get(PrivateSearchFields.TOP_HITS_SOURCE_EXCLUDES_PARAM));
      assertNull(safeTopHits.getValue().get(PrivateSearchFields.TOP_HITS_SOURCE_EXCLUDES_PARAM));

      scoped.genericAggregation("*", Entity.USER, safeAgg);
      ArgumentCaptor<SearchAggregation> genericCaptor =
          ArgumentCaptor.forClass(SearchAggregation.class);
      verify(delegate)
          .genericAggregation(eq("*"), eq(Entity.USER), genericCaptor.capture(), eq(nonAdmin));
      assertEquals(
          "email",
          genericCaptor
              .getValue()
              .getAggregationTree()
              .getChildren()
              .getFirst()
              .getValue()
              .get(PrivateSearchFields.TOP_HITS_SOURCE_EXCLUDES_PARAM));
    }
  }

  private static Map<String, Integer> toCountMap(Map<String, List<String>> entries) {
    Map<String, Integer> counts = new TreeMap<>();
    entries.forEach((file, list) -> counts.put(file, list.size()));
    return counts;
  }
}
