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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Ratchet guard preventing new callers from bypassing {@link SearchClient}'s {@link AccessScope}
 * read boundary via direct ES/OS client imports, low-level escape hatches, or literal-null /
 * subjectless reads, and verifying fail-closed defaults and private-field / disabled-index guards.
 */
class SearchClientAccessBoundaryTest {

  private static final Pattern RAW_CLIENT_IMPORT =
      Pattern.compile("^import\\s+(es\\.co\\.elastic\\.clients|os\\.org\\.opensearch\\.client)\\.");

  private static final Pattern ESCAPE_CALL =
      Pattern.compile("\\.(getHighLevelClient|getLowLevelClient|rawSearchRequest)\\(");

  private static final Pattern LITERAL_NULL_READ_CALL =
      Pattern.compile(
          "\\.(search|searchForExport|previewSearch|searchBySourceUrl|searchByField|aggregate"
              + "|genericAggregation|getEntityTypeCounts|buildDIChart)\\([^;]*,\\s*null\\s*\\)",
          Pattern.DOTALL);

  private static final Pattern SUBJECTLESS_FIELD_TERMS_CALL =
      Pattern.compile("\\.(searchByFieldWithOptions|searchByTerms)\\(");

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

  private static final Set<String> SUBJECTLESS_FIELD_TERMS_ALLOWLIST =
      Set.of(
          "org/openmetadata/service/search/ScopedSearchClient.java",
          "org/openmetadata/service/search/SearchRepository.java");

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
  void noNewFilesMayPassLiteralNullOrCallSubjectlessFieldTermsReads() throws IOException {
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
        String content = Files.readString(file);
        if (LITERAL_NULL_READ_CALL.matcher(content).find()) {
          nullViolations.add(rel);
        }
        if (SUBJECTLESS_FIELD_TERMS_CALL.matcher(content).find()
            && !SUBJECTLESS_FIELD_TERMS_ALLOWLIST.contains(rel)
            && !content.contains("AccessScope")
            && !content.contains("forScope(")) {
          subjectlessViolations.add(rel);
        }
      }
    }
    assertTrue(
        nullViolations.isEmpty(),
        "Use SearchClient.forScope(AccessScope.system(...)) or AccessScope.forUser(...) instead of"
            + " passing literal null as SubjectContext: "
            + nullViolations);
    assertTrue(
        subjectlessViolations.isEmpty(),
        "Use SearchClient.forScope(AccessScope) or the AccessScope overload for"
            + " searchByFieldWithOptions / searchByTerms: "
            + subjectlessViolations);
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

      Response disabledSearch =
          scoped.search(new SearchRequest().withIndex(Entity.TABLE_COLUMN).withQuery("*"));
      assertEquals(200, disabledSearch.getStatus());
      assertEquals("{\"hits\":{\"hits\":[]}}", disabledSearch.getEntity());

      Response disabledAgg =
          scoped.aggregate(
              new AggregationRequest().withIndex(Entity.TABLE_COLUMN).withFieldName("name"));
      assertEquals(200, disabledAgg.getStatus());
      verifyNoInteractions(delegate);
    }
  }
}
