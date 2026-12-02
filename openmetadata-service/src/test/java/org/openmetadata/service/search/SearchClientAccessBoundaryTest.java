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

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import jakarta.json.Json;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.SearchAccessBoundaryRules.BytecodeViolations;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Bytecode architecture guard (ArchUnit + ASM) preventing new callers (or allowlisted classes
 * growing) from bypassing {@link SearchClient}'s {@link AccessScope} read boundary via direct ES/OS
 * client dependencies, low-level escape hatches, unchecked {@link AccessScope#system(String)}
 * calls, method references, compile-time null subjects/scopes, or legacy subjectless reads.
 */
class SearchClientAccessBoundaryTest {

  private static final Map<String, Integer> RAW_CLIENT_DEPENDENCY_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.apps.bundles.insights.DataInsightsApp", 1),
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.search.elasticsearch.ElasticSearchDataInsightsClient",
              14),
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.search.opensearch.OpenSearchDataInsightsClient",
              23),
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.DataInsightsElasticSearchProcessor",
              8),
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.processors.DataInsightsOpenSearchProcessor",
              8),
          Map.entry("org.openmetadata.service.apps.bundles.searchIndex.ElasticSearchBulkSink", 120),
          Map.entry("org.openmetadata.service.apps.bundles.searchIndex.OpenSearchBulkSink", 124),
          Map.entry("org.openmetadata.service.apps.bundles.searchIndex.OpenSearchIndexSink", 37),
          Map.entry(
              "org.openmetadata.service.apps.bundles.searchIndex.SearchIndexClusterValidator", 30),
          Map.entry("org.openmetadata.service.lineage.LineageSceneQuery", 78),
          Map.entry("org.openmetadata.service.lineage.LineageSceneRequest", 3),
          Map.entry("org.openmetadata.service.resources.databases.DatabaseSchemaResource", 1),
          Map.entry("org.openmetadata.service.resources.lineage.LineageResource", 5),
          Map.entry("org.openmetadata.service.resources.search.SearchResource", 11),
          Map.entry("org.openmetadata.service.search.OntologyChunkIndex", 75),
          Map.entry("org.openmetadata.service.search.OntologyTermBulkWrite", 49),
          Map.entry("org.openmetadata.service.search.SearchClusterMetrics", 18),
          Map.entry("org.openmetadata.service.search.SearchIndexRetryWorker", 8),
          Map.entry("org.openmetadata.service.search.fitness.SearchRestProbe", 14),
          Map.entry("org.openmetadata.service.util.OpenMetadataOperations", 11),
          Map.entry("org.openmetadata.service.workflows.searchIndex.ReindexingUtil", 12));

  private static final Map<String, Integer> ESCAPE_CALL_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.aicontext.PersonaContextRuleValidation", 1),
          Map.entry("org.openmetadata.service.apps.bundles.insights.DataInsightsApp", 2),
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.TestCaseSnapshotStore",
              5),
          Map.entry("org.openmetadata.service.jdbi3.ColumnRepository", 2),
          Map.entry("org.openmetadata.service.resources.testsupport.TestSupportSearchResource", 2),
          Map.entry("org.openmetadata.service.search.SearchRepository", 1),
          Map.entry("org.openmetadata.service.search.fitness.SearchRestProbe", 1),
          Map.entry("org.openmetadata.service.util.OpenMetadataOperations", 1));

  private static final Map<String, Integer> LEGACY_SUBJECTLESS_READ_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.aicontext.PersonaContextBuilder", 1),
          Map.entry(
              "org.openmetadata.service.governance.workflows.elements.triggers.impl.FetchEntitiesImpl",
              1),
          Map.entry("org.openmetadata.service.jdbi3.DataInsightSystemChartRepository", 1),
          Map.entry("org.openmetadata.service.jdbi3.EntityTimeSeriesRepository", 1),
          Map.entry("org.openmetadata.service.jdbi3.KpiRepository", 3),
          Map.entry("org.openmetadata.service.jdbi3.TestCaseRepository", 2),
          Map.entry("org.openmetadata.service.jdbi3.TestSuiteRepository", 3),
          Map.entry("org.openmetadata.service.search.DefaultInheritedFieldEntitySearch", 1),
          Map.entry("org.openmetadata.service.search.SearchRepository", 7));

  private static final Map<String, Integer> SYSTEM_SCOPE_CALL_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.jdbi3.DataInsightSystemChartRepository", 1),
          Map.entry("org.openmetadata.service.jdbi3.GlossaryTermRepository", 1),
          Map.entry("org.openmetadata.service.search.SearchRepository", 1),
          Map.entry("org.openmetadata.service.workflows.searchIndex.ReindexingUtil", 1));

  @Test
  void enforceBytecodeAccessBoundaryRatchetsAcrossOpenMetadataService() throws IOException {
    Path classesDir = Path.of("target/classes");
    JavaClasses classes = SearchAccessBoundaryRules.importClasses(classesDir);

    Map<String, Integer> rawDeps =
        SearchAccessBoundaryRules.countRawSearchClientDependencies(classes);
    List<String> rawDepExceedances =
        SearchAccessBoundaryRules.findCountExceedances(rawDeps, RAW_CLIENT_DEPENDENCY_LIMITS);
    assertTrue(
        rawDepExceedances.isEmpty(),
        "New or additional raw ES/OS client bytecode dependencies outside search engine packages: "
            + rawDepExceedances);

    Map<String, Integer> escapeCalls = SearchAccessBoundaryRules.countLowLevelEscapeCalls(classes);
    List<String> escapeExceedances =
        SearchAccessBoundaryRules.findCountExceedances(escapeCalls, ESCAPE_CALL_LIMITS);
    assertTrue(
        escapeExceedances.isEmpty(),
        "New or additional getHighLevelClient / getLowLevelClient / rawSearchRequest calls: "
            + escapeExceedances);

    BytecodeViolations bytecode = SearchAccessBoundaryRules.scanBytecode(classesDir);
    assertTrue(
        bytecode.nullScopeCallsByClass().isEmpty(),
        "Use SearchClient.forScope(AccessScope.system(...)) or AccessScope.forUser(...) instead of"
            + " passing null as SubjectContext/AccessScope: "
            + bytecode.nullScopeCallsByClass());
    assertTrue(
        bytecode.methodReferenceBypassesByClass().isEmpty(),
        "Avoid unscoped search read, escape, or AccessScope::system method references: "
            + bytecode.methodReferenceBypassesByClass());

    Map<String, List<String>> legacyReads =
        SearchAccessBoundaryRules.findLegacySubjectlessReads(classes);
    List<String> legacyExceedances =
        SearchAccessBoundaryRules.findCountExceedances(
            SearchAccessBoundaryRules.toCountMap(legacyReads), LEGACY_SUBJECTLESS_READ_LIMITS);
    assertTrue(
        legacyExceedances.isEmpty(),
        "New or additional legacy subjectless search/pagination/aggregation/DI reads: "
            + legacyExceedances
            + " | details="
            + legacyReads);

    Map<String, Integer> systemScopeCalls =
        SearchAccessBoundaryRules.countSystemScopeCalls(classes);
    List<String> systemScopeExceedances =
        SearchAccessBoundaryRules.findCountExceedances(systemScopeCalls, SYSTEM_SCOPE_CALL_LIMITS);
    assertTrue(
        systemScopeExceedances.isEmpty(),
        "New AccessScope.system(...) call sites require explicit review and ratchet entry: "
            + systemScopeExceedances);
  }

  @Test
  void bytecodeRulesCatchCompiledBypassesAndAllowScopedReads() throws IOException {
    JavaClasses bypassClasses = new ClassFileImporter().importClasses(SampleBypassFixture.class);
    JavaClasses scopedClasses = new ClassFileImporter().importClasses(SampleScopedFixture.class);

    Map<String, Integer> bypassEscapes =
        SearchAccessBoundaryRules.countLowLevelEscapeCalls(bypassClasses);
    assertEquals(1, bypassEscapes.get(SearchClientAccessBoundaryTest.class.getName()));
    assertTrue(SearchAccessBoundaryRules.countLowLevelEscapeCalls(scopedClasses).isEmpty());

    Map<String, Integer> bypassSystem =
        SearchAccessBoundaryRules.countSystemScopeCalls(bypassClasses);
    assertEquals(1, bypassSystem.get(SearchClientAccessBoundaryTest.class.getName()));
    assertTrue(SearchAccessBoundaryRules.countSystemScopeCalls(scopedClasses).isEmpty());

    Map<String, List<String>> bypassLegacyMap =
        SearchAccessBoundaryRules.findLegacySubjectlessReads(bypassClasses);
    List<String> bypassLegacy =
        bypassLegacyMap.getOrDefault(SearchClientAccessBoundaryTest.class.getName(), List.of());
    assertTrue(
        bypassLegacy.stream().anyMatch(s -> s.contains("SearchClient.aggregate(1 args)")),
        "Expected legacy aggregate(1) call: " + bypassLegacy);
    assertTrue(
        bypassLegacy.stream().anyMatch(s -> s.contains("SearchClient.listWithOffset(7 args)")),
        "Expected legacy listWithOffset(7) call: " + bypassLegacy);
    assertTrue(
        bypassLegacy.stream()
            .anyMatch(s -> s.contains("SearchClient.listWithDeepPagination(7 args)")),
        "Expected legacy listWithDeepPagination(7) call: " + bypassLegacy);
    assertTrue(
        bypassLegacy.stream().anyMatch(s -> s.contains("SearchClient.buildDIChart(4 args)")),
        "Expected legacy buildDIChart(4) call: " + bypassLegacy);
    assertTrue(
        SearchAccessBoundaryRules.findLegacySubjectlessReads(scopedClasses).isEmpty(),
        "ScopedSearchClient and EntityRepository.listWithOffset must not be flagged");

    BytecodeViolations bypassBytecode =
        SearchAccessBoundaryRules.scanBytecode(classBytes(SampleBypassFixture.class));
    List<String> methodRefs =
        bypassBytecode
            .methodReferenceBypassesByClass()
            .getOrDefault(SearchClientAccessBoundaryTest.class.getName(), List.of());
    assertTrue(
        methodRefs.stream().anyMatch(s -> s.contains("AggregationManagementClient::aggregate")),
        "Expected method reference AggregationManagementClient::aggregate to be caught in"
            + " bytecode: "
            + methodRefs);
    List<String> nullEntries =
        bypassBytecode
            .nullScopeCallsByClass()
            .getOrDefault(SearchClientAccessBoundaryTest.class.getName(), List.of());
    assertTrue(
        nullEntries.stream().anyMatch(s -> s.contains("SearchClient.previewSearch")),
        "Expected literal null in previewSearch: " + nullEntries);
    assertTrue(
        nullEntries.stream().anyMatch(s -> s.contains("SearchClient.search")),
        "Expected null local variable in search: " + nullEntries);
    assertTrue(
        nullEntries.stream().anyMatch(s -> s.contains("SearchClient.forScope")),
        "Expected null AccessScope in forScope: " + nullEntries);

    BytecodeViolations scopedBytecode =
        SearchAccessBoundaryRules.scanBytecode(classBytes(SampleScopedFixture.class));
    assertTrue(
        scopedBytecode.nullScopeCallsByClass().isEmpty(),
        "Branch-assigned subject and EntityRepository.listWithOffset(..., null) must not be"
            + " flagged: "
            + scopedBytecode.nullScopeCallsByClass());
    assertTrue(
        scopedBytecode.methodReferenceBypassesByClass().isEmpty(),
        "Scoped fixture must have zero method-ref bypasses: "
            + scopedBytecode.methodReferenceBypassesByClass());

    assertEquals(
        List.of("com.example.A (actual=3, allowed=2)", "com.example.New (actual=1, allowed=0)"),
        SearchAccessBoundaryRules.findCountExceedances(
            Map.of("com.example.A", 3, "com.example.B", 1, "com.example.New", 1),
            Map.of("com.example.A", 2, "com.example.B", 1)));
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

  private static byte[] classBytes(Class<?> clazz) throws IOException {
    String resource = "/" + clazz.getName().replace('.', '/') + ".class";
    try (InputStream in = clazz.getResourceAsStream(resource)) {
      return in.readAllBytes();
    }
  }

  @FunctionalInterface
  private interface ThrowingAggFn {
    Response apply(AggregationRequest request) throws IOException;
  }

  @SuppressWarnings("unused")
  private static final class SampleBypassFixture {
    void triggerBypasses(
        SearchClient client,
        AggregationRequest aggReq,
        DataInsightCustomChart chart,
        SearchRequest searchReq,
        SearchSettings settings,
        SearchSortFilter sort)
        throws IOException {
      client.getHighLevelClient();
      AccessScope.system("unchecked-fixture");
      client.aggregate(aggReq);
      client.listWithOffset("{}", 10, 0, "table", sort, "*", null);
      client.listWithDeepPagination("table", "*", "{}", new String[0], sort, 10, null);
      client.buildDIChart(chart, 0L, 1L, true);
      ThrowingAggFn methodRef = client::aggregate;
      methodRef.apply(aggReq);
      client.previewSearch(searchReq, null, settings);
      SubjectContext nullSubject = null;
      client.search(searchReq, nullSubject);
      client.forScope(null);
    }
  }

  @SuppressWarnings("unused")
  private static final class SampleScopedFixture {
    void validScopedCalls(
        SearchClient client,
        ScopedSearchClient scoped,
        EntityRepository<?> entityRepository,
        AggregationRequest aggReq,
        DataInsightCustomChart chart,
        SearchRequest searchReq,
        SearchSortFilter sort,
        SubjectContext subject,
        boolean hasUser)
        throws IOException {
      scoped.search(searchReq);
      scoped.aggregate(aggReq);
      scoped.listWithOffset("{}", 10, 0, "table", sort, "*", null);
      scoped.listWithDeepPagination("table", "*", "{}", new String[0], sort, 10, null);
      scoped.buildDIChart(chart, 0L, 1L, true);
      entityRepository.listWithOffset(null, null, null, 10, null, true, null, null);
      SubjectContext resolved = null;
      if (hasUser) {
        resolved = subject;
      }
      client.search(searchReq, resolved);
    }
  }
}
