package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.SearchDocs.awaitDocAsserted;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateMlModel;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.DailyCount;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityUsage;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Some indexed fields are loaded only when a read asks for them. A reindex, and the live paths that
 * re-read an entity with its index's field list, did not ask, so the search document lost usage
 * for pipelines, dashboards and ML models, and the users of a query.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ReindexFieldSetSearchDocIT {

  private static final String QUERY_INDEX = "query_search_index";
  private static final String TEST_CASE_INDEX = "test_case_search_index";
  private static final String TEST_SUITE_INDEX = "test_suite_search_index";
  private static final String ALLOWED_VALUES = "allowedValues";
  private static final String ALLOWED_VALUES_JSON = "[\"gmail\",\"yahoo\",\"collate\"]";
  private static final String MATCH_ENUM = "matchEnum";
  private static final String EDITED_MATCH_ENUM = "true";
  private static final int LISTED_TEST_CASES = 3;
  private static final int DAILY_USAGE = 7;

  @Test
  void pipelineReindex_keepsUsage(TestNamespace ns) throws IOException {
    Pipeline pipeline =
        SdkClients.adminClient()
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("pipeline"))
                    .withService(
                        PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
    assertUsageSurvivesReindex("pipeline_search_index", pipeline.getEntityReference());
  }

  @Test
  void dashboardReindex_keepsUsage(TestNamespace ns) throws IOException {
    Dashboard dashboard =
        SdkClients.adminClient()
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(ns.prefix("dashboard"))
                    .withService(
                        DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName()));
    assertUsageSurvivesReindex("dashboard_search_index", dashboard.getEntityReference());
  }

  @Test
  void mlModelReindex_keepsUsage(TestNamespace ns) throws IOException {
    MlModel mlModel =
        SdkClients.adminClient()
            .mlModels()
            .create(
                new CreateMlModel()
                    .withName(ns.prefix("mlmodel"))
                    .withAlgorithm("regression")
                    .withService(
                        MlModelServiceTestFactory.createMlflow(ns).getFullyQualifiedName()));
    assertUsageSurvivesReindex("mlmodel_search_index", mlModel.getEntityReference());
  }

  @Test
  void singleEntityReindex_keepsQueryUsers(TestNamespace ns) throws IOException {
    Query query =
        SdkClients.adminClient()
            .queries()
            .create(
                new CreateQuery()
                    .withName(ns.prefix("query"))
                    .withQuery("SELECT '" + ns.prefix("query") + "'")
                    .withService(SharedEntities.get().MYSQL_SERVICE.getFullyQualifiedName())
                    .withUsers(List.of(SharedEntities.get().USER1.getName())));
    awaitDocAsserted(
        QUERY_INDEX, query.getId(), ReindexFieldSetSearchDocIT::assertQueryUserIndexed);

    reindexFromScratch(QUERY_INDEX, List.of(query.getEntityReference()));

    awaitDocAsserted(
        QUERY_INDEX, query.getId(), ReindexFieldSetSearchDocIT::assertQueryUserIndexed);
  }

  @Test
  void testCaseReindex_keepsParameterValues(TestNamespace ns) throws IOException {
    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("in_set"))
            .forColumn(ShortStackFactory.table(ns), "v")
            .testDefinition("columnValuesToBeInSet")
            .parameter(ALLOWED_VALUES, ALLOWED_VALUES_JSON)
            .parameter(MATCH_ENUM, "false")
            .create();
    testCase.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName(ALLOWED_VALUES).withValue(ALLOWED_VALUES_JSON),
            new TestCaseParameterValue().withName(MATCH_ENUM).withValue(EDITED_MATCH_ENUM)));
    SdkClients.adminClient().testCases().update(testCase.getId(), testCase);
    awaitDocAsserted(
        TEST_CASE_INDEX, testCase.getId(), ReindexFieldSetSearchDocIT::assertEditedParameters);

    reindexFromScratch(TEST_CASE_INDEX, List.of(testCase.getEntityReference()));

    awaitDocAsserted(
        TEST_CASE_INDEX, testCase.getId(), ReindexFieldSetSearchDocIT::assertEditedParameters);
  }

  /** The Data Quality test case list reads search only, so a lost doc shows as a short total. */
  @Test
  void testCaseReindex_keepsListTotalAndNameSearch(TestNamespace ns) throws IOException {
    Table table = ShortStackFactory.table(ns);
    List<TestCase> testCases =
        IntStream.range(0, LISTED_TEST_CASES)
            .mapToObj(index -> createRowCountTestCase(table, ns.prefix("listed_" + index)))
            .toList();
    String entityLink = "<#E::table::" + table.getFullyQualifiedName() + ">";
    String searchedName = testCases.getFirst().getName();
    awaitTestCaseListing(entityLink, searchedName);

    reindexFromScratch(
        TEST_CASE_INDEX, testCases.stream().map(TestCase::getEntityReference).toList());

    awaitTestCaseListing(entityLink, searchedName);
  }

  @Test
  void testSuiteReindex_keepsLastResultTimestamp(TestNamespace ns) throws IOException {
    TestCase testCase =
        createRowCountTestCase(ShortStackFactory.table(ns), ns.prefix("suite_summary"));
    long resultTimestamp = System.currentTimeMillis();
    SdkClients.adminClient()
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(resultTimestamp)
                .withTestCaseStatus(TestCaseStatus.Success)
                .withResult("reindex guard"));
    UUID suiteId = testCase.getTestSuite().getId();
    SearchDocs.awaitDoc(TEST_SUITE_INDEX, suiteId, doc -> true);

    reindexFromScratch(TEST_SUITE_INDEX, List.of(testCase.getTestSuite()));

    awaitDocAsserted(
        TEST_SUITE_INDEX,
        suiteId,
        doc -> assertEquals(resultTimestamp, doc.path("lastResultTimestamp").asLong()));
  }

  /**
   * The table-suites list sends includeEmptyTestSuites=false, which filters on the doc's tests
   * field, so a suite rebuilt without it drops off the page.
   */
  @Test
  void testSuiteReindex_keepsTestsField(TestNamespace ns) throws IOException {
    TestCase testCase =
        createRowCountTestCase(ShortStackFactory.table(ns), ns.prefix("suite_tests"));
    EntityReference suite = testCase.getTestSuite();
    awaitDocAsserted(
        TEST_SUITE_INDEX, suite.getId(), doc -> assertSuiteListsTestCase(doc, testCase));
    awaitTableSuiteListed(suite.getFullyQualifiedName());

    reindexFromScratch(TEST_SUITE_INDEX, List.of(suite));

    awaitDocAsserted(
        TEST_SUITE_INDEX, suite.getId(), doc -> assertSuiteListsTestCase(doc, testCase));
    awaitTableSuiteListed(suite.getFullyQualifiedName());
  }

  /**
   * A usage report patches usageSummary into the doc directly, so only a rebuild from a read shows
   * whether the index's field set loads it.
   */
  private static void assertUsageSurvivesReindex(String index, EntityReference entity)
      throws IOException {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/usage/" + entity.getType() + "/" + entity.getId(),
            new DailyCount().withDate(LocalDate.now().toString()).withCount(DAILY_USAGE),
            EntityUsage.class);
    awaitDocAsserted(index, entity.getId(), ReindexFieldSetSearchDocIT::assertUsageIndexed);

    reindexFromScratch(index, List.of(entity));

    awaitDocAsserted(index, entity.getId(), ReindexFieldSetSearchDocIT::assertUsageIndexed);
  }

  /** Deleting the docs first makes their reappearance the marker that the reindex write landed. */
  private static void reindexFromScratch(String index, List<EntityReference> entities)
      throws IOException {
    for (EntityReference entity : entities) {
      deleteSearchDoc(index, entity.getId());
    }
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.POST, "/v1/search/reindexEntities", entities);
  }

  private static TestCase createRowCountTestCase(Table table, String name) {
    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(name)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private static void assertEditedParameters(JsonNode doc) {
    Map<String, String> values = new HashMap<>();
    doc.path("parameterValues")
        .forEach(param -> values.put(param.path("name").asText(), param.path("value").asText()));
    assertEquals(
        Map.of(ALLOWED_VALUES, ALLOWED_VALUES_JSON, MATCH_ENUM, EDITED_MATCH_ENUM),
        values,
        "parameterValues in " + doc);
  }

  private static void assertSuiteListsTestCase(JsonNode doc, TestCase testCase) {
    assertEquals(
        Set.of(testCase.getId().toString()), SearchDocs.fieldValues(doc.path("tests"), "id"));
  }

  private static void awaitTestCaseListing(String entityLink, String searchedName) {
    Awaitility.await("test case list for " + entityLink)
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> {
              JsonNode listed = listTestCases(entityLink, null);
              assertEquals(LISTED_TEST_CASES, listed.path("paging").path("total").asInt());
              assertTrue(
                  SearchDocs.fieldValues(
                          listTestCases(entityLink, searchedName).path("data"), "name")
                      .contains(searchedName),
                  "name search must return " + searchedName);
            });
  }

  private static JsonNode listTestCases(String entityLink, String query) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("entityLink", entityLink)
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "50");
    if (query != null) {
      options.queryParam("q", query);
    }
    return JsonUtils.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options.build()));
  }

  private static void awaitTableSuiteListed(String suiteFqn) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("q", suiteFqn)
            .queryParam("includeEmptyTestSuites", "false")
            .queryParam("testSuiteType", "basic")
            .queryParam("limit", "50")
            .build();
    Awaitility.await("table-suites list shows " + suiteFqn)
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                assertTrue(
                    SearchDocs.fieldValues(
                            JsonUtils.readTree(
                                    SdkClients.adminClient()
                                        .getHttpClient()
                                        .executeForString(
                                            HttpMethod.GET,
                                            "/v1/dataQuality/testSuites/search/list",
                                            null,
                                            options))
                                .path("data"),
                            "fullyQualifiedName")
                        .contains(suiteFqn),
                    "includeEmptyTestSuites=false must list " + suiteFqn));
  }

  private static void assertUsageIndexed(JsonNode doc) {
    assertEquals(DAILY_USAGE, doc.path("usageSummary").path("dailyStats").path("count").asInt());
  }

  private static void assertQueryUserIndexed(JsonNode doc) {
    assertEquals(
        SharedEntities.get().USER1.getId().toString(),
        doc.path("users").path(0).path("id").asText());
  }

  private static void deleteSearchDoc(String index, UUID id) throws IOException {
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Request request =
          new Request(
              "DELETE",
              "/" + Entity.getSearchRepository().getIndexOrAliasName(index) + "/_doc/" + id);
      request.addParameter("refresh", "true");
      searchClient.performRequest(request);
    }
  }
}
