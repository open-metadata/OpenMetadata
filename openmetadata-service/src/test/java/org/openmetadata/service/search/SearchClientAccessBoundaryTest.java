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
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Ratchet guard preventing new callers from bypassing {@link SearchClient}'s {@link AccessScope}
 * read boundary via direct ES/OS client imports or low-level escape hatches, and verifying default
 * fail-closed semantics for {@link AccessScope}-aware methods.
 */
class SearchClientAccessBoundaryTest {

  private static final Pattern RAW_CLIENT_IMPORT =
      Pattern.compile("^import\\s+(es\\.co\\.elastic\\.clients|os\\.org\\.opensearch\\.client)\\.");

  private static final Pattern ESCAPE_CALL =
      Pattern.compile("\\.(getHighLevelClient|getLowLevelClient|rawSearchRequest)\\(");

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
  void defaultSearchManagementAccessScopeMethodsFailClosedForNonAdminUsersAndNullScope()
      throws IOException {
    SearchManagementClient stub =
        (SearchManagementClient)
            java.lang.reflect.Proxy.newProxyInstance(
                SearchManagementClient.class.getClassLoader(),
                new Class<?>[] {SearchManagementClient.class},
                (proxy, method, args) -> {
                  if (method.isDefault()) {
                    return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                  }
                  return Response.ok("ok").build();
                });

    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(false), null);

    assertThrows(
        NullPointerException.class,
        () ->
            stub.searchByFieldWithOptions(
                "name", "orders", "table", false, 0, 10, List.of(), null, false, null));
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            stub.searchByFieldWithOptions(
                "name",
                "orders",
                "table",
                false,
                0,
                10,
                List.of(),
                null,
                false,
                AccessScope.forUser(nonAdmin)));
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            stub.searchByTerms(
                "name",
                List.of("orders"),
                "table",
                false,
                0,
                10,
                List.of(),
                false,
                AccessScope.forUser(nonAdmin)));

    Response systemRes =
        stub.searchByTerms(
            "name",
            List.of("orders"),
            "table",
            false,
            0,
            10,
            List.of(),
            false,
            AccessScope.system("unit-test"));
    assertEquals(200, systemRes.getStatus());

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
    assertThrows(NullPointerException.class, () -> clientStub.forScope(null));
    ScopedSearchClient userScoped = clientStub.forScope(AccessScope.forUser(nonAdmin));
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            userScoped.searchByTerms(
                "name", List.of("orders"), "table", false, 0, 10, List.of(), false));
  }
}
