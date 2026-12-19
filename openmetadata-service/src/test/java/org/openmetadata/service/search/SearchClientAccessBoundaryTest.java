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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.SearchAccessBoundaryRules.BytecodeViolations;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Bytecode architecture guard (ArchUnit + ASM) preventing new callers (or allowlisted classes
 * growing) from bypassing {@link SearchClient}'s {@link AccessScope} read boundary via direct ES/OS
 * client dependencies, low-level escape hatches, unchecked {@link AccessScope#system}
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
          // +10 each: bulk item errors are classified by type and reason to spot cluster write
          // blocks
          // (ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes).
          Map.entry("org.openmetadata.service.apps.bundles.searchIndex.ElasticSearchBulkSink", 130),
          Map.entry("org.openmetadata.service.apps.bundles.searchIndex.OpenSearchBulkSink", 134),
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
          Map.entry("org.openmetadata.service.search.SearchUtils", 10),
          Map.entry("org.openmetadata.service.search.SearchIndexRetryWorker", 8),
          Map.entry("org.openmetadata.service.search.SearchDocumentRebuilder", 4),
          Map.entry("org.openmetadata.service.search.fitness.SearchRestProbe", 15),
          Map.entry("org.openmetadata.service.util.OpenMetadataOperations", 11),
          Map.entry("org.openmetadata.service.workflows.searchIndex.ReindexingUtil", 12));

  private static final Map<String, Integer> ESCAPE_CALL_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.aicontext.PersonaContextRuleValidation", 1),
          Map.entry("org.openmetadata.service.apps.bundles.insights.DataInsightsApp", 2),
          // Reads document ids and mappings of the indexes a reindex writes, and deletes orphans.
          Map.entry("org.openmetadata.service.apps.bundles.searchIndex.RawIndexOperations", 1),
          // Manages the Data Insights system streams' backing indexes (no per-user data); ADR:
          // 2026-12-16-data-insights-streams-roll-over-and-drop-expired-backing-indexes.
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.search.DataAssetsStreamLifecycle", 2),
          Map.entry(
              "org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.TestCaseSnapshotStore",
              5),
          Map.entry("org.openmetadata.service.jdbi3.ColumnRepository", 2),
          Map.entry("org.openmetadata.service.resources.testsupport.TestSupportSearchResource", 2),
          // getHighLevelClient, and the refresh awaitQueuedWritesSearchable runs (no read).
          Map.entry("org.openmetadata.service.search.SearchRepository", 2),
          // Reads the read times of a page of documents by id, to find the stale ones.
          Map.entry("org.openmetadata.service.search.ChangedDocumentsRepair", 1),
          // Scrolls the ids of documents a failed by-query matched, to rebuild them.
          // Reads the aliases of OpenMetadata's own indexes, to find the missing ones.
          Map.entry("org.openmetadata.service.search.SearchIndexCheck", 1),
          Map.entry("org.openmetadata.service.search.SearchScopeRepair", 1),
          Map.entry("org.openmetadata.service.search.fitness.SearchRestProbe", 1),
          Map.entry("org.openmetadata.service.util.OpenMetadataOperations", 1));

  private static final Map<String, Integer> LEGACY_SUBJECTLESS_READ_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.aicontext.PersonaContextBuilder", 1),
          Map.entry(
              "org.openmetadata.service.governance.workflows.elements.triggers.impl.FetchEntitiesImpl",
              1),
          Map.entry("org.openmetadata.service.jdbi3.EntityTimeSeriesRepository", 1),
          Map.entry("org.openmetadata.service.jdbi3.TestCaseRepository", 2),
          Map.entry("org.openmetadata.service.jdbi3.TestSuiteRepository", 3),
          Map.entry("org.openmetadata.service.search.DefaultInheritedFieldEntitySearch", 1),
          Map.entry("org.openmetadata.service.search.SearchRepository", 7));

  private static final Map<String, Integer> SYSTEM_SCOPE_CALL_LIMITS =
      Map.ofEntries(
          Map.entry("org.openmetadata.service.jdbi3.DataInsightSystemChartRepository", 3),
          Map.entry("org.openmetadata.service.jdbi3.KpiRepository", 3),
          Map.entry("org.openmetadata.service.jdbi3.GlossaryTermRepository", 1),
          Map.entry("org.openmetadata.service.rdf.RdfRepository", 3),
          Map.entry("org.openmetadata.service.rdf.RdfSparqlService", 2),
          Map.entry("org.openmetadata.service.rdf.storage.JenaFusekiStorage", 1),
          Map.entry("org.openmetadata.service.search.DefaultInheritedFieldEntitySearch", 1),
          Map.entry("org.openmetadata.service.search.SearchRepository", 8),
          Map.entry("org.openmetadata.service.workflows.searchIndex.ReindexingUtil", 1));

  @Test
  void enforceBytecodeAccessBoundaryRatchetsAcrossOpenMetadataService() throws IOException {
    Path classesDir = Path.of("target/classes");
    JavaClasses classes = SearchAccessBoundaryRules.importClasses(classesDir);

    List<String> decisionExceedances =
        SearchAccessBoundaryRules.findCountExceedances(
            SearchAccessBoundaryRules.countRestrictedSearchDecisionAccesses(classes),
            Map.of(
                SearchAccessDecision.class.getName() + ".capture() -> NOT_ENFORCED",
                1,
                // javac collects the enum constants here for values().
                SearchAccessDecision.class.getName() + ".$values() -> NOT_ENFORCED",
                1,
                "org.openmetadata.service.search.vector.VectorSearchParameters.skipsSearchPolicy()"
                    + " -> NOT_ENFORCED",
                1));
    assertTrue(
        decisionExceedances.isEmpty(),
        "Only the allowlisted Search decision accesses are permitted: " + decisionExceedances);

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
        "Use AccessScope.system(reason) or AccessScope.forUser(...) instead of"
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

    String fixture = SampleBypassFixture.class.getName();
    assertEquals(
        Map.of(
            fixture + ".hardcodedSearchDecision() -> NOT_ENFORCED", 1,
            fixture + ".searchDecisionByName(java.lang.String) -> valueOf", 1,
            fixture + ".availableSearchDecisions() -> values", 1,
            fixture + ".searchDecisionLookup() -> valueOf", 1,
            fixture + ".searchDecisionEnumerator() -> values", 1),
        SearchAccessBoundaryRules.countRestrictedSearchDecisionAccesses(bypassClasses));
    assertTrue(
        SearchAccessBoundaryRules.countRestrictedSearchDecisionAccesses(scopedClasses).isEmpty());

    Map<String, Integer> bypassEscapes =
        SearchAccessBoundaryRules.countLowLevelEscapeCalls(bypassClasses);
    assertEquals(1, bypassEscapes.get(SearchClientAccessBoundaryTest.class.getName()));
    assertTrue(SearchAccessBoundaryRules.countLowLevelEscapeCalls(scopedClasses).isEmpty());

    Map<String, Integer> bypassSystem =
        SearchAccessBoundaryRules.countSystemScopeCalls(bypassClasses);
    assertEquals(2, bypassSystem.get(SearchClientAccessBoundaryTest.class.getName()));
    assertTrue(SearchAccessBoundaryRules.countSystemScopeCalls(scopedClasses).isEmpty());

    assertTrue(
        SearchAccessBoundaryRules.findLegacySubjectlessReads(scopedClasses).isEmpty(),
        "SearchGateway and EntityRepository.listWithOffset must not be flagged");

    BytecodeViolations bypassBytecode =
        SearchAccessBoundaryRules.scanBytecode(classBytes(SampleBypassFixture.class));
    List<String> methodRefs =
        bypassBytecode
            .methodReferenceBypassesByClass()
            .getOrDefault(SearchClientAccessBoundaryTest.class.getName(), List.of());
    assertTrue(
        methodRefs.stream().anyMatch(s -> s.contains("AccessScope::system")),
        "Expected method reference AccessScope::system to be caught in"
            + " bytecode: "
            + methodRefs);
    assertTrue(
        methodRefs.stream().anyMatch(s -> s.contains("AccessScope$System::<init>")),
        methodRefs.toString());
    assertTrue(
        methodRefs.stream().anyMatch(s -> s.contains("ElasticSearchClient::getLowLevelClient")),
        methodRefs.toString());
    List<String> nullEntries =
        bypassBytecode
            .nullScopeCallsByClass()
            .getOrDefault(SearchClientAccessBoundaryTest.class.getName(), List.of());
    assertTrue(
        nullEntries.stream().anyMatch(s -> s.contains("SearchClient.searchWithDirectQuery")),
        "Expected literal null in searchWithDirectQuery: " + nullEntries);
    assertTrue(
        nullEntries.stream().anyMatch(s -> s.contains("SearchClient.searchWithNLQ")),
        "Expected null local variable in searchWithNLQ: " + nullEntries);

    assertTrue(
        nullEntries.stream()
            .anyMatch(
                s ->
                    s.startsWith("nullAcrossBranch:")
                        && s.contains("OpenSearchClient.searchWithNLQ")),
        nullEntries.toString());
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
  void eachProtectedBackendReadRequiresAnExplicitScope() {
    var protectedReads =
        java.util.Set.of(
            "searchWithNLQ",
            "searchWithDirectQuery",
            "searchDataQualityLineage",
            "listPageHierarchy",
            "listPageHierarchyForActivePage");
    var gatewayOnlyReads =
        java.util.Set.of(
            "search",
            "searchForExport",
            "previewSearch",
            "listWithOffset",
            "listWithDeepPagination",
            "searchByField",
            "searchByFieldWithOptions",
            "searchByTerms",
            "searchBySourceUrl",
            "aggregate",
            "genericAggregation",
            "getEntityTypeCounts",
            "buildDIChart");
    for (String name : gatewayOnlyReads) {
      assertTrue(
          java.util.Arrays.stream(SearchClient.class.getMethods())
              .noneMatch(method -> method.getName().equals(name)),
          name + " must be a ReadOperation run through SearchGateway, not a SearchClient method");
    }
    for (String name : protectedReads) {
      var methods =
          java.util.Arrays.stream(SearchClient.class.getMethods())
              .filter(method -> method.getName().equals(name))
              .toList();
      assertFalse(methods.isEmpty(), name);
      for (var method : methods) {
        assertTrue(
            List.of(method.getParameterTypes()).contains(AccessScope.class), method.toString());
        assertFalse(method.isDefault(), method.toString());
      }
    }
  }

  @Test
  void onlyTheGatewayExecutesTheEngineAndOnlyClientsBuildIt() {
    JavaClasses classes = SearchAccessBoundaryRules.importClasses(Path.of("target/classes"));

    assertEquals(
        List.of(),
        SearchAccessBoundaryRules.findEngineExecutionsOutsideGateway(classes),
        "Only SearchGateway may call SearchEngine.execute; it alone builds the read policy");
    assertEquals(
        List.of(),
        SearchAccessBoundaryRules.findEngineConstructionsOutsideClients(classes),
        "A SearchEngine is built only by the search client that owns it");
  }

  private static byte[] classBytes(Class<?> clazz) throws IOException {
    String resource = "/" + clazz.getName().replace('.', '/') + ".class";
    try (InputStream in = clazz.getResourceAsStream(resource)) {
      return in.readAllBytes();
    }
  }

  @SuppressWarnings("unused")
  private static final class SampleBypassFixture {
    SearchAccessDecision hardcodedSearchDecision() {
      return SearchAccessDecision.NOT_ENFORCED;
    }

    SearchAccessDecision searchDecisionByName(String name) {
      return SearchAccessDecision.valueOf(name);
    }

    SearchAccessDecision[] availableSearchDecisions() {
      return SearchAccessDecision.values();
    }

    Function<String, SearchAccessDecision> searchDecisionLookup() {
      return SearchAccessDecision::valueOf;
    }

    Supplier<SearchAccessDecision[]> searchDecisionEnumerator() {
      return SearchAccessDecision::values;
    }

    void nullAcrossBranch(OpenSearchClient client, SearchRequest request, boolean debug)
        throws IOException {
      AccessScope scope = null;
      if (debug) {
        request.getQuery();
      }
      client.searchWithNLQ(request, scope);
    }

    void concreteOwnerAndConstruction(ElasticSearchClient client, Object repository) {
      Supplier<Object> transport = client::getLowLevelClient;
      Function<SystemReason, AccessScope> constructor = AccessScope.System::new;
      new AccessScope.System(SystemReason.UNIT_TEST);
    }

    void triggerBypasses(
        SearchClient client,
        AggregationRequest aggReq,
        DataInsightCustomChart chart,
        SearchRequest searchReq,
        SearchSettings settings,
        SearchSortFilter sort)
        throws IOException {
      client.getHighLevelClient();
      AccessScope.system(SystemReason.UNIT_TEST);
      Function<SystemReason, AccessScope> system = AccessScope::system;
      system.apply(SystemReason.UNIT_TEST);
      client.searchWithDirectQuery(searchReq, null);
      AccessScope nullScope = null;
      client.searchWithNLQ(searchReq, nullScope);
    }
  }

  @SuppressWarnings("unused")
  private static final class SampleScopedFixture {
    SearchAccessDecision capturedSearchDecision() {
      return SearchAccessDecision.capture();
    }

    void validScopedCalls(
        SearchClient client,
        SearchGateway gateway,
        EntityRepository<?> entityRepository,
        AggregationRequest aggReq,
        DataInsightCustomChart chart,
        SearchRequest searchReq,
        SearchSortFilter sort,
        SubjectContext subject,
        boolean hasUser)
        throws IOException {
      gateway.search(searchReq, AccessScope.forUser(subject));
      entityRepository.listWithOffset(null, null, null, 10, null, true, null, null);
      AccessScope scope = null;
      if (hasUser) {
        scope = AccessScope.forUser(subject);
      }
      client.searchWithNLQ(searchReq, scope);
    }
  }
}
