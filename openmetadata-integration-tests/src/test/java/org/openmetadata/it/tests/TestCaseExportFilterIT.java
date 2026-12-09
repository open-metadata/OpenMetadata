/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.csv.CsvAsyncJobManager.RETAINED_EXPORTS_PER_USER;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.CsvJobClient;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateLogicalTestCases;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Filters and pagination on {@code GET /v1/dataQuality/testCases/name/{name}/export} and its async
 * twin (issue #26756). Every case runs through both endpoints and requires the same rows from each.
 *
 * <p>A test's async exports are all queued before any is awaited: the background worker sleeps 10s
 * whenever it finds its queue empty, so exports queued together finish in one wake rather than one
 * wake each. Each export still gets its own job, result and sync twin.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TestCaseExportFilterIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final CsvJobClient CLIENT = CsvJobClient.onDefaultServer();
  private static final String TEST_CASES_PATH = "/v1/dataQuality/testCases";
  private static final Duration SEARCH_CONVERGENCE_TIMEOUT = Duration.ofSeconds(90);

  private OpenMetadataClient exportClient;

  /** One export: the table, test suite or {@code *} it is scoped to, and its filter query. */
  private record ExportQuery(String name, String query) {}

  /** A queued async export and the caller that owns its result. */
  private record QueuedExport(ExportQuery export, OpenMetadataClient caller, String jobId) {}

  @BeforeEach
  void createExportCaller(TestNamespace ns) {
    exportClient = createCaller(ns, new CreateUser().withIsAdmin(true));
  }

  private static OpenMetadataClient createCaller(TestNamespace ns, CreateUser user) {
    // Export retention is capped per user; sharing admin lets concurrent tests evict our result.
    String name = "export_caller_" + ns.uniqueShortId();
    String email = name + "@example.com";
    ns.trackRoot(
        Entity.USER, SdkClients.adminClient().users().create(user.withName(name).withEmail(email)));
    return SdkClients.createClient(email, email, new String[] {});
  }

  @Test
  void test_exportAllowedForNonAdminViewers(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    TestCase testCase =
        createTestCase(
            SdkClients.adminClient(),
            "exp_viewer_" + ns.uniqueShortId(),
            table,
            null,
            TestCaseStatus.Success);
    Set<String> names = Set.of(testCase.getName());
    String tableFqn = table.getFullyQualifiedName();
    awaitIndexed(tableFqn, 1, 0);
    // Every user inherits DataConsumer's ViewAll on all resources, so a Data Steward role or a
    // ViewAll grant on testCase cannot change the outcome; the deny test pins the operation.
    exportClient = createCaller(ns, new CreateUser());

    QueuedExport export =
        new QueuedExport(
            new ExportQuery(tableFqn, ""),
            exportClient,
            startExport(exportClient, exportPath(tableFqn, "exportAsync", "")));
    assertEquals(names, exportedNames(export, names));
  }

  @Test
  void test_exportForbiddenWhenViewAllDeniedOnTestCase(TestNamespace ns) {
    String tableFqn = createTable(ns).getFullyQualifiedName();
    exportClient =
        DenyPolicyPrincipals.clientDenied(ns, Entity.TEST_CASE, MetadataOperation.VIEW_ALL);

    for (String endpoint : List.of("export", "exportAsync")) {
      assertRejected(exportPath(tableFqn, endpoint, ""), 403);
    }
  }

  @Test
  void test_exportFiltersAndPagesIdenticallyOnBothEndpoints(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase failedTable =
        createTestCase(
            client, "exp_failed_tbl_" + ns.uniqueShortId(), table, null, TestCaseStatus.Failed);
    TestCase successTable =
        createTestCase(
            client, "exp_success_tbl_" + ns.uniqueShortId(), table, null, TestCaseStatus.Success);
    TestCase failedColumn =
        createTestCase(
            client, "exp_failed_col_" + ns.uniqueShortId(), table, "id", TestCaseStatus.Failed);
    Set<String> all = Set.of(failedTable.getName(), successTable.getName(), failedColumn.getName());
    String tableFqn = table.getFullyQualifiedName();
    awaitIndexed(tableFqn, all.size(), 2);

    long now = System.currentTimeMillis();
    Map<String, Set<String>> expected = new LinkedHashMap<>();
    expected.put("", all);
    expected.put("testCaseStatus=Failed", Set.of(failedTable.getName(), failedColumn.getName()));
    expected.put("testCaseStatus=Failed&testCaseStatus=Success", all);
    expected.put("testCaseStatus=Failed,Success", all);
    expected.put("testCaseStatus=Failed&testCaseType=column", Set.of(failedColumn.getName()));
    expected.put("entityFQN=" + encode(tableFqn + ".id"), Set.of(failedColumn.getName()));
    expected.put(
        "entityLink=" + encode(failedColumn.getEntityLink()), Set.of(failedColumn.getName()));
    expected.put("q=" + encode(successTable.getName()), Set.of(successTable.getName()));
    expected.put("serviceName=" + encode(table.getService().getName()), all);
    expected.put("serviceName=no_such_service", Set.of());
    expected.put("testPlatforms=dbt", Set.of());
    expected.put("startTimestamp=" + (now - 3_600_000) + "&endTimestamp=" + now, all);
    expected.put("startTimestamp=0&endTimestamp=1", Set.of());
    expected.put("limit=2&offset=3", Set.of());
    String firstPageQuery = "limit=2&offset=0";
    String secondPageQuery = "limit=2&offset=2";
    List<String> queries = new ArrayList<>(expected.keySet());
    queries.add(firstPageQuery);
    queries.add(secondPageQuery);

    Map<String, Set<String>> exported = exportAll(ns, tableFqn, queries, all);

    expected.forEach(
        (query, names) ->
            assertEquals(names, exported.get(query), "Rows exported for '%s'".formatted(query)));
    Set<String> firstPage = exported.get(firstPageQuery);
    Set<String> secondPage = exported.get(secondPageQuery);
    assertEquals(2, firstPage.size());
    assertEquals(1, secondPage.size());
    Set<String> union = new HashSet<>(firstPage);
    union.addAll(secondPage);
    assertEquals(all, union, "Consecutive pages must cover every test case exactly once");
  }

  @Test
  void test_exportMatchesInheritedOwnersTagsAndTier(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String ownerName = "exp_owner_" + ns.uniqueShortId();
    User owner =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser().withName(ownerName).withEmail(ownerName + "@example.com")));
    Table table = createTable(ns);
    table.setOwners(List.of(owner.getEntityReference()));
    table.setTags(List.of(classificationTag("PII.Sensitive"), classificationTag("Tier.Tier1")));
    table = client.tables().update(table.getId().toString(), table);
    TestCase testCase =
        createTestCase(
            client, "exp_owned_" + ns.uniqueShortId(), table, null, TestCaseStatus.Failed);
    Set<String> names = Set.of(testCase.getName());
    String tableFqn = table.getFullyQualifiedName();
    awaitIndexed(tableFqn, 1, 1);
    Awaitility.await("inherited metadata is searchable")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    1,
                    searchTotal(
                        tableFqn,
                        "&owner=" + encode(ownerName) + "&tags=PII.Sensitive&tier=Tier.Tier1")));

    Map<String, Set<String>> expected = new LinkedHashMap<>();
    expected.put("owner=" + encode(ownerName), names);
    expected.put("owner=admin", Set.of());
    expected.put("tags=PII.Sensitive", names);
    expected.put("tags=PII.NonSensitive", Set.of());
    expected.put("tier=Tier.Tier1", names);
    expected.put("tier=Tier.Tier2", Set.of());

    Map<String, Set<String>> exported =
        exportAll(ns, tableFqn, List.copyOf(expected.keySet()), names);

    expected.forEach(
        (query, matching) ->
            assertEquals(matching, exported.get(query), "Rows exported for '%s'".formatted(query)));
  }

  @Test
  void test_exportFiltersStayWithinSuiteScope(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase member =
        createTestCase(
            client, "exp_member_" + ns.uniqueShortId(), table, null, TestCaseStatus.Failed);
    TestCase nonMember =
        createTestCase(
            client, "exp_other_" + ns.uniqueShortId(), table, "id", TestCaseStatus.Failed);
    TestSuite suite =
        ns.trackRoot(
            Entity.TEST_SUITE,
            client
                .testSuites()
                .create(new CreateTestSuite().withName("exp_suite_" + ns.uniqueShortId())));
    client
        .testCases()
        .addToLogicalTestSuite(
            new CreateLogicalTestCases()
                .withTestSuiteId(suite.getId())
                .withTestCaseIds(List.of(member.getId())));
    awaitIndexed(table.getFullyQualifiedName(), 2, 2);
    Awaitility.await("suite membership is searchable")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    1,
                    searchTotal(table.getFullyQualifiedName(), "&testSuiteId=" + suite.getId())));

    Set<String> candidates = Set.of(member.getName(), nonMember.getName());
    ExportQuery suiteFailed =
        new ExportQuery(suite.getFullyQualifiedName(), "testCaseStatus=Failed");
    ExportQuery suiteColumn = new ExportQuery(suite.getFullyQualifiedName(), "testCaseType=column");
    ExportQuery basicSuiteTable =
        new ExportQuery(member.getTestSuite().getFullyQualifiedName(), "testCaseType=table");

    Map<ExportQuery, Set<String>> exported =
        exportAll(ns, List.of(suiteFailed, suiteColumn, basicSuiteTable), candidates);

    assertEquals(Set.of(member.getName()), exported.get(suiteFailed));
    assertEquals(Set.of(), exported.get(suiteColumn));
    assertEquals(Set.of(member.getName()), exported.get(basicSuiteTable));
  }

  @Test
  void test_platformExportHonorsEntityFilterAndPagination(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase tableTest =
        createTestCase(
            client, "exp_platform_tbl_" + ns.uniqueShortId(), table, null, TestCaseStatus.Failed);
    TestCase columnTest =
        createTestCase(
            client, "exp_platform_col_" + ns.uniqueShortId(), table, "id", TestCaseStatus.Failed);
    awaitIndexed(table.getFullyQualifiedName(), 2, 2);
    String query = "entityFQN=" + encode(table.getFullyQualifiedName());
    Set<String> names = Set.of(tableTest.getName(), columnTest.getName());

    String firstQuery = query + "&limit=1&offset=0";
    String secondQuery = query + "&limit=1&offset=1";
    Map<String, Set<String>> exported =
        exportAll(ns, "*", List.of(query, firstQuery, secondQuery), names);

    assertEquals(names, exported.get(query));
    Set<String> first = exported.get(firstQuery);
    Set<String> second = exported.get(secondQuery);
    assertEquals(1, first.size());
    assertEquals(1, second.size());
    Set<String> union = new HashSet<>(first);
    union.addAll(second);
    assertEquals(names, union);
  }

  private static TagLabel classificationTag(String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  @Test
  void test_asyncExportProgressReflectsFilteredCount(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    createTestCase(
        client, "prog_failed_1_" + ns.uniqueShortId(), table, null, TestCaseStatus.Failed);
    createTestCase(
        client, "prog_failed_2_" + ns.uniqueShortId(), table, "id", TestCaseStatus.Failed);
    createTestCase(
        client, "prog_success_" + ns.uniqueShortId(), table, null, TestCaseStatus.Success);
    String tableFqn = table.getFullyQualifiedName();
    awaitIndexed(tableFqn, 3, 2);

    String jobId =
        startExport(exportClient, exportPath(tableFqn, "exportAsync", "testCaseStatus=Failed"));
    JsonNode job = awaitExport(exportClient, jobId);

    assertEquals(2, job.path("total").asInt(), "Progress total must count the filtered rows");
  }

  @Test
  void test_exportRejectsInvalidFilters(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    Table otherTable = createTable(ns);
    String tableFqn = table.getFullyQualifiedName();

    for (String endpoint : List.of("export", "exportAsync")) {
      assertBadRequest(exportPath(tableFqn, endpoint, "testCaseStatus=Broken"));
      assertBadRequest(exportPath(tableFqn, endpoint, "testCaseType=view"));
      assertBadRequest(exportPath(tableFqn, endpoint, "limit=0"));
      assertBadRequest(exportPath(tableFqn, endpoint, "offset=-1"));
      assertBadRequest(exportPath(tableFqn, endpoint, "startTimestamp=1"));
      assertBadRequest(exportPath(tableFqn, endpoint, "endTimestamp=1"));
      assertBadRequest(exportPath(tableFqn, endpoint, "startTimestamp=2&endTimestamp=1"));
      assertBadRequest(
          exportPath(
              tableFqn,
              endpoint,
              "entityFQN="
                  + encode(tableFqn)
                  + "&entityLink="
                  + encode("<#E::table::" + tableFqn + ">")));
    }
    // A table-scoped export must not reach another table's test cases through entityFQN.
    for (String endpoint : List.of("export", "exportAsync")) {
      assertBadRequest(
          exportPath(
              tableFqn, endpoint, "entityFQN=" + encode(otherTable.getFullyQualifiedName())));
    }
  }

  // Short names keep the generated test suite FQN within the 256 character column.
  private Table createTable(TestNamespace ns) {
    String shortId = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName("svc_" + shortId, ns);
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName("s_" + shortId, ns, service);
    return TableTestFactory.createSimpleWithName(
        "t_" + shortId, ns, schema.getFullyQualifiedName());
  }

  private TestCase createTestCase(
      OpenMetadataClient client, String name, Table table, String column, TestCaseStatus status) {
    TestCaseBuilder builder = TestCaseBuilder.create(client).name(name);
    TestCase testCase =
        column == null
            ? builder
                .forTable(table)
                .testDefinition("tableRowCountToEqual")
                .parameter("value", "100")
                .create()
            : builder.forColumn(table, column).testDefinition("columnValuesToBeNotNull").create();
    CreateTestCaseResult result = new CreateTestCaseResult();
    result.setTimestamp(System.currentTimeMillis());
    result.setTestCaseStatus(status);
    result.setResult(status.value());
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result);
    return testCase;
  }

  // Filtered exports resolve matches through search, so wait for the documents and their latest
  // result status to land before exporting.
  private void awaitIndexed(String tableFqn, int total, int failed) {
    Awaitility.await("test cases and their results are indexed")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertEquals(total, searchTotal(tableFqn, ""));
              assertEquals(failed, searchTotal(tableFqn, "&testCaseStatus=Failed"));
            });
  }

  private int searchTotal(String tableFqn, String extraQuery) throws Exception {
    String path =
        TEST_CASES_PATH
            + "/search/list?limit=0&includeAllTests=true&entityLink="
            + encode("<#E::table::" + tableFqn + ">")
            + extraQuery;
    HttpResponse<String> response = CLIENT.request("GET", path, null);
    assertEquals(200, response.statusCode(), response.body());
    return MAPPER.readTree(response.body()).path("paging").path("total").asInt();
  }

  private Map<String, Set<String>> exportAll(
      TestNamespace ns, String name, List<String> queries, Set<String> candidates)
      throws Exception {
    Map<String, Set<String>> byQuery = new LinkedHashMap<>();
    exportAll(ns, queries.stream().map(query -> new ExportQuery(name, query)).toList(), candidates)
        .forEach((export, names) -> byQuery.put(export.query(), names));
    return byQuery;
  }

  /**
   * Queues every async export first, then awaits them, so one worker wake runs them all. A caller
   * queues at most {@code RETAINED_EXPORTS_PER_USER} jobs: each completed export releases the
   * caller's results beyond that cap, which could drop one this test has not downloaded yet.
   */
  private Map<ExportQuery, Set<String>> exportAll(
      TestNamespace ns, List<ExportQuery> exports, Set<String> candidates) throws Exception {
    List<QueuedExport> queued = new ArrayList<>();
    OpenMetadataClient caller = null;
    for (int i = 0; i < exports.size(); i++) {
      if (i % RETAINED_EXPORTS_PER_USER == 0) {
        caller = createCaller(ns, new CreateUser().withIsAdmin(true));
      }
      ExportQuery export = exports.get(i);
      String path = exportPath(export.name(), "exportAsync", export.query());
      queued.add(new QueuedExport(export, caller, startExport(caller, path)));
    }
    Map<ExportQuery, Set<String>> exported = new LinkedHashMap<>();
    for (QueuedExport export : queued) {
      exported.put(export.export(), exportedNames(export, candidates));
    }
    return exported;
  }

  /** Awaits a queued export, checks the sync export has the same rows, and returns the names. */
  private Set<String> exportedNames(QueuedExport queued, Set<String> candidates) throws Exception {
    ExportQuery export = queued.export();
    OpenMetadataClient caller = queued.caller();
    awaitExport(caller, queued.jobId());
    String async = exportBody(caller, "/v1/csvAsyncJobs/" + queued.jobId() + "/result");
    String sync = exportBody(caller, exportPath(export.name(), "export", export.query()));

    Set<String> syncNames = namesIn(sync, candidates);
    assertEquals(
        syncNames,
        namesIn(async, candidates),
        "export and exportAsync must return the same rows for '%s'".formatted(export.query()));
    return syncNames;
  }

  private Set<String> namesIn(String csv, Set<String> candidates) throws Exception {
    try (CSVParser parser =
        CSVFormat.DEFAULT.withFirstRecordAsHeader().parse(new StringReader(csv))) {
      List<String> names = parser.getRecords().stream().map(record -> record.get("name*")).toList();
      Set<String> found = new HashSet<>(names);
      assertEquals(found.size(), names.size(), "Each test case must be exported at most once");
      assertTrue(candidates.containsAll(found), "Export contains unexpected test cases: " + found);
      return found;
    }
  }

  private void assertBadRequest(String path) {
    assertRejected(path, 400);
  }

  private void assertRejected(String path, int status) {
    OpenMetadataException exception =
        assertThrows(OpenMetadataException.class, () -> exportBody(exportClient, path));
    assertEquals(status, exception.getStatusCode(), exception.getMessage());
  }

  private static String exportBody(OpenMetadataClient caller, String path) {
    return caller.getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  private static String startExport(OpenMetadataClient caller, String path) throws Exception {
    String jobId = MAPPER.readTree(exportBody(caller, path)).path("jobId").asText();
    assertTrue(!jobId.isEmpty(), "Export must create a job");
    return jobId;
  }

  private static JsonNode awaitExport(OpenMetadataClient caller, String jobId) {
    return Awaitility.await("export " + jobId + " completes")
        .atMost(Duration.ofMinutes(2))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .until(
            () -> MAPPER.readTree(exportBody(caller, "/v1/csvAsyncJobs/" + jobId)),
            job -> "COMPLETED".equals(job.path("status").asText()));
  }

  private static String exportPath(String name, String endpoint, String query) {
    String path = TEST_CASES_PATH + "/name/" + encode(name) + "/" + endpoint;
    return query.isEmpty() ? path : path + "?" + query;
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
