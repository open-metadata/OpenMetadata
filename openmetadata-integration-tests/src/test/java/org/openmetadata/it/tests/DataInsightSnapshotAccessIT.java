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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.dataInsight.kpi.CreateKpiRequest;
import org.openmetadata.schema.api.dataInsight.kpi.KpiDataInsightChart;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResult;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.dataInsight.custom.LineChart;
import org.openmetadata.schema.dataInsight.kpi.Kpi;
import org.openmetadata.schema.dataInsight.type.KpiTargetType;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.kpi.KpiService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.insights.DataInsightsApp;
import org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchInterface;
import org.openmetadata.service.apps.bundles.insights.search.elasticsearch.ElasticSearchDataInsightsClient;
import org.openmetadata.service.apps.bundles.insights.search.opensearch.OpenSearchDataInsightsClient;
import org.openmetadata.service.apps.bundles.insights.utils.TimestampUtils;
import org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.DataAssetsWorkflow;
import org.openmetadata.service.jdbi3.DataInsightSystemChartRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;

/**
 * With "Enable Roles &amp; Policies in Search" on, a Data Insights chart that reads the daily
 * snapshot counts, for each caller, the tables that caller's own table search lists, and refuses a
 * caller whose policy the snapshot cannot judge. System reads (KPI evaluation, the weekly report)
 * stay catalog-wide (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 *
 * <p>Seeds seven tables in one schema: three owned by the owner-limited caller, two by the admin,
 * two with no owner, one of them tagged {@code PII.Sensitive}. The callers' tokens are signed with
 * the harness key, so the tests run embedded only.
 */
// Serial: runs the Data Insights workflow and switches access control for search.
@Tag(TestLane.SERIAL)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataInsightSnapshotAccessIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String TOTAL_DATA_ASSETS = "total_data_assets";
  private static final String CHART_DATA = "/v1/analytics/dataInsights/system/charts/name/%s/data";
  private static final String LIST_CHART_DATA =
      "/v1/analytics/dataInsights/system/charts/listChartData";
  private static final String LIVE_TABLES = "table_search_index";
  private static final String COPY_TABLES = "di-data-assets-table";
  private static final String COPY_TEST_CASES = "di-data-assets-testcase";
  private static final String COPY_TEST_CASE_RESULTS = "di-data-assets-testcaseresult";
  private static final String ENTITY_VIEW_REPORT = "web_analytic_entity_view_report_data_index";
  private static final String DOMAIN_ONLY_ROLE = "DomainOnlyAccessRole";
  private static final String ENTITY_TYPE_FIELD = "entityType.keyword";
  private static final KpiDataInsightChart KPI_CHART =
      KpiDataInsightChart.NUMBER_OF_DATA_ASSET_WITH_OWNER_KPI;
  private static final String PII = "PII.Sensitive";
  private static final int OWNED_BY_CALLER = 3;
  private static final int OWNED_BY_ADMIN = 2;
  private static final int UNOWNED = 2;
  private static final int ALL_TABLES = OWNED_BY_CALLER + OWNED_BY_ADMIN + UNOWNED;

  /** The caller's domain holds the caller's tables, another domain the admin's. */
  private static final int VISIBLE_IN_DOMAIN = ALL_TABLES - OWNED_BY_ADMIN;

  private final TestNamespace ns = new TestNamespace("DataInsightSnapshotAccessIT");
  private final Deque<Runnable> cleanup = new ArrayDeque<>();
  private final SearchRepository repository = Entity.getSearchRepository();
  private final SearchClient search = repository.getSearchClient();
  private final OpenMetadataClient admin = SdkClients.adminClient();
  private String lastTableFqn;
  private String ownedTableFqn;

  private Set<String> tableIds;
  private String testCaseId;
  private long day;
  private OpenMetadataClient typeDenied;
  private OpenMetadataClient ownerLimited;
  private OpenMetadataClient noRole;
  private OpenMetadataClient bot;
  private OpenMetadataClient botAsOwnerLimited;
  private OpenMetadataClient tagRuleOnTables;
  private OpenMetadataClient ownerRuleReachingTestCases;
  private OpenMetadataClient domainOnly;

  @BeforeAll
  void seed() throws Exception {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs the callers' tokens with the harness key, which a deployed cluster rejects");
    String prefix = ns.shortPrefix();
    String domain = domain(prefix + "_dom");
    String otherDomain = domain(prefix + "_dom_other");
    User ownerLimitedUser = user(prefix + "_own", role(prefix + "_own", deny("!isOwner()")));
    typeDenied = clientFor(user(prefix + "_type", role(prefix + "_type", deny(null))));
    ownerLimited = clientFor(ownerLimitedUser);
    noRole = clientFor(user(prefix + "_none", null));
    tagRuleOnTables =
        clientFor(user(prefix + "_tag", role(prefix + "_tag", deny("matchAnyTag('" + PII + "')"))));
    ownerRuleReachingTestCases =
        clientFor(
            user(
                prefix + "_tc",
                role(
                    prefix + "_tc",
                    deny("!isOwner()").withResources(List.of(Entity.TABLE, Entity.TEST_CASE)))));
    bot = botClient(prefix + "_bot", role(prefix + "_bot", deny(null)), null);
    botAsOwnerLimited = botClient(prefix + "_imp", null, ownerLimitedUser);
    domainOnly = clientFor(domainOnlyUser(prefix + "_do", domain));
    tableIds = seedTables(ownerLimitedUser.getEntityReference(), domain, otherDomain);
    testCaseId = testCase(prefix + "_tc_case");
    day = TimestampUtils.getStartOfDayTimestamp(System.currentTimeMillis());
    snapshotTables();
    cleanup.push(
        RbacPreferencesFixture.enforceUntilRestored(admin, RbacPreferencesFixture.Surface.SEARCH));
  }

  @AfterAll
  void clean() {
    while (!cleanup.isEmpty()) {
      try {
        cleanup.pop().run();
      } catch (RuntimeException ignored) {
        // Best-effort teardown; the namespace keeps concurrent tests apart regardless.
      }
    }
  }

  @Test
  void eachCallerCountsTheTablesItsOwnSearchLists() throws Exception {
    assertAll(
        () -> assertCountsWhatItLists("admin", admin, ALL_TABLES),
        () -> assertCountsWhatItLists("type-denied user", typeDenied, 0),
        () -> assertCountsWhatItLists("owner-limited user", ownerLimited, OWNED_BY_CALLER),
        () -> assertCountsWhatItLists("user with no role", noRole, ALL_TABLES),
        () -> assertCountsWhatItLists("non-admin bot", bot, 0),
        () ->
            assertCountsWhatItLists(
                "bot impersonating the owner-limited user", botAsOwnerLimited, OWNED_BY_CALLER));
  }

  /** The Data Insights page lists several charts at once with the caller's filter. */
  @Test
  void theChartListAppliesTheCallersPolicyToo() throws Exception {
    assertEquals(OWNED_BY_CALLER, listedTableCount(ownerLimited));
    assertEquals(0, listedTableCount(typeDenied));
    assertEquals(ALL_TABLES, listedTableCount(admin));
  }

  @Test
  void aCallerWhosePolicyTheSnapshotCannotJudgeIsRefused() {
    assertAll(
        () -> assertEquals(403, chartStatus(tagRuleOnTables), "a tag rule on tables"),
        () -> assertEquals(200, chartStatus(ownerLimited), "an owner rule on tables"));
  }

  /**
   * The data-quality names under the snapshot prefix are aliases of live indexes that map no
   * {@code owners} field. An owner-conditioned caller reading one on its own gets its rows, as
   * through the live index.
   */
  @Test
  void anOwnerConditionedCallerReadsADataQualityAliasOnItsOwn() throws Exception {
    String testCaseFqn =
        testCaseOn(ownedTableFqn, ns.shortPrefix() + "_owned_case").getFullyQualifiedName();
    admin
        .testCaseResults()
        .create(
            testCaseFqn,
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(TestCaseStatus.Success)
                .withResult("Data Insights snapshot access fixture"));
    String filter =
        JsonUtils.pojoToJson(
            Map.of("query", Map.of("match", Map.of("testCase.fullyQualifiedName", testCaseFqn))));
    Awaitility.await("the result is in the data-quality alias")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(1, rows(admin, COPY_TEST_CASE_RESULTS, filter), "admin"));

    assertEquals(1, rows(ownerLimited, COPY_TEST_CASE_RESULTS, filter), "owner-limited caller");
  }

  /**
   * Every attribute of a test case row is unknown on the snapshot, so a rule that reaches test
   * cases leaves their rows out and the chart counts every other row (default 6). Rows with no
   * domain are open to a domain-only caller.
   */
  @Test
  void aRuleThatReachesTestCasesLeavesTheirRowsOutAndCountsTheRest() {
    assertAll(
        () -> assertEquals(200, chartStatus(ownerRuleReachingTestCases), "owner rule: chart"),
        () -> assertEquals(VISIBLE_IN_DOMAIN, tableCount(chart(domainOnly)), "domain-only: chart"),
        () -> assertEquals(0, copyRows(domainOnly, COPY_TEST_CASES), "domain-only: test cases"),
        () ->
            assertEquals(
                0, copyRows(ownerRuleReachingTestCases, COPY_TEST_CASES), "owner rule: test cases"),
        () -> assertEquals(VISIBLE_IN_DOMAIN, copyRows(domainOnly, COPY_TABLES), "domain-only"),
        () -> assertEquals(1, copyRows(admin, COPY_TEST_CASES), "admin: test cases"),
        () -> assertEquals(1, copyRows(noRole, COPY_TEST_CASES), "unrestricted: test cases"));
  }

  /**
   * A KPI result is computed over the whole catalog for every caller; a caller whose search is
   * filtered gets the same values without the group labels (default 7).
   */
  @Test
  void aKpiResultIsCatalogWideAndHasNoGroupLabelsForAFilteredCaller() throws Exception {
    DataInsightCustomChart kpiChart =
        Entity.getEntityByName(
            Entity.DATA_INSIGHT_CUSTOM_CHART, KPI_CHART.value(), "", Include.NON_DELETED);
    Object originalDetails = kpiChart.getChartDetails();
    KpiService kpis = new KpiService(admin.getHttpClient());
    Kpi kpi = null;
    try {
      storeChartDetails(kpiChart, groupedByEntityType(originalDetails));
      kpi = kpis.create(kpiRequest(ns.prefix("grouped_kpi")));
      List<DataInsightCustomChartResult> asAdmin = kpiRows(admin, kpi.getName());
      List<DataInsightCustomChartResult> asFiltered = kpiRows(typeDenied, kpi.getName());

      assertFalse(asAdmin.isEmpty(), "the KPI has rows for the snapshot day");
      assertTrue(asAdmin.stream().allMatch(row -> row.getGroup() != null), "admin: labels");
      assertTrue(
          asFiltered.stream().allMatch(row -> row.getGroup() == null && row.getTerm() == null),
          "filtered caller: no labels");
      assertEquals(counts(asAdmin), counts(asFiltered), "the same values for both");
    } finally {
      if (kpi != null) {
        kpis.delete(kpi.getId().toString(), Map.of("hardDelete", "true"));
      }
      storeChartDetails(kpiChart, originalDetails);
    }
  }

  @Test
  void systemReadsStayCatalogWide() throws Exception {
    DataInsightSystemChartRepository charts =
        (DataInsightSystemChartRepository)
            Entity.getEntityRepository(Entity.DATA_INSIGHT_CUSTOM_CHART);
    DataInsightCustomChartResultList report =
        charts
            .listChartData(TOTAL_DATA_ASSETS, day, endOfDay(), idsFilter(), false, null)
            .get(TOTAL_DATA_ASSETS);
    DataInsightCustomChart chart =
        Entity.getEntityByName(
            Entity.DATA_INSIGHT_CUSTOM_CHART, TOTAL_DATA_ASSETS, "", Include.NON_DELETED);
    DataInsightCustomChartResultList kpi =
        repository
            .getSearchGateway()
            .buildDIChart(
                withFilter(chart),
                day,
                endOfDay(),
                false,
                AccessScope.system(SystemReason.KPI_EVALUATION));

    assertEquals(ALL_TABLES, tableCount(report), "weekly report");
    assertEquals(ALL_TABLES, tableCount(kpi), "KPI evaluation");
  }

  @Test
  void aFilteredSearchOfTheSnapshotAndLiveIndexesTogetherIsRefused() throws Exception {
    String both = COPY_TABLES + "," + LIVE_TABLES;
    assertEquals(403, searchStatus(ownerLimited, both));
    assertEquals(200, searchStatus(admin, both));
    assertEquals(200, searchStatus(ownerLimited, COPY_TABLES));
  }

  /**
   * A filtered caller may name only entity indexes, their aliases and the snapshot indexes. An
   * expression with no names reaches every index, and engine syntax such as date math is not
   * classified, so both are refused.
   */
  @Test
  void aFilteredSearchNamingAnythingElseIsRefused() {
    String dateMath = "<" + COPY_TABLES + ">";
    assertAll(
        () -> assertEquals(403, searchStatus(typeDenied, ","), "query, no names"),
        () -> assertEquals(403, aggregateStatus(typeDenied, ","), "aggregate, no names"),
        () -> assertEquals(403, searchStatus(typeDenied, dateMath), "query, date math"),
        () -> assertEquals(403, aggregateStatus(typeDenied, dateMath), "aggregate, date math"),
        () -> assertEquals(200, searchStatus(typeDenied, LIVE_TABLES), "a managed name"));
  }

  private int aggregateStatus(OpenMetadataClient caller, String index) {
    int status = 200;
    try {
      String body =
          MAPPER.writeValueAsString(
              Map.of(
                  "index",
                  index,
                  "fieldName",
                  "name.keyword",
                  "fieldValue",
                  ".*",
                  "query",
                  idsFilter(),
                  "size",
                  100));
      caller.getHttpClient().executeForString(HttpMethod.POST, "/v1/search/aggregate", body);
    } catch (OpenMetadataException e) {
      status = e.getStatusCode();
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
    return status;
  }

  private void assertCountsWhatItLists(String who, OpenMetadataClient caller, int expected)
      throws Exception {
    int listed = listedByLiveSearch(caller);
    int counted = chartedTableCount(caller);
    assertEquals(expected, listed, who + ": the live search reference");
    assertEquals(listed, counted, who + ": the snapshot chart against the live search");
  }

  private int chartedTableCount(OpenMetadataClient caller) throws Exception {
    String body =
        caller.getHttpClient().executeForString(HttpMethod.GET, chartPath(TOTAL_DATA_ASSETS), null);
    return tableCount(JsonUtils.readValue(body, DataInsightCustomChartResultList.class));
  }

  private int listedTableCount(OpenMetadataClient caller) throws Exception {
    String path =
        LIST_CHART_DATA
            + "?chartNames="
            + TOTAL_DATA_ASSETS
            + "&start="
            + day
            + "&end="
            + endOfDay()
            + "&live=false&filter="
            + encode(idsFilter());
    JsonNode charts =
        MAPPER.readTree(caller.getHttpClient().executeForString(HttpMethod.GET, path, null));
    return tableCount(
        JsonUtils.readValue(
            charts.path(TOTAL_DATA_ASSETS).toString(), DataInsightCustomChartResultList.class));
  }

  /**
   * The report charts are not filtered by the caller's policy, so the ones that list entities are
   * refused to a caller whose search is filtered, and a report index outside the enum is rejected.
   */
  @Test
  void aReportChartThatListsEntitiesIsRefusedToAFilteredCaller() {
    String mostViewed = reportPath("MostViewedEntities", ENTITY_VIEW_REPORT);
    assertAll(
        () -> assertEquals(403, status(typeDenied, mostViewed), "filtered caller"),
        () -> assertNotEquals(403, status(admin, mostViewed), "admin"),
        () ->
            assertNotEquals(
                403,
                status(typeDenied, reportPath("PageViewsByEntities", ENTITY_VIEW_REPORT)),
                "filtered caller: a chart that counts"),
        () ->
            assertEquals(
                400, status(admin, reportPath("PageViewsByEntities", LIVE_TABLES)), "bad index"));
  }

  private String reportPath(String chart, String reportIndex) {
    return "/v1/analytics/dataInsights/charts/aggregate?dataInsightChartName="
        + chart
        + "&dataReportIndex="
        + reportIndex
        + "&startTs="
        + day
        + "&endTs="
        + endOfDay();
  }

  private static int status(OpenMetadataClient caller, String path) {
    int status = 200;
    try {
      caller.getHttpClient().executeForString(HttpMethod.GET, path, null);
    } catch (OpenMetadataException e) {
      status = e.getStatusCode();
    }
    return status;
  }

  private DataInsightCustomChartResultList chart(OpenMetadataClient caller) throws Exception {
    String body =
        caller.getHttpClient().executeForString(HttpMethod.GET, chartPath(TOTAL_DATA_ASSETS), null);
    return JsonUtils.readValue(body, DataInsightCustomChartResultList.class);
  }

  private int copyRows(OpenMetadataClient caller, String index) throws Exception {
    return rows(caller, index, idsFilter());
  }

  private static int rows(OpenMetadataClient caller, String index, String filter) throws Exception {
    JsonNode rows =
        MAPPER.readTree(
            caller
                .search()
                .query("*")
                .index(index)
                .queryFilter(filter)
                .size(100)
                .includeAggregations(false)
                .execute());
    return rows.path("hits").path("hits").size();
  }

  private List<DataInsightCustomChartResult> kpiRows(OpenMetadataClient caller, String kpi)
      throws Exception {
    String path = "/v1/kpi/" + kpi + "/kpiResult?startTs=" + day + "&endTs=" + endOfDay();
    String body = caller.getHttpClient().executeForString(HttpMethod.GET, path, null);
    return JsonUtils.readValue(body, DataInsightCustomChartResultList.class).getResults();
  }

  private static List<Double> counts(List<DataInsightCustomChartResult> rows) {
    return rows.stream().map(DataInsightCustomChartResult::getCount).toList();
  }

  private CreateKpiRequest kpiRequest(String name) {
    return new CreateKpiRequest()
        .withName(name)
        .withDescription("Data Insights snapshot access fixture")
        .withDataInsightChart(KPI_CHART)
        .withMetricType(KpiTargetType.NUMBER)
        .withTargetValue(1.0)
        .withStartDate(day)
        .withEndDate(endOfDay() + 30 * 86_400_000L);
  }

  /** The KPI chart grouped by entity type, so its rows carry group labels. */
  private static Object groupedByEntityType(Object details) {
    LineChart lineChart = JsonUtils.convertValue(details, LineChart.class);
    return JsonUtils.getMap(lineChart.withGroupBy(ENTITY_TYPE_FIELD));
  }

  private static void storeChartDetails(DataInsightCustomChart chart, Object details) {
    DataInsightSystemChartRepository charts =
        (DataInsightSystemChartRepository)
            Entity.getEntityRepository(Entity.DATA_INSIGHT_CUSTOM_CHART);
    chart.setChartDetails(details);
    charts.prepareInternal(chart, false);
    charts.getDao().update(chart);
    EntityRepository.invalidateCacheForEntity(
        Entity.DATA_INSIGHT_CUSTOM_CHART, chart.getId(), chart.getFullyQualifiedName());
  }

  private int chartStatus(OpenMetadataClient caller) {
    int status = 200;
    try {
      caller.getHttpClient().executeForString(HttpMethod.GET, chartPath(TOTAL_DATA_ASSETS), null);
    } catch (OpenMetadataException e) {
      status = e.getStatusCode();
    }
    return status;
  }

  private int searchStatus(OpenMetadataClient caller, String index) {
    int status = 200;
    try {
      caller
          .search()
          .query("*")
          .index(index)
          .queryFilter(idsFilter())
          .size(10)
          .includeAggregations(false)
          .execute();
    } catch (OpenMetadataException e) {
      status = e.getStatusCode();
    }
    return status;
  }

  private int listedByLiveSearch(OpenMetadataClient caller) throws Exception {
    JsonNode rows =
        MAPPER.readTree(
            caller
                .search()
                .query("*")
                .index(LIVE_TABLES)
                .queryFilter(idsFilter())
                .size(100)
                .includeAggregations(false)
                .execute());
    return rows.path("hits").path("hits").size();
  }

  private String chartPath(String chart) {
    return String.format(CHART_DATA, chart)
        + "?start="
        + day
        + "&end="
        + endOfDay()
        + "&filter="
        + encode(idsFilter());
  }

  /** The table bucket of the snapshot day; a chart with no bucket counts nothing. */
  private static int tableCount(DataInsightCustomChartResultList result) {
    return (int)
        result.getResults().stream()
            .filter(point -> Entity.TABLE.equalsIgnoreCase(point.getGroup()))
            .mapToDouble(DataInsightCustomChartResult::getCount)
            .sum();
  }

  private DataInsightCustomChart withFilter(DataInsightCustomChart chart) {
    @SuppressWarnings("unchecked")
    Map<String, Object> details = (Map<String, Object>) chart.getChartDetails();
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> metrics = (List<Map<String, Object>>) details.get("metrics");
    metrics.forEach(metric -> metric.put("filter", idsFilter()));
    return chart;
  }

  private String idsFilter() {
    Set<String> ids = new TreeSet<>(tableIds);
    if (testCaseId != null) {
      ids.add(testCaseId);
    }
    return JsonUtils.pojoToJson(
        Map.of("query", Map.of("terms", Map.of("id.keyword", List.copyOf(ids)))));
  }

  private long endOfDay() {
    return TimestampUtils.getEndOfDayTimestamp(day);
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  // ───────────────────────────── fixtures ─────────────────────────────

  private Set<String> seedTables(
      EntityReference ownerLimitedUser, String domain, String otherDomain) {
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("disvc"), ns);
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName("sc" + ns.shortPrefix(), ns, service);
    EntityReference adminRef = admin.users().getByName("admin").getEntityReference();
    Set<String> ids = new TreeSet<>();
    for (int i = 0; i < OWNED_BY_CALLER; i++) {
      ids.add(table(schema, "mine_" + i, ownerLimitedUser, false, domain));
    }
    ownedTableFqn = lastTableFqn;
    for (int i = 0; i < OWNED_BY_ADMIN; i++) {
      ids.add(table(schema, "admins_" + i, adminRef, false, otherDomain));
    }
    ids.add(table(schema, "nobody_0", null, false, null));
    ids.add(table(schema, "nobody_pii", null, true, null));
    Awaitility.await("seeded tables are in the live index")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(ids.size(), listedByLiveSearchAsAdmin(ids)));
    return ids;
  }

  private int listedByLiveSearchAsAdmin(Set<String> ids) throws Exception {
    tableIds = ids;
    return listedByLiveSearch(admin);
  }

  private String table(
      DatabaseSchema schema, String name, EntityReference owner, boolean pii, String domain) {
    CreateTable create =
        new CreateTable()
            .withName(ns.shortPrefix(name))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withOwners(owner == null ? null : List.of(owner))
            .withDomains(domain == null ? null : List.of(domain))
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
    if (pii) {
      create.withTags(
          List.of(
              new TagLabel()
                  .withTagFQN(PII)
                  .withSource(TagLabel.TagSource.CLASSIFICATION)
                  .withLabelType(TagLabel.LabelType.MANUAL)
                  .withState(TagLabel.State.CONFIRMED)));
    }
    Table table = admin.tables().create(create);
    lastTableFqn = table.getFullyQualifiedName();
    return table.getId().toString();
  }

  /** A test case on the last seeded table, which has no domain. */
  private String testCase(String name) {
    return testCaseOn(lastTableFqn, name).getId().toString();
  }

  /** A test case on the {@code id} column of {@code tableFqn}. */
  private TestCase testCaseOn(String tableFqn, String name) {
    TestCase created =
        admin
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(name)
                    .withEntityLink("<#E::table::" + tableFqn + "::columns::id>")
                    .withTestDefinition("columnValuesToBeNotNull"));
    cleanup.push(
        () -> admin.testCases().delete(created.getId().toString(), Map.of("hardDelete", "true")));
    return created;
  }

  private String domain(String name) {
    Domain created =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Data Insights snapshot access fixture"));
    cleanup.push(
        () -> admin.domains().delete(created.getId().toString(), Map.of("hardDelete", "true")));
    return created.getFullyQualifiedName();
  }

  /** A user holding the shipped {@code DomainOnlyAccessRole}, in {@code domain}. */
  private User domainOnlyUser(String name, String domain) {
    Role domainOnlyRole = admin.roles().getByName(DOMAIN_ONLY_ROLE);
    return created(
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.openmetadata.org")
            .withDomains(List.of(domain))
            .withRoles(List.of(domainOnlyRole.getId())));
  }

  /** Snapshots tables and, with them, test cases. */
  private void snapshotTables() throws Exception {
    DataInsightsSearchInterface insights = searchInterface();
    List<String> streams = new ArrayList<>();
    for (String entityType : List.of(Entity.TABLE, Entity.TEST_CASE)) {
      String stream = DataInsightsApp.getDataStreamName(repository.getClusterAlias(), entityType);
      if (!insights.dataAssetDataStreamExists(stream)) {
        insights.createDataAssetsDataStream(
            stream, entityType, repository.getIndexMapping(entityType), "en", 90);
      }
      streams.add(stream);
    }
    DataAssetsWorkflow workflow =
        new DataAssetsWorkflow(
            new DataAssetsConfig().withEntities(Set.of(Entity.TABLE)),
            day + 1000,
            100,
            Optional.empty(),
            Set.of(Entity.TABLE, Entity.TEST_CASE),
            Entity.getCollectionDAO(),
            repository,
            insights);
    workflow.process();
    assertFalse(
        workflow.getWorkflowStats().hasFailed(), JsonUtils.pojoToJson(workflow.getWorkflowStats()));
    for (String stream : streams) {
      SearchClient.RawSearchResponse refreshed =
          search.rawSearchRequest("POST", "/" + stream + "/_refresh", null);
      assertTrue(refreshed.statusCode() < 300, refreshed.body());
    }
  }

  private DataInsightsSearchInterface searchInterface() {
    return repository.getSearchType() == ElasticSearchConfiguration.SearchType.ELASTICSEARCH
        ? new ElasticSearchDataInsightsClient(
            (Rest5Client) search.getLowLevelClient(), repository.getClusterAlias())
        : new OpenSearchDataInsightsClient(
            search.getHighLevelClient(), repository.getClusterAlias());
  }

  private static Rule deny(String condition) {
    return new Rule()
        .withName("deny_tables")
        .withResources(List.of(Entity.TABLE))
        .withOperations(List.of(MetadataOperation.ALL))
        .withEffect(Rule.Effect.DENY)
        .withCondition(condition);
  }

  private Role role(String name, Rule rule) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(name + "_policy")
                    .withDescription("Data Insights snapshot access fixture")
                    .withRules(List.of(rule)));
    cleanup.push(() -> admin.policies().delete(policy.getId().toString()));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(name + "_role")
                    .withDescription("Data Insights snapshot access fixture")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    cleanup.push(() -> admin.roles().delete(role.getId().toString()));
    return role;
  }

  private User user(String name, Role role) {
    CreateUser create =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.openmetadata.org")
            .withRoles(role == null ? null : List.of(role.getId()));
    return created(create);
  }

  private User created(CreateUser create) {
    User user = admin.users().create(create);
    cleanup.push(() -> admin.users().delete(user.getId().toString(), Map.of("hardDelete", "true")));
    return user;
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  /** A bot client, judged by its own {@code role}, or acting as {@code impersonated}. */
  private OpenMetadataClient botClient(String name, Role role, User impersonated) {
    User botUser =
        created(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.openmetadata.org")
                .withIsBot(true)
                .withRoles(role == null ? null : List.of(role.getId()))
                .withAuthenticationMechanism(
                    new AuthenticationMechanism()
                        .withAuthType(AuthenticationMechanism.AuthType.JWT)
                        .withConfig(
                            new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
    var created =
        admin
            .bots()
            .create(
                new CreateBot()
                    .withName(name + "_bot")
                    .withBotUser(botUser.getName())
                    .withAllowImpersonation(impersonated != null));
    cleanup.push(
        () -> admin.bots().delete(created.getId().toString(), Map.of("hardDelete", "true")));
    String token = admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven).getJWTToken();
    OpenMetadataConfig.Builder config =
        OpenMetadataConfig.builder().serverUrl(SdkClients.baseUrl()).accessToken(token);
    if (impersonated != null) {
      config.header("X-Impersonate-User", impersonated.getName());
    }
    return new OpenMetadataClient(config.build());
  }
}
