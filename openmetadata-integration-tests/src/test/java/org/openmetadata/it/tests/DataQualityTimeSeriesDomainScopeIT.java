package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.tests.type.Severity;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test case results and incidents are scoped like the test cases they belong to (#38979). The
 * caller is the issue's {@code user_a}: a member of a group team whose default roles are
 * DataConsumer and DomainOnlyAccessRole and whose domain is the only one the member has. Such a
 * member is refused the other domain's test case, so its result text and its incidents must not
 * reach them through a listing either.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
public class DataQualityTimeSeriesDomainScopeIT {

  private static final Logger LOG =
      LoggerFactory.getLogger(DataQualityTimeSeriesDomainScopeIT.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String RESULT_SEARCH_LIST_PATH =
      "/v1/dataQuality/testCases/testCaseResults/search/list";
  private static final String RESULT_SEARCH_LATEST_PATH =
      "/v1/dataQuality/testCases/testCaseResults/search/latest";
  private static final String INCIDENT_LIST_PATH =
      "/v1/dataQuality/testCases/testCaseIncidentStatus";
  private static final String INCIDENT_GROUPS_PATH = INCIDENT_LIST_PATH + "/incidentGroups";
  private static final Column ID_COLUMN =
      new Column().withName("id").withDataType(ColumnDataType.INT);
  private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(120);
  private static final long WINDOW_SLACK_MS = 1_000;
  private static final int PAGE_SIZE = 1000;
  // Puts a result after every other one in the shared index, so it is the newest of them all.
  private static final long FUTURE_MS = Duration.ofDays(3650).toMillis();

  private record DomainCase(Domain domain, Table table, TestCase testCase, String resultText) {}

  private record CaseScope(DatabaseSchema schema, String testDefinition) {}

  /** {@code createdFrom} and {@code createdTo} narrow the time window for unfiltered assertions. */
  private record Fixture(
      DomainCase own,
      DomainCase foreign,
      OpenMetadataClient member,
      long createdFrom,
      long createdTo) {}

  /** The issue's setup turns search access control on; the result search listing runs under it. */
  @Test
  void resultSearchListLeavesOutResultsOfAnotherDomain(final TestNamespace ns) throws Exception {
    assertResultSearchListLeavesOutAnotherDomain(ns, true);
  }

  /**
   * With search access control off, its default, the search returns and counts every domain's
   * results, so only the row check keeps the other domain's out of the page and its total.
   */
  @Test
  void resultSearchListLeavesOutResultsOfAnotherDomainWithSearchAccessControlOff(
      final TestNamespace ns) throws Exception {
    assertResultSearchListLeavesOutAnotherDomain(ns, false);
  }

  private void assertResultSearchListLeavesOutAnotherDomain(
      final TestNamespace ns, final boolean searchAccessControl) throws Exception {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try (final AutoCloseable restoreSearchAccess =
        setSearchAccessControl(admin, searchAccessControl)) {
      final Fixture fixture = createFixture(admin, ns.shortPrefix(), cleanup);
      awaitResultsIndexed(admin, fixture);
      assertUnscopedResults(fixture);
      for (final boolean latest : List.of(false, true)) {
        assertScopedResultCounts(fixture, latest);
        assertReadableResultPages(fixture, latest);
      }
    } finally {
      drain(cleanup);
    }
  }

  private void assertUnscopedResults(final Fixture fixture) {
    final Set<String> results = listedResultTexts(fixture.member(), resultWindow(fixture));
    assertTrue(results.contains(fixture.own().resultText()), "Own-domain result is listed");
    assertFalse(
        results.contains(fixture.foreign().resultText()), "Other domain's result is omitted");
  }

  private void assertScopedResultCounts(final Fixture fixture, final boolean latest) {
    final Set<String> own = listedResultTexts(fixture.member(), byTable(fixture.own(), latest));
    final JsonNode foreign =
        listPage(fixture.member(), RESULT_SEARCH_LIST_PATH, byTable(fixture.foreign(), latest));
    final JsonNode both =
        listPage(fixture.member(), RESULT_SEARCH_LIST_PATH, bySchema(fixture, latest));
    assertAll(
        "Result rows and counts agree when latest=" + latest,
        () -> assertEquals(Set.of(fixture.own().resultText()), own),
        () -> assertTrue(resultTexts(foreign).isEmpty()),
        () -> assertEquals(0, total(foreign)),
        () -> assertEquals(1, total(both)));
  }

  private void assertReadableResultPages(final Fixture fixture, final boolean latest) {
    final Map<String, String> scope = new HashMap<>(bySchema(fixture, latest));
    scope.put("fields", "testCase,testDefinition");
    final JsonNode firstPage = readPage(fixture.member(), RESULT_SEARCH_LIST_PATH, scope, 1);
    assertEquals(Set.of(fixture.own().resultText()), resultTexts(firstPage));
    assertEquals(1, total(firstPage));
    final JsonNode firstRow = firstPage.path("data").get(0);
    assertEquals(
        fixture.own().testCase().getFullyQualifiedName(),
        firstRow.path("testCase").path("fullyQualifiedName").asText());
    assertEquals(
        fixture.own().testCase().getTestDefinition().getFullyQualifiedName(),
        firstRow.path("testDefinition").path("fullyQualifiedName").asText());

    scope.put("offset", "1");
    final JsonNode nextPage = readPage(fixture.member(), RESULT_SEARCH_LIST_PATH, scope, 1);
    assertTrue(nextPage.path("data").isEmpty());
    assertEquals(1, total(nextPage));

    final JsonNode unlimitedOrCount =
        readPage(fixture.member(), RESULT_SEARCH_LIST_PATH, bySchema(fixture, latest), 0);
    assertEquals(1, total(unlimitedOrCount));
    assertEquals(
        latest ? Set.of(fixture.own().resultText()) : Set.of(), resultTexts(unlimitedOrCount));
  }

  /** Called with no filter, the latest result is the newest one in the index, of any domain. */
  @Test
  void latestResultSearchLeavesOutResultsOfAnotherDomain(final TestNamespace ns) throws Exception {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try (final AutoCloseable restoreSearchAccess = setSearchAccessControl(admin, true)) {
      final Fixture fixture = createFixture(admin, ns.shortPrefix(), cleanup);
      final String newestText = createNewestResult(admin, fixture.foreign(), cleanup);
      assertEquals(
          fixture.own().resultText(),
          latestResultText(fixture.member(), byTestCase(fixture.own())));
      assertNotEquals(newestText, latestResultText(fixture.member(), Map.of()));
    } finally {
      drain(cleanup);
    }
  }

  private String createNewestResult(
      final OpenMetadataClient admin, final DomainCase domainCase, final Deque<Runnable> cleanup) {
    final String newestText = domainCase.resultText() + " newest";
    final String fqn = domainCase.testCase().getFullyQualifiedName();
    final long newestTimestamp = System.currentTimeMillis() + FUTURE_MS;
    addResult(admin, domainCase.testCase(), newestTimestamp, newestText);
    cleanup.push(() -> admin.testCaseResults().delete(fqn, newestTimestamp));
    Awaitility.await("the other domain's newest result is indexed")
        .atMost(SEARCH_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(newestText, latestResultText(admin, Map.of())));
    return newestText;
  }

  /** The incident listings read the database, so search settings are left as they are. */
  @Test
  void incidentListingLeavesOutIncidentsOfAnotherDomain(final TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture fixture =
          acknowledgeIncidents(admin, createFixture(admin, ns.shortPrefix(), cleanup));
      for (final boolean latest : List.of(false, true)) {
        assertReadableIncidentPages(fixture, latest);
        assertIncidentDomainScope(admin, fixture, latest);
      }
      assertIncidentHistoryScope(admin, fixture);
    } finally {
      drain(cleanup);
    }
  }

  /**
   * The Incident Manager's groups count incidents in SQL, so the count is scoped there to what the
   * member may read (#40786): the definition both test cases share counts only the member's
   * incident, which is what its drill-down lists, and the other domain's table makes no group.
   */
  @Test
  void incidentGroupsCountOnlyIncidentsTheMemberMayRead(final TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture fixture = createFixture(admin, ns.shortPrefix(), cleanup);
      final EntityReference definition = fixture.own().testCase().getTestDefinition();
      final Map<String, String> definitionGroup =
          Map.of("groupBy", "testDefinition", "group", definition.getId().toString());
      final JsonNode adminGroup = soleGroup(readGroups(admin, definitionGroup));
      final JsonNode memberGroup = soleGroup(readGroups(fixture.member(), definitionGroup));
      final JsonNode drillDown =
          listIncidents(
              fixture.member(),
              fixture,
              Map.of("testDefinition", definition.getFullyQualifiedName()),
              true);
      final JsonNode foreignTable =
          readGroups(
              fixture.member(),
              Map.of(
                  "groupBy", "table", "group", fixture.foreign().table().getFullyQualifiedName()));
      final JsonNode foreignDomain =
          readGroups(
              fixture.member(),
              Map.of(
                  "groupBy",
                  "table",
                  "domain",
                  fixture.foreign().domain().getFullyQualifiedName()));
      final JsonNode trend = memberGroup.path("trend");
      assertAll(
          "Incident groups count only the member's incidents",
          () -> assertEquals(2, adminGroup.path("incidentCount").asInt()),
          () -> assertEquals(1, memberGroup.path("incidentCount").asInt()),
          () -> assertEquals(total(drillDown), memberGroup.path("incidentCount").asInt()),
          () ->
              assertEquals(
                  Set.of(fixture.own().table().getFullyQualifiedName()),
                  referenceFqns(memberGroup.path("tables"))),
          () -> assertEquals(1, trend.path(trend.size() - 1).asInt()),
          () -> assertTrue(foreignTable.path("data").isEmpty()),
          () -> assertEquals(0, total(foreignTable)),
          () -> assertTrue(foreignDomain.path("data").isEmpty()));
    } finally {
      drain(cleanup);
    }
  }

  private JsonNode readGroups(final OpenMetadataClient client, final Map<String, String> scope) {
    return readPage(client, INCIDENT_GROUPS_PATH, scope, PAGE_SIZE);
  }

  private static JsonNode soleGroup(final JsonNode page) {
    assertEquals(1, page.path("data").size(), "one group: " + page.path("data"));
    return page.path("data").get(0);
  }

  private static Set<String> referenceFqns(final JsonNode references) {
    final Set<String> fqns = new HashSet<>();
    for (final JsonNode reference : references) {
      fqns.add(reference.path("fullyQualifiedName").asText());
    }
    return fqns;
  }

  /**
   * An orphaned incident inside the scanned window must not fail scoped listings or limit=0 counts,
   * and leaving it in place as an unreadable slot must keep cursor offsets aligned across pages.
   */
  @Test
  void incidentListingSkipsOrphanedIncidentWithoutBreakingPaging(final TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture base =
          acknowledgeIncidents(admin, createFixture(admin, ns.shortPrefix(), cleanup));
      final Fixture fixture = createOrphanedIncident(admin, ns.shortPrefix(), base, cleanup);
      for (final boolean latest : List.of(false, true)) {
        final String testDefinition =
            fixture.own().testCase().getTestDefinition().getFullyQualifiedName();
        final Map<String, String> params =
            incidentParams(fixture, Map.of("testDefinition", testDefinition), latest);
        final JsonNode countOnly = readPage(fixture.member(), INCIDENT_LIST_PATH, params, 0);
        assertEquals(latest ? 1 : 2, total(countOnly));
        assertTrue(countOnly.path("data").isEmpty());
        assertReadableIncidentPages(fixture, latest);
      }
    } finally {
      drain(cleanup);
    }
  }

  private Fixture createOrphanedIncident(
      final OpenMetadataClient admin,
      final String prefix,
      final Fixture fixture,
      final Deque<Runnable> cleanup) {
    final TestCase orphanCase =
        admin
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(prefix + "_orphan_tc")
                    .withEntityLink(
                        "<#E::table::"
                            + fixture.own().table().getFullyQualifiedName()
                            + "::columns::id>")
                    .withTestDefinition(
                        fixture.own().testCase().getTestDefinition().getFullyQualifiedName()));
    final TestCaseResolutionStatus orphan =
        admin
            .testCaseResolutionStatuses()
            .create(
                new CreateTestCaseResolutionStatus()
                    .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
                    .withTestCaseReference(orphanCase.getFullyQualifiedName())
                    .withSeverity(Severity.Severity2));
    final UUID orphanId = orphan.getId();
    cleanup.push(() -> deleteIncidentRow(orphanId));
    deleteTestCaseEdge(orphanId);
    return new Fixture(
        fixture.own(),
        fixture.foreign(),
        fixture.member(),
        fixture.createdFrom(),
        System.currentTimeMillis());
  }

  /** Deleting a test case also deletes its incidents, so only SQL can leave one without its case. */
  private static void deleteTestCaseEdge(final UUID incidentId) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                assertEquals(
                    1,
                    handle
                        .createUpdate(
                            "DELETE FROM entity_relationship WHERE toId = :id AND toEntity = :type"
                                + " AND relation = :relation AND fromEntity = :parentType")
                        .bind("id", incidentId.toString())
                        .bind("type", Entity.TEST_CASE_RESOLUTION_STATUS)
                        .bind("relation", Relationship.PARENT_OF.ordinal())
                        .bind("parentType", Entity.TEST_CASE)
                        .execute()));
  }

  private static void deleteIncidentRow(final UUID incidentId) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "DELETE FROM test_case_resolution_status_time_series WHERE id = :id")
                    .bind("id", incidentId.toString())
                    .execute());
  }

  private Fixture acknowledgeIncidents(final OpenMetadataClient admin, final Fixture fixture) {
    acknowledgeIncident(admin, fixture.own().testCase().getFullyQualifiedName());
    acknowledgeIncident(admin, fixture.foreign().testCase().getFullyQualifiedName());
    return new Fixture(
        fixture.own(),
        fixture.foreign(),
        fixture.member(),
        fixture.createdFrom(),
        System.currentTimeMillis());
  }

  private void assertIncidentDomainScope(
      final OpenMetadataClient admin, final Fixture fixture, final boolean latest) {
    final String ownFqn = fixture.own().testCase().getFullyQualifiedName();
    final String foreignFqn = fixture.foreign().testCase().getFullyQualifiedName();
    final Set<String> adminRows =
        incidentFqns(listIncidents(admin, fixture, byDomain(fixture.foreign()), latest));
    final Set<String> unscoped =
        incidentFqns(listIncidents(fixture.member(), fixture, Map.of(), latest));
    final Set<String> own =
        incidentFqns(listIncidents(fixture.member(), fixture, byDomain(fixture.own()), latest));
    final JsonNode foreign =
        listIncidents(fixture.member(), fixture, byDomain(fixture.foreign()), latest);
    assertAll(
        "Incident rows and counts agree when latest=" + latest,
        () -> assertTrue(adminRows.contains(foreignFqn)),
        () -> assertTrue(unscoped.contains(ownFqn)),
        () -> assertFalse(unscoped.contains(foreignFqn)),
        () -> assertEquals(Set.of(ownFqn), own),
        () -> assertTrue(incidentFqns(foreign).isEmpty()),
        () -> assertEquals(0, total(foreign)));
  }

  private void assertIncidentHistoryScope(final OpenMetadataClient admin, final Fixture fixture) {
    assertFalse(
        incidentHistory(fixture.member(), stateIdOf(admin, fixture, fixture.own())).isEmpty(),
        "The own-domain incident's history is listed");
    final JsonNode foreign =
        historyPage(fixture.member(), stateIdOf(admin, fixture, fixture.foreign()), 1);
    assertAll(
        "The other domain's history has an empty page",
        () -> assertTrue(foreign.path("data").isEmpty()),
        () -> assertEquals(0, total(foreign)),
        () -> assertNull(foreign.path("paging").path("after").asText(null)));
  }

  private void assertReadableIncidentPages(final Fixture fixture, final boolean latest) {
    final String testDefinition =
        fixture.own().testCase().getTestDefinition().getFullyQualifiedName();
    // The fixture's definition keeps counts stable while other tests create readable incidents.
    final Map<String, String> params =
        incidentParams(fixture, Map.of("testDefinition", testDefinition), latest);
    final JsonNode firstPage = readPage(fixture.member(), INCIDENT_LIST_PATH, params, 1);
    final String ownFqn = fixture.own().testCase().getFullyQualifiedName();
    assertEquals(Set.of(ownFqn), incidentFqns(firstPage));
    assertEquals(latest ? 1 : 2, total(firstPage));
    final String nextCursor = firstPage.path("paging").path("after").asText(null);
    if (latest) {
      assertNull(nextCursor);
    } else {
      assertNotNull(nextCursor);
      assertSecondIncidentPage(fixture, params, firstPage, nextCursor);
    }
  }

  private void assertSecondIncidentPage(
      final Fixture fixture,
      final Map<String, String> params,
      final JsonNode firstPage,
      final String nextCursor) {
    params.put("page", "2");
    final JsonNode secondPage = readPage(fixture.member(), INCIDENT_LIST_PATH, params, 1);
    assertEquals(incidentFqns(firstPage), incidentFqns(secondPage));
    assertNotEquals(firstPage.path("data"), secondPage.path("data"));
    assertEquals(2, total(secondPage));
    assertNull(secondPage.path("paging").path("after").asText(null));

    params.remove("page");
    params.put("offset", nextCursor);
    final JsonNode nextPage = readPage(fixture.member(), INCIDENT_LIST_PATH, params, 1);
    assertEquals(secondPage.path("data"), nextPage.path("data"));
    assertEquals(total(secondPage), total(nextPage));
  }

  private void acknowledgeIncident(final OpenMetadataClient admin, final String testCaseFqn) {
    admin
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Ack)
                .withTestCaseReference(testCaseFqn));
  }

  private Fixture createFixture(
      final OpenMetadataClient admin, final String prefix, final Deque<Runnable> cleanup) {
    final long createdFrom = System.currentTimeMillis();
    final TestDefinition definition = createTestDefinition(admin, prefix, cleanup);
    final DatabaseSchema schema = createShortNamedSchema(admin, prefix, cleanup);
    final CaseScope scope = new CaseScope(schema, definition.getFullyQualifiedName());
    final DomainCase own = createDomainCase(admin, prefix + "_a", scope, cleanup, createdFrom + 1);
    final DomainCase foreign =
        createDomainCase(admin, prefix + "_b", scope, cleanup, createdFrom + 2);
    final OpenMetadataClient member = createTeamMember(admin, prefix + "_a", own.domain(), cleanup);
    return new Fixture(own, foreign, member, createdFrom, System.currentTimeMillis());
  }

  private TestDefinition createTestDefinition(
      final OpenMetadataClient admin, final String prefix, final Deque<Runnable> cleanup) {
    final TestDefinition definition =
        admin
            .testDefinitions()
            .create(
                new CreateTestDefinition()
                    .withName(prefix + "_definition")
                    .withDescription("DQ time series domain scope")
                    .withEntityType(TestDefinitionEntityType.COLUMN)
                    .withTestPlatforms(List.of(TestPlatform.OPEN_METADATA)));
    cleanup.push(
        () ->
            admin
                .testDefinitions()
                .delete(definition.getId().toString(), Map.of("hardDelete", "true")));
    return definition;
  }

  /** A domain with one table in it, and a test case on that table with a result and an incident. */
  private DomainCase createDomainCase(
      final OpenMetadataClient admin,
      final String name,
      final CaseScope scope,
      final Deque<Runnable> cleanup,
      final long resultTimestamp) {
    final Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name + "_domain")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("DQ time series domain scope"));
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    final Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(name + "_tbl")
                    .withDatabaseSchema(scope.schema().getFullyQualifiedName())
                    .withColumns(List.of(ID_COLUMN))
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    final TestCase testCase =
        admin
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(name + "_tc")
                    .withEntityLink(
                        "<#E::table::" + table.getFullyQualifiedName() + "::columns::id>")
                    .withTestDefinition(scope.testDefinition()));
    final String resultText = name + " result text";
    addResult(admin, testCase, resultTimestamp, resultText);
    admin
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withSeverity(Severity.Severity2));
    return new DomainCase(domain, table, testCase, resultText);
  }

  /** The issue's user_a: in a group team with the team's domain and its default roles. */
  private OpenMetadataClient createTeamMember(
      final OpenMetadataClient admin,
      final String name,
      final Domain domain,
      final Deque<Runnable> cleanup) {
    final Role dataConsumer = admin.roles().getByName("DataConsumer");
    final Role domainOnly = admin.roles().getByName("DomainOnlyAccessRole");
    final Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(name + "_team")
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withDefaultRoles(List.of(dataConsumer.getId(), domainOnly.getId())));
    cleanup.push(() -> admin.teams().delete(team.getId().toString(), Map.of("hardDelete", "true")));
    final String email = name + "_user@test.openmetadata.org";
    final User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name + "_user")
                    .withEmail(email)
                    .withTeams(List.of(team.getId())));
    cleanup.push(() -> admin.users().delete(user.getId()));
    return SdkClients.createClient(email, email, new String[] {});
  }

  /**
   * Creating a test case creates a test suite named after the table's FQN, so the service,
   * database and schema get short names to keep that name inside its column.
   */
  private DatabaseSchema createShortNamedSchema(
      final OpenMetadataClient admin, final String prefix, final Deque<Runnable> cleanup) {
    final DatabaseService service =
        admin
            .databaseServices()
            .create(
                new CreateDatabaseService()
                    .withName(prefix + "_svc")
                    .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
                    .withConnection(
                        new DatabaseConnection()
                            .withConfig(
                                new MysqlConnection()
                                    .withHostPort("localhost:3306")
                                    .withUsername("test")
                                    .withAuthType(new basicAuth().withPassword("test")))));
    cleanup.push(
        () ->
            admin
                .databaseServices()
                .delete(
                    service.getId().toString(), Map.of("recursive", "true", "hardDelete", "true")));
    final Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(prefix + "_db")
                    .withService(service.getFullyQualifiedName()));
    cleanup.push(
        () ->
            admin
                .databases()
                .delete(
                    database.getId().toString(),
                    Map.of("recursive", "true", "hardDelete", "true")));
    return admin
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(prefix + "_sch")
                .withDatabase(database.getFullyQualifiedName()));
  }

  private void addResult(
      final OpenMetadataClient admin,
      final TestCase testCase,
      final long timestamp,
      final String text) {
    admin
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(timestamp)
                .withTestCaseStatus(TestCaseStatus.Success)
                .withResult(text));
  }

  /** Waits until the admin can find both results, so a missing row is never an indexing delay. */
  private void awaitResultsIndexed(final OpenMetadataClient admin, final Fixture fixture) {
    Awaitility.await("results of both domains are indexed")
        .atMost(SEARCH_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              for (final DomainCase domainCase : List.of(fixture.own(), fixture.foreign())) {
                assertTrue(
                    listedResultTexts(admin, byTable(domainCase, false))
                        .contains(domainCase.resultText()),
                    "admin lists " + domainCase.resultText());
              }
            });
  }

  private static Map<String, String> byTable(final DomainCase domainCase, final boolean latest) {
    return Map.of(
        "entityFQN", domainCase.table().getFullyQualifiedName(), "latest", String.valueOf(latest));
  }

  private static Map<String, String> byTestCase(final DomainCase domainCase) {
    return Map.of("testCaseFQN", domainCase.testCase().getFullyQualifiedName());
  }

  /** Both domains' tables are in the fixture's one schema. */
  private static Map<String, String> bySchema(final Fixture fixture, final boolean latest) {
    return Map.of(
        "entityFQN",
        fixture.own().table().getDatabaseSchema().getFullyQualifiedName(),
        "latest",
        String.valueOf(latest));
  }

  private static Map<String, String> byDomain(final DomainCase domainCase) {
    return Map.of("domain", domainCase.domain().getFullyQualifiedName());
  }

  private static Map<String, String> resultWindow(final Fixture fixture) {
    return Map.of(
        "startTimestamp",
        String.valueOf(fixture.createdFrom()),
        "endTimestamp",
        String.valueOf(fixture.createdTo() + WINDOW_SLACK_MS));
  }

  private Set<String> listedResultTexts(
      final OpenMetadataClient client, final Map<String, String> scope) {
    return resultTexts(listPage(client, RESULT_SEARCH_LIST_PATH, scope));
  }

  private static Set<String> resultTexts(final JsonNode page) {
    final Set<String> texts = new HashSet<>();
    for (final JsonNode result : page.path("data")) {
      texts.add(result.path("result").asText());
    }
    return texts;
  }

  private String latestResultText(
      final OpenMetadataClient client, final Map<String, String> scope) {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                RESULT_SEARCH_LATEST_PATH,
                null,
                RequestOptions.builder().queryParams(scope).build());
    return response == null || response.isBlank()
        ? null
        : readTree(response).path("result").asText(null);
  }

  private JsonNode listIncidents(
      final OpenMetadataClient client,
      final Fixture fixture,
      final Map<String, String> scope,
      final boolean latest) {
    return listPage(client, INCIDENT_LIST_PATH, incidentParams(fixture, scope, latest));
  }

  private static Map<String, String> incidentParams(
      final Fixture fixture, final Map<String, String> scope, final boolean latest) {
    final Map<String, String> params = new HashMap<>(scope);
    params.put("startTs", String.valueOf(fixture.createdFrom()));
    params.put("endTs", String.valueOf(fixture.createdTo() + WINDOW_SLACK_MS));
    params.put("latest", String.valueOf(latest));
    return params;
  }

  private static Set<String> incidentFqns(final JsonNode page) {
    final Set<String> fqns = new HashSet<>();
    for (final JsonNode incident : page.path("data")) {
      fqns.add(incident.path("testCaseReference").path("fullyQualifiedName").asText());
    }
    return fqns;
  }

  private String stateIdOf(
      final OpenMetadataClient admin, final Fixture fixture, final DomainCase domainCase) {
    final String fqn = domainCase.testCase().getFullyQualifiedName();
    String stateId = null;
    for (final JsonNode incident :
        listIncidents(admin, fixture, byDomain(domainCase), false).path("data")) {
      if (fqn.equals(incident.path("testCaseReference").path("fullyQualifiedName").asText())) {
        stateId = incident.path("stateId").asText();
      }
    }
    assertNotNull(stateId, "admin lists an incident of " + fqn);
    return stateId;
  }

  private List<JsonNode> incidentHistory(final OpenMetadataClient client, final String stateId) {
    final List<JsonNode> records = new ArrayList<>();
    historyPage(client, stateId, null).path("data").forEach(records::add);
    return records;
  }

  private JsonNode historyPage(
      final OpenMetadataClient client, final String stateId, final Integer limit) {
    final RequestOptions.Builder options = RequestOptions.builder();
    if (limit != null) {
      options.queryParam("limit", String.valueOf(limit));
    }
    return readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, INCIDENT_LIST_PATH + "/stateId/" + stateId, null, options.build()));
  }

  /** The page's total; a page that does not report one fails, rather than counting as zero. */
  private static int total(final JsonNode page) {
    final JsonNode total = page.path("paging").path("total");
    assertTrue(total.isInt(), "the page reports a total: " + page.path("paging"));
    return total.asInt();
  }

  /** A page of a listing; it must hold every row in scope, or a missing row would prove nothing. */
  private JsonNode listPage(
      final OpenMetadataClient client, final String path, final Map<String, String> scope) {
    final JsonNode page = readPage(client, path, scope, PAGE_SIZE);
    assertTrue(
        page.path("paging").path("total").asInt() <= PAGE_SIZE,
        "every row in scope fits one page of " + path + ": " + page.path("paging"));
    return page;
  }

  private JsonNode readPage(
      final OpenMetadataClient client,
      final String path,
      final Map<String, String> scope,
      final int limit) {
    final RequestOptions options =
        RequestOptions.builder()
            .queryParam("limit", String.valueOf(limit))
            .queryParams(scope)
            .build();
    return readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null, options));
  }

  private static JsonNode readTree(final String json) {
    try {
      return MAPPER.readTree(json);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Unreadable response: " + json, e);
    }
  }

  private AutoCloseable setSearchAccessControl(
      final OpenMetadataClient admin, final boolean enabled) {
    final boolean previous =
        RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, enabled);
    return () ->
        RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, previous);
  }

  private static void drain(final Deque<Runnable> cleanup) {
    while (!cleanup.isEmpty()) {
      try {
        cleanup.pop().run();
      } catch (RuntimeException e) {
        LOG.warn("Could not clean up a domain-scoped listing test fixture", e);
      }
    }
  }
}
