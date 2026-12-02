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
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Ratchet guard preventing new callers from bypassing {@link SearchClient}'s {@link AccessScope}
 * read boundary via direct ES/OS client imports, low-level escape hatches, or literal-null /
 * legacy subjectless reads, and verifying fail-closed defaults and private-field / disabled-index
 * guards.
 */
class SearchClientAccessBoundaryTest {

  private static final Pattern RAW_CLIENT_IMPORT =
      Pattern.compile("^import\\s+(es\\.co\\.elastic\\.clients|os\\.org\\.opensearch\\.client)\\.");

  private static final Pattern ESCAPE_CALL =
      Pattern.compile("\\.(getHighLevelClient|getLowLevelClient|rawSearchRequest)\\(");

  private static final Pattern SCOPED_CLIENT_DECLARATION =
      Pattern.compile("\\bScopedSearchClient\\s+([A-Za-z_]\\w*)(?!\\s*\\()");

  private static final Pattern UNSCOPED_CLIENT_DECLARATION =
      Pattern.compile("\\bSearchClient\\s+([A-Za-z_]\\w*)(?!\\s*\\()");

  private static final Pattern SCOPED_VAR_DECLARATION =
      Pattern.compile(
          "\\bvar\\s+([A-Za-z_]\\w*)\\s*=\\s*[^;]*(?:\\.forScope\\(|new\\s+ScopedSearchClient\\()");

  private static final Pattern ANY_VAR_DECLARATION =
      Pattern.compile("\\bvar\\s+([A-Za-z_]\\w*)\\s*=");

  private static final Pattern READ_METHOD_CALL =
      Pattern.compile(
          "\\.\\s*(search|searchForExport|previewSearch|searchBySourceUrl|searchByField"
              + "|searchByFieldWithOptions|searchByTerms|aggregate|genericAggregation"
              + "|getEntityTypeCounts|buildDIChart)\\s*\\(");

  private static final Pattern LITERAL_NULL_ARG =
      Pattern.compile("^(?:\\(\\s*[A-Za-z0-9_.<>?]+\\s*\\)\\s*)*null$");

  private static final Set<String> RAW_CLIENT_IMPORT_ALLOWLIST =
      Set.of(
          "org/openmetadata/service/apps/bundles/insights/DataInsightsApp.java",
          "org/openmetadata/service/apps/bundles/insights/search/elasticsearch/ElasticSearchDataInsightsClient.java",
          "org/openmetadata/service/apps/bundles/insights/search/opensearch/OpenSearchDataInsightsClient.java",
          "org/openmetadata/service/apps/bundles/insights/workflows/dataAssets/processors/DataInsightsElasticSearchProcessor.java",
          "org/openmetadata/service/apps/bundles/insights/workflows/dataAssets/processors/DataInsightsOpenSearchProcessor.java",
          "org/openmetadata/service/apps/bundles/searchIndex/ElasticSearchBulkSink.java",
          "org/openmetadata/service/apps/bundles/searchIndex/OpenSearchBulkSink.java",
          "org/openmetadata/service/apps/bundles/searchIndex/OpenSearchIndexSink.java",
          "org/openmetadata/service/lineage/LineageSceneQuery.java",
          "org/openmetadata/service/lineage/LineageSceneRequest.java",
          "org/openmetadata/service/resources/databases/DatabaseSchemaResource.java",
          "org/openmetadata/service/resources/lineage/LineageResource.java",
          "org/openmetadata/service/resources/search/SearchResource.java",
          "org/openmetadata/service/search/OntologyChunkIndex.java",
          "org/openmetadata/service/search/OntologyTermBulkWrite.java",
          "org/openmetadata/service/search/SearchIndexRetryWorker.java",
          "org/openmetadata/service/workflows/searchIndex/ReindexingUtil.java");

  private static final Set<String> ESCAPE_CALL_ALLOWLIST =
      Set.of(
          "org/openmetadata/service/aicontext/PersonaContextRuleValidation.java",
          "org/openmetadata/service/apps/bundles/insights/DataInsightsApp.java",
          "org/openmetadata/service/apps/bundles/insights/workflows/dataAssets/TestCaseSnapshotStore.java",
          "org/openmetadata/service/jdbi3/ColumnRepository.java",
          "org/openmetadata/service/resources/testsupport/TestSupportSearchResource.java",
          "org/openmetadata/service/search/SearchRepository.java",
          "org/openmetadata/service/search/fitness/SearchRestProbe.java",
          "org/openmetadata/service/util/OpenMetadataOperations.java");

  private static final Set<String> LEGACY_SUBJECTLESS_READ_ALLOWLIST =
      Set.of(
          "org/openmetadata/service/jdbi3/DataInsightSystemChartRepository.java",
          "org/openmetadata/service/jdbi3/KpiRepository.java",
          "org/openmetadata/service/jdbi3/TestCaseRepository.java",
          "org/openmetadata/service/jdbi3/TestSuiteRepository.java",
          "org/openmetadata/service/search/DefaultInheritedFieldEntitySearch.java",
          "org/openmetadata/service/search/SearchRepository.java");

  record ReadBoundaryViolations(
      List<String> literalNullCalls, List<String> legacySubjectlessCalls) {}

  @Test
  void noNewFilesMayImportRawSearchClientsOutsideSearchEnginePackages() throws IOException {
    Path javaRoot = Path.of("src/main/java");
    Set<String> violations = new TreeSet<>();
    try (Stream<Path> paths = Files.walk(javaRoot)) {
      for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
        String rel = javaRoot.relativize(file).toString().replace('\\', '/');
        if (rel.startsWith("org/openmetadata/service/search/elasticsearch/")
            || rel.startsWith("org/openmetadata/service/search/opensearch/")
            || rel.startsWith("org/openmetadata/service/search/vector/")
            || rel.equals("org/openmetadata/service/search/SearchClient.java")) {
          continue;
        }
        boolean hasRawImport =
            Files.readAllLines(file).stream()
                .anyMatch(line -> RAW_CLIENT_IMPORT.matcher(line).find());
        if (hasRawImport && !RAW_CLIENT_IMPORT_ALLOWLIST.contains(rel)) {
          violations.add(rel);
        }
      }
    }
    assertTrue(
        violations.isEmpty(),
        "New files must route ES/OS reads through SearchClient with AccessScope instead of"
            + " importing raw ES/OS clients directly: "
            + violations);
  }

  @Test
  void noNewFilesMayCallLowLevelSearchClientEscapeHatches() throws IOException {
    Path javaRoot = Path.of("src/main/java");
    Set<String> violations = new TreeSet<>();
    try (Stream<Path> paths = Files.walk(javaRoot)) {
      for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
        String rel = javaRoot.relativize(file).toString().replace('\\', '/');
        if (rel.startsWith("org/openmetadata/service/search/elasticsearch/")
            || rel.startsWith("org/openmetadata/service/search/opensearch/")) {
          continue;
        }
        String content = Files.readString(file);
        if (ESCAPE_CALL.matcher(content).find() && !ESCAPE_CALL_ALLOWLIST.contains(rel)) {
          violations.add(rel);
        }
      }
    }
    assertTrue(
        violations.isEmpty(),
        "New files must not bypass SearchClient RBAC via getHighLevelClient / getLowLevelClient /"
            + " rawSearchRequest: "
            + violations);
  }

  @Test
  void noNewFilesMayPassLiteralNullOrCallLegacySubjectlessSearchReads() throws IOException {
    Path javaRoot = Path.of("src/main/java");
    Set<String> nullViolations = new TreeSet<>();
    Set<String> subjectlessViolations = new TreeSet<>();
    try (Stream<Path> paths = Files.walk(javaRoot)) {
      for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
        String rel = javaRoot.relativize(file).toString().replace('\\', '/');
        if (rel.startsWith("org/openmetadata/service/search/elasticsearch/")
            || rel.startsWith("org/openmetadata/service/search/opensearch/")) {
          continue;
        }
        ReadBoundaryViolations findings = findReadBoundaryViolations(Files.readString(file));
        for (String call : findings.literalNullCalls()) {
          nullViolations.add(rel + " -> " + call);
        }
        if (!LEGACY_SUBJECTLESS_READ_ALLOWLIST.contains(rel)) {
          for (String call : findings.legacySubjectlessCalls()) {
            subjectlessViolations.add(rel + " -> " + call);
          }
        }
      }
    }
    assertTrue(
        nullViolations.isEmpty(),
        "Use SearchClient.forScope(AccessScope.system(...)) or AccessScope.forUser(...) instead of"
            + " passing literal null as SubjectContext/AccessScope: "
            + nullViolations);
    assertTrue(
        subjectlessViolations.isEmpty(),
        "Use SearchClient.forScope(AccessScope) or a subject/scope-bearing overload instead of"
            + " legacy subjectless search/aggregation/DI reads: "
            + subjectlessViolations);
  }

  @Test
  void readBoundaryScannerDetectsLegacyOverloadsLiteralNullAndMixedScopedFiles() {
    String legacyReads =
        """
        class NewCaller {
          void run(SearchClient client, AggregationRequest req, DataInsightCustomChart chart,
              SearchRequest searchReq, SearchSettings settings) throws Exception {
            client.aggregate(req);
            client.buildDIChart(chart, 0L, 1L, true);
            client.buildDIChart(chart, 0L, 1L);
            client.previewSearch(searchReq, null, settings);
            client.previewSearch(searchReq, (SubjectContext) null, settings);
            client.getEntityTypeCounts(searchReq, "table");
            client.genericAggregation("*", "table", agg);
          }
        }
        """;
    ReadBoundaryViolations legacyFindings = findReadBoundaryViolations(legacyReads);
    assertEquals(2, legacyFindings.literalNullCalls().size(), () -> legacyFindings.toString());
    assertTrue(
        legacyFindings.literalNullCalls().stream().allMatch(s -> s.contains("previewSearch")));
    assertEquals(
        5, legacyFindings.legacySubjectlessCalls().size(), () -> legacyFindings.toString());
    assertTrue(
        legacyFindings.legacySubjectlessCalls().stream().anyMatch(s -> s.contains("aggregate(1")));
    assertTrue(
        legacyFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("buildDIChart(4")));
    assertTrue(
        legacyFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("buildDIChart(3")));

    String mixedScopedAndLegacyFile =
        """
        import org.openmetadata.service.security.listaccess.AccessScope;
        class MixedCaller {
          void run(SearchClient client, AccessScope scope) throws Exception {
            client.forScope(scope).searchByTerms("name", List.of("a"), "table", false, 0, 10, List.of(), false);
            ScopedSearchClient scoped = client.forScope(scope);
            scoped.searchByFieldWithOptions("name", "a", "table", false, 0, 10, List.of(), null, false);
            scoped.aggregate(req);
            scoped.buildDIChart(chart, 0L, 1L, true);
            var varScoped = client.forScope(scope);
            varScoped.searchByTerms("name", List.of("a"), "table", false, 0, 10, List.of(), false);
            // Unscoped legacy calls in the same file MUST still be flagged:
            client.searchByTerms("name", List.of("a"), "table", false, 0, 10, List.of(), false);
            client.searchByFieldWithOptions("name", "a", "table", false, 0, 10, List.of(), null, false);
            client.searchByTerms("name", List.of("a"), "table", false, 0, 10, List.of(), false, null);
          }
        }
        """;
    ReadBoundaryViolations mixedFindings = findReadBoundaryViolations(mixedScopedAndLegacyFile);
    assertEquals(1, mixedFindings.literalNullCalls().size(), () -> mixedFindings.toString());
    assertTrue(mixedFindings.literalNullCalls().getFirst().contains("searchByTerms(9"));
    assertEquals(2, mixedFindings.legacySubjectlessCalls().size(), () -> mixedFindings.toString());
    assertTrue(
        mixedFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("searchByTerms(8")));
    assertTrue(
        mixedFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("searchByFieldWithOptions(9")));

    String cleanAndCommentedFile =
        """
        class CleanCaller {
          void run(SearchClient client, AccessScope scope, SubjectContext subject,
              SearchRequest req, SearchSettings settings) throws Exception {
            // client.aggregate(req);
            /* client.previewSearch(req, null, settings); */
            String doc = "client.buildDIChart(chart, 0L, 1L, true)";
            client.forScope(scope).aggregate(req);
            client.forScope(scope).buildDIChart(chart, 0L, 1L, true);
            client.forScope(scope).previewSearch(req, settings);
            client.previewSearch(req, subject, settings);
            client.searchByTerms("name", List.of("a"), "table", false, 0, 10, List.of(), false, scope);
            this.aggregate();
          }
        }
        """;
    ReadBoundaryViolations cleanFindings = findReadBoundaryViolations(cleanAndCommentedFile);
    assertTrue(cleanFindings.literalNullCalls().isEmpty(), () -> cleanFindings.toString());
    assertTrue(cleanFindings.legacySubjectlessCalls().isEmpty(), () -> cleanFindings.toString());

    // Same-named ScopedSearchClient in one method must not exempt an unscoped SearchClient in
    // another method or block, nor a shadowing parameter over a ScopedSearchClient field.
    String sameNamedAcrossScopes =
        """
        class SameNameAcrossMethods {
          private final ScopedSearchClient fieldClient;

          void scopedMethod(ScopedSearchClient client, AggregationRequest req) throws Exception {
            client.aggregate(req);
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
    ReadBoundaryViolations scopeFindings = findReadBoundaryViolations(sameNamedAcrossScopes);
    assertTrue(scopeFindings.literalNullCalls().isEmpty(), () -> scopeFindings.toString());
    assertEquals(
        3,
        scopeFindings.legacySubjectlessCalls().size(),
        () ->
            "Expected unscoped local, method param, and shadowed param to be flagged: "
                + scopeFindings);
    assertTrue(
        scopeFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("local.aggregate")));
    assertTrue(
        scopeFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("client.aggregate")));
    assertTrue(
        scopeFindings.legacySubjectlessCalls().stream()
            .anyMatch(s -> s.contains("fieldClient.aggregate")));
  }

  @Test
  void customBackendDefaultsFailClosedAcrossAllScopedReadPathsForNonAdminUsers()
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

    ScopedSearchClient userScoped = clientStub.forScope(AccessScope.forUser(nonAdmin));
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            userScoped.searchByFieldWithOptions(
                "name", "orders", "table", false, 0, 10, List.of(), null, false));
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            userScoped.searchByTerms(
                "name", List.of("orders"), "table", false, 0, 10, List.of(), false));
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            userScoped.aggregate(new AggregationRequest().withIndex("table").withFieldName("id")));
    assertThrows(
        UnsupportedOperationException.class,
        () -> userScoped.aggregate("*", "table", new SearchAggregation(null, List.of()), null));
    assertThrows(
        UnsupportedOperationException.class,
        () -> userScoped.getEntityTypeCounts(new SearchRequest().withQuery("*"), "table"));
    assertThrows(
        UnsupportedOperationException.class,
        () -> userScoped.buildDIChart(new DataInsightCustomChart(), 0L, 1L, true));

    // System scope and admin scope succeed against the stub
    ScopedSearchClient systemScoped = clientStub.forScope(AccessScope.system("unit-test"));
    assertEquals(
        200,
        systemScoped
            .searchByTerms("name", List.of("orders"), "table", false, 0, 10, List.of(), false)
            .getStatus());
    assertEquals(
        200,
        systemScoped
            .aggregate(new AggregationRequest().withIndex("table").withFieldName("id"))
            .getStatus());
  }

  @Test
  void scopedClientEnforcesPrivateSearchFieldRefusalAndDisabledColumnIndexGuard()
      throws IOException {
    SearchClient delegate = mock(SearchClient.class);
    SearchRepository repository = mock(SearchRepository.class);
    IndexMapping userMapping =
        IndexMapping.builder().indexName("user_search_index").alias("user").build();
    when(repository.getIndexMapping(Entity.USER)).thenReturn(userMapping);
    when(repository.getIndexOrAliasName(Entity.USER)).thenReturn("user_search_index");
    when(repository.getIndexOrAliasName("user_search_index")).thenReturn("user_search_index");

    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(false), null);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(repository);

      ScopedSearchClient scoped =
          new ScopedSearchClient(
              delegate,
              AccessScope.forUser(nonAdmin),
              index -> Entity.TABLE_COLUMN.equals(index),
              () -> Response.ok("{\"hits\":{\"hits\":[]}}").build());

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
          () ->
              scoped.aggregate(
                  "email:a@b", Entity.USER, new SearchAggregation(null, List.of()), null));

      // Private field appearing ONLY in the aggregation tree (query "*" and filter null)
      SearchAggregation emailTermsAgg =
          SearchAggregation.fromTree(SearchAggregation.terms("byEmail", "email.keyword"));
      assertThrows(
          SearchException.class, () -> scoped.aggregate("*", Entity.USER, emailTermsAgg, null));
      assertThrows(
          SearchException.class, () -> scoped.genericAggregation("*", Entity.USER, emailTermsAgg));

      // Private field nested inside a child filter aggregation
      SearchAggregationNode parentTerms = SearchAggregation.terms("byName", "name.keyword");
      parentTerms.addChild(
          SearchAggregation.filter(
              "onlyEmail", "{\"term\":{\"email.keyword\":\"alice@example.com\"}}"));
      SearchAggregation nestedFilterAgg = SearchAggregation.fromTree(parentTerms);
      assertThrows(
          SearchException.class, () -> scoped.aggregate("*", Entity.USER, nestedFilterAgg, null));
      assertThrows(
          SearchException.class,
          () -> scoped.genericAggregation("*", Entity.USER, nestedFilterAgg));

      // Private field in nested top_hits sort_field or source_fields
      SearchAggregationNode topHitsPrivateSort = SearchAggregation.terms("byName", "name.keyword");
      topHitsPrivateSort.addChild(SearchAggregation.topHits("sample", 1, "email.keyword", "asc"));
      assertThrows(
          SearchException.class,
          () ->
              scoped.aggregate(
                  "*", Entity.USER, SearchAggregation.fromTree(topHitsPrivateSort), null));

      SearchAggregationNode topHitsPrivateSource =
          SearchAggregation.terms("byName", "name.keyword");
      topHitsPrivateSource.addChild(
          SearchAggregation.topHits("sample", 1, "name.keyword", "asc", List.of("name", "email")));
      assertThrows(
          SearchException.class,
          () ->
              scoped.genericAggregation(
                  "*", Entity.USER, SearchAggregation.fromTree(topHitsPrivateSource)));

      Response disabledSearch =
          scoped.search(new SearchRequest().withIndex(Entity.TABLE_COLUMN).withQuery("*"));
      assertEquals(200, disabledSearch.getStatus());
      assertEquals("{\"hits\":{\"hits\":[]}}", disabledSearch.getEntity());

      Response disabledAgg =
          scoped.aggregate(
              new AggregationRequest().withIndex(Entity.TABLE_COLUMN).withFieldName("name"));
      assertEquals(200, disabledAgg.getStatus());

      Response disabledPreview =
          scoped.previewSearch(
              new SearchRequest().withIndex(Entity.TABLE_COLUMN).withQuery("*"),
              new SearchSettings());
      assertEquals(200, disabledPreview.getStatus());
      assertEquals("{\"hits\":{\"hits\":[]}}", disabledPreview.getEntity());
      verifyNoInteractions(delegate);

      // Safe aggregation tree with top_hits passes through with email excluded without mutating
      // caller nodes
      when(delegate.aggregate(eq("*"), eq(Entity.USER), any(), eq(null), eq(nonAdmin)))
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
          .aggregate(eq("*"), eq(Entity.USER), aggCaptor.capture(), eq(null), eq(nonAdmin));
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

  private record ClientVarDecl(
      String name, boolean scoped, int scopeStart, int scopeEnd, boolean classField) {}

  static ReadBoundaryViolations findReadBoundaryViolations(String source) {
    String stripped = stripCommentsAndLiterals(source);
    List<ClientVarDecl> declarations = collectClientVarDeclarations(stripped);
    List<String> literalNullCalls = new ArrayList<>();
    List<String> legacySubjectlessCalls = new ArrayList<>();

    Matcher matcher = READ_METHOD_CALL.matcher(stripped);
    while (matcher.find()) {
      String method = matcher.group(1);
      int dotIndex = matcher.start();
      int openParen = matcher.end() - 1;
      List<String> args = parseArguments(stripped, openParen);
      if (args == null) {
        continue;
      }
      String receiver = extractReceiver(stripped, dotIndex);
      boolean scopedReceiver = isScopedReceiver(receiver, dotIndex, declarations);
      int arity = args.size();

      int subjectIndex = subjectArgumentIndex(method, arity);
      if (subjectIndex >= 0 && isLiteralNull(args.get(subjectIndex))) {
        literalNullCalls.add(method + "(" + arity + " args): " + receiver + "." + method + "(...)");
      } else if (!scopedReceiver && isLegacySubjectlessOverload(method, arity)) {
        legacySubjectlessCalls.add(
            method + "(" + arity + " args): " + receiver + "." + method + "(...)");
      }
    }
    return new ReadBoundaryViolations(literalNullCalls, legacySubjectlessCalls);
  }

  private static List<ClientVarDecl> collectClientVarDeclarations(String stripped) {
    List<ClientVarDecl> decls = new ArrayList<>();
    Set<Integer> scopedVarPositions = new HashSet<>();

    Matcher explicitScoped = SCOPED_CLIENT_DECLARATION.matcher(stripped);
    while (explicitScoped.find()) {
      decls.add(buildDeclaration(stripped, explicitScoped.group(1), true, explicitScoped.start()));
    }
    Matcher inferredScoped = SCOPED_VAR_DECLARATION.matcher(stripped);
    while (inferredScoped.find()) {
      scopedVarPositions.add(inferredScoped.start());
      decls.add(buildDeclaration(stripped, inferredScoped.group(1), true, inferredScoped.start()));
    }
    Matcher explicitUnscoped = UNSCOPED_CLIENT_DECLARATION.matcher(stripped);
    while (explicitUnscoped.find()) {
      decls.add(
          buildDeclaration(stripped, explicitUnscoped.group(1), false, explicitUnscoped.start()));
    }
    Matcher anyVar = ANY_VAR_DECLARATION.matcher(stripped);
    while (anyVar.find()) {
      if (!scopedVarPositions.contains(anyVar.start())) {
        decls.add(buildDeclaration(stripped, anyVar.group(1), false, anyVar.start()));
      }
    }
    return decls;
  }

  private static ClientVarDecl buildDeclaration(
      String source, String name, boolean scoped, int declStart) {
    int enclosingParen = findEnclosingOpenParen(source, declStart);
    ClientVarDecl decl;
    if (enclosingParen >= 0) {
      int closeParen = findMatchingCloseChar(source, enclosingParen, '(', ')');
      int scopeEnd = closeParen >= 0 ? findParameterScopeEnd(source, closeParen) : source.length();
      decl = new ClientVarDecl(name, scoped, declStart, scopeEnd, false);
    } else {
      int[] enclosingBlock = findEnclosingBraceSpan(source, declStart);
      boolean isClassField = enclosingBlock[0] >= 0 && isClassLikeBlock(source, enclosingBlock[0]);
      int scopeStart = isClassField ? enclosingBlock[0] : declStart;
      int scopeEnd = enclosingBlock[1];
      decl = new ClientVarDecl(name, scoped, scopeStart, scopeEnd, isClassField);
    }
    return decl;
  }

  private static int findEnclosingOpenParen(String source, int pos) {
    int parenDepth = 0;
    int braceDepth = 0;
    int found = -1;
    for (int i = pos - 1; i >= 0 && found < 0; i--) {
      char c = source.charAt(i);
      if (c == ')') {
        parenDepth++;
      } else if (c == '(') {
        if (parenDepth == 0 && braceDepth == 0) {
          found = i;
        } else {
          parenDepth = Math.max(0, parenDepth - 1);
        }
      } else if (c == '}') {
        braceDepth++;
      } else if (c == '{') {
        if (braceDepth == 0) {
          break;
        }
        braceDepth--;
      } else if (c == ';' && parenDepth == 0 && braceDepth == 0) {
        break;
      }
    }
    return found;
  }

  private static int findParameterScopeEnd(String source, int closeParen) {
    int result = closeParen;
    boolean sawArrow = false;
    int parenDepth = 0;
    for (int i = closeParen + 1; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c == '{' && parenDepth == 0) {
        int closeBrace = findMatchingCloseChar(source, i, '{', '}');
        result = closeBrace >= 0 ? closeBrace : source.length();
        break;
      } else if (c == '-' && i + 1 < source.length() && source.charAt(i + 1) == '>') {
        sawArrow = true;
        i++;
      } else if (c == ';') {
        result = sawArrow ? i : closeParen;
        break;
      } else if (c == '(') {
        parenDepth++;
      } else if (c == ')') {
        if (parenDepth == 0) {
          result = sawArrow ? i : closeParen;
          break;
        }
        parenDepth--;
      } else if (c == ',' && parenDepth == 0 && sawArrow) {
        result = i;
        break;
      }
    }
    return result;
  }

  private static int[] findEnclosingBraceSpan(String source, int pos) {
    int braceDepth = 0;
    int openBrace = -1;
    for (int i = pos - 1; i >= 0 && openBrace < 0; i--) {
      char c = source.charAt(i);
      if (c == '}') {
        braceDepth++;
      } else if (c == '{') {
        if (braceDepth == 0) {
          openBrace = i;
        } else {
          braceDepth--;
        }
      }
    }
    int closeBrace =
        openBrace >= 0 ? findMatchingCloseChar(source, openBrace, '{', '}') : source.length();
    if (closeBrace < 0) {
      closeBrace = source.length();
    }
    return new int[] {openBrace, closeBrace};
  }

  private static int findMatchingCloseChar(String source, int openIndex, char open, char close) {
    int depth = 0;
    int result = -1;
    for (int i = openIndex; i < source.length() && result < 0; i++) {
      char c = source.charAt(i);
      if (c == open) {
        depth++;
      } else if (c == close) {
        depth--;
        if (depth == 0) {
          result = i;
        }
      }
    }
    return result;
  }

  private static boolean isClassLikeBlock(String source, int openBrace) {
    int i = openBrace - 1;
    while (i >= 0
        && source.charAt(i) != ';'
        && source.charAt(i) != '{'
        && source.charAt(i) != '}') {
      i--;
    }
    String header = source.substring(i + 1, openBrace);
    return Pattern.compile("\\b(class|interface|enum|record)\\b").matcher(header).find();
  }

  private static int subjectArgumentIndex(String method, int arity) {
    return switch (method) {
      case "search", "searchForExport", "searchBySourceUrl" -> arity == 2 ? 1 : -1;
      case "previewSearch" -> arity == 3 ? 1 : -1;
      case "searchByField" -> arity == 7 ? 6 : -1;
      case "searchByFieldWithOptions" -> arity == 10 ? 9 : -1;
      case "searchByTerms" -> arity == 9 ? 8 : -1;
      case "aggregate" -> arity == 2 ? 1 : (arity == 5 ? 4 : -1);
      case "genericAggregation" -> arity == 4 ? 3 : -1;
      case "getEntityTypeCounts" -> arity == 3 ? 2 : -1;
      case "buildDIChart" -> arity == 5 ? 4 : -1;
      default -> -1;
    };
  }

  private static boolean isLegacySubjectlessOverload(String method, int arity) {
    return switch (method) {
      case "searchByFieldWithOptions" -> arity == 9;
      case "searchByTerms" -> arity == 8;
      case "aggregate" -> arity == 1 || arity == 4;
      case "genericAggregation" -> arity == 3;
      case "getEntityTypeCounts" -> arity == 2;
      case "buildDIChart" -> arity == 3 || arity == 4;
      default -> false;
    };
  }

  private static boolean isLiteralNull(String arg) {
    String trimmed = arg.trim();
    while (trimmed.startsWith("(") && trimmed.endsWith(")") && hasMatchingOuterParens(trimmed)) {
      trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
    }
    return LITERAL_NULL_ARG.matcher(trimmed).matches();
  }

  private static boolean hasMatchingOuterParens(String text) {
    int depth = 0;
    boolean closesBeforeEnd = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
        if (depth == 0 && i < text.length() - 1) {
          closesBeforeEnd = true;
        }
      }
    }
    return depth == 0 && !closesBeforeEnd;
  }

  private static boolean isScopedReceiver(
      String receiver, int callOffset, List<ClientVarDecl> declarations) {
    String trimmed = receiver.trim();
    boolean scoped = false;
    if (trimmed.endsWith(")")) {
      int open = findMatchingOpenParenBackward(trimmed, trimmed.length() - 1);
      if (open > 0) {
        String beforeParen = trimmed.substring(0, open).trim();
        scoped =
            beforeParen.endsWith(".forScope")
                || beforeParen.equals("forScope")
                || beforeParen.endsWith("new ScopedSearchClient");
      }
    } else {
      boolean thisQualified = trimmed.startsWith("this.");
      int lastDot = trimmed.lastIndexOf('.');
      String trailingId = lastDot >= 0 ? trimmed.substring(lastDot + 1).trim() : trimmed;
      ClientVarDecl best = null;
      for (ClientVarDecl decl : declarations) {
        boolean matchesName = decl.name().equals(trailingId);
        boolean inScope = callOffset >= decl.scopeStart() && callOffset <= decl.scopeEnd();
        boolean matchesQualifier = !thisQualified || decl.classField();
        if (matchesName && inScope && matchesQualifier) {
          if (best == null
              || (decl.scopeEnd() - decl.scopeStart()) < (best.scopeEnd() - best.scopeStart())
              || ((decl.scopeEnd() - decl.scopeStart()) == (best.scopeEnd() - best.scopeStart())
                  && decl.scopeStart() > best.scopeStart())) {
            best = decl;
          }
        }
      }
      scoped = best != null && best.scoped();
    }
    return scoped;
  }

  private static String extractReceiver(String source, int dotIndex) {
    int i = dotIndex - 1;
    while (i >= 0 && Character.isWhitespace(source.charAt(i))) {
      i--;
    }
    int end = i + 1;
    int parenDepth = 0;
    while (i >= 0) {
      char c = source.charAt(i);
      if (c == ')') {
        parenDepth++;
        i--;
      } else if (c == '(') {
        if (parenDepth == 0) {
          break;
        }
        parenDepth--;
        i--;
      } else if (parenDepth > 0
          || Character.isJavaIdentifierPart(c)
          || c == '.'
          || c == ' '
          || c == '\t'
          || c == '\n'
          || c == '\r') {
        if (parenDepth == 0 && Character.isWhitespace(c)) {
          int prev = skipWhitespaceBackward(source, i);
          if (prev < 0 || (source.charAt(prev) != '.' && !endsWithKeywordNew(source, prev))) {
            break;
          }
          i = prev;
        } else {
          i--;
        }
      } else {
        break;
      }
    }
    return source.substring(i + 1, end).trim();
  }

  private static int skipWhitespaceBackward(String source, int index) {
    int i = index;
    while (i >= 0 && Character.isWhitespace(source.charAt(i))) {
      i--;
    }
    return i;
  }

  private static boolean endsWithKeywordNew(String source, int endInclusive) {
    int start = endInclusive - 2;
    boolean matches =
        start >= 0
            && source.regionMatches(start, "new", 0, 3)
            && (start == 0 || !Character.isJavaIdentifierPart(source.charAt(start - 1)));
    return matches;
  }

  private static int findMatchingOpenParenBackward(String text, int closeIndex) {
    int depth = 0;
    int result = -1;
    for (int i = closeIndex; i >= 0 && result < 0; i--) {
      char c = text.charAt(i);
      if (c == ')') {
        depth++;
      } else if (c == '(') {
        depth--;
        if (depth == 0) {
          result = i;
        }
      }
    }
    return result;
  }

  private static List<String> parseArguments(String source, int openParenIndex) {
    List<String> args = new ArrayList<>();
    int parenDepth = 1;
    int braceDepth = 0;
    int bracketDepth = 0;
    int argStart = openParenIndex + 1;
    boolean closed = false;

    for (int i = openParenIndex + 1; i < source.length() && !closed; i++) {
      char c = source.charAt(i);
      if (c == '(') {
        parenDepth++;
      } else if (c == ')') {
        parenDepth--;
        if (parenDepth == 0) {
          String last = source.substring(argStart, i).trim();
          if (!last.isEmpty() || !args.isEmpty()) {
            args.add(last);
          }
          closed = true;
        }
      } else if (c == '{') {
        braceDepth++;
      } else if (c == '}') {
        braceDepth--;
      } else if (c == '[') {
        bracketDepth++;
      } else if (c == ']') {
        bracketDepth--;
      } else if (c == ',' && parenDepth == 1 && braceDepth == 0 && bracketDepth == 0) {
        args.add(source.substring(argStart, i).trim());
        argStart = i + 1;
      }
    }
    return closed ? args : null;
  }

  private static String stripCommentsAndLiterals(String source) {
    StringBuilder out = new StringBuilder(source.length());
    int len = source.length();
    int i = 0;
    while (i < len) {
      char c = source.charAt(i);
      char next = i + 1 < len ? source.charAt(i + 1) : '\0';
      if (c == '/' && next == '/') {
        i += 2;
        while (i < len && source.charAt(i) != '\n') {
          i++;
        }
        out.append(' ');
      } else if (c == '/' && next == '*') {
        i += 2;
        while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
          i++;
        }
        i = Math.min(len, i + 2);
        out.append(' ');
      } else if (c == '"' && next == '"' && i + 2 < len && source.charAt(i + 2) == '"') {
        i += 3;
        while (i + 2 < len
            && !(source.charAt(i) == '"'
                && source.charAt(i + 1) == '"'
                && source.charAt(i + 2) == '"')) {
          if (source.charAt(i) == '\\') {
            i++;
          }
          i++;
        }
        i = Math.min(len, i + 3);
        out.append("\"\"");
      } else if (c == '"' || c == '\'') {
        char quote = c;
        i++;
        while (i < len && source.charAt(i) != quote) {
          if (source.charAt(i) == '\\') {
            i++;
          }
          i++;
        }
        i = Math.min(len, i + 1);
        out.append(quote).append(quote);
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }
}
