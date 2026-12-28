package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Both incident listings can return the caller's permissions on each row's test case in
 * {@code entityPermissions}, keyed by test case id, so the Incident Manager gates its row actions
 * without one permission request per row. Each entry must be exactly what {@code GET
 * /v1/permissions/testCase/{id}} answers the same caller.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class IncidentListPermissionsIT {

  private static final String INCIDENT_LISTING_PATH =
      "/v1/dataQuality/testCases/testCaseIncidentStatus";
  private static final String INCIDENT_SEARCH_PATH = INCIDENT_LISTING_PATH + "/search/list";
  private static final TypeReference<ResultList<TestCaseResolutionStatus>> INCIDENT_PAGE =
      new TypeReference<>() {};
  private static final String INCLUDE_PERMISSIONS = "includePermissions";
  private static final String ORIGIN_ENTITY_FQN = "originEntityFQN";
  private static final String ID_COLUMN = "id";
  private static final long RANGE_END_SLACK_MS = 60_000;

  private record Fixture(Table ownedTable, TestCase tableCase, TestCase columnCase) {}

  @Test
  void cursorListing_returnsEachRowsTestCasePermissionsOnlyWhenAsked(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Fixture fixture = createFixture(ns, "fx", List.of());
    Map<String, String> scope = originOf(fixture);

    ResultList<TestCaseResolutionStatus> page = listIncidents(admin, withPermissions(scope));

    assertEquals(3, page.getData().size(), "two records of the table case, one of the column case");
    assertEntriesMatchPerTestCaseAnswers(
        admin, page, Set.of(fixture.tableCase(), fixture.columnCase()));
    assertNull(
        listIncidents(admin, scope).getEntityPermissions(),
        "the listing carries no permissions unless asked");
  }

  @Test
  void cursorListing_evaluatesEachTestCaseForTheCaller(TestNamespace ns) {
    User owner =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("st"), Entity.TEST_CASE, MetadataOperation.EDIT_STATUS, "!isOwner()");
    OpenMetadataClient ownerClient = clientFor(owner);
    Fixture owned = createFixture(ns, "own", List.of(owner.getEntityReference()));
    Fixture other = createFixture(ns, "oth", List.of());

    ResultList<TestCaseResolutionStatus> ownedPage =
        listIncidents(ownerClient, withPermissions(originOf(owned)));
    ResultList<TestCaseResolutionStatus> otherPage =
        listIncidents(ownerClient, withPermissions(originOf(other)));

    assertEntriesMatchPerTestCaseAnswers(
        ownerClient, ownedPage, Set.of(owned.tableCase(), owned.columnCase()));
    assertEntriesMatchPerTestCaseAnswers(
        ownerClient, otherPage, Set.of(other.tableCase(), other.columnCase()));
    assertEquals(
        Permission.Access.ALLOW,
        accessOf(ownedPage, owned.tableCase(), MetadataOperation.EDIT_STATUS),
        "the owner manages incidents of its own test case");
    assertEquals(
        Permission.Access.DENY,
        accessOf(otherPage, other.tableCase(), MetadataOperation.EDIT_STATUS),
        "but not of a test case it does not own");
  }

  @Test
  void searchListing_returnsEachRowsTestCasePermissionsOnlyWhenAsked(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Fixture fixture = createFixture(ns, "fx", List.of());
    Map<String, String> scope =
        params(ORIGIN_ENTITY_FQN, fixture.ownedTable().getFullyQualifiedName(), "latest", "true");

    ResultList<TestCaseResolutionStatus> page =
        await()
            .atMost(Duration.ofSeconds(60))
            .until(
                () -> searchIncidents(admin, withPermissions(scope)),
                listed -> listed.getData().size() == 2);

    assertEntriesMatchPerTestCaseAnswers(
        admin, page, Set.of(fixture.tableCase(), fixture.columnCase()));
    assertNull(
        searchIncidents(admin, scope).getEntityPermissions(),
        "the search listing carries no permissions unless asked");
  }

  /** The map names exactly the listed rows' test cases, each as the per-test-case endpoint does. */
  private static void assertEntriesMatchPerTestCaseAnswers(
      OpenMetadataClient client,
      ResultList<TestCaseResolutionStatus> page,
      Set<TestCase> expectedCases) {
    Map<String, ResourcePermission> entries = page.getEntityPermissions();
    assertNotNull(entries, "entityPermissions must be present when includePermissions=true");
    assertEquals(
        expectedCases.stream()
            .map(testCase -> testCase.getId().toString())
            .collect(Collectors.toSet()),
        entries.keySet(),
        "keyed by the listed rows' test case ids, once each");
    for (TestCase testCase : expectedCases) {
      assertEquals(
          accessByOperation(permissionOf(client, testCase)),
          accessByOperation(entries.get(testCase.getId().toString())),
          testCase.getFullyQualifiedName());
    }
  }

  private static Permission.Access accessOf(
      ResultList<TestCaseResolutionStatus> page, TestCase testCase, MetadataOperation operation) {
    return accessByOperation(page.getEntityPermissions().get(testCase.getId().toString()))
        .get(operation);
  }

  private static Map<MetadataOperation, Permission.Access> accessByOperation(
      ResourcePermission permission) {
    return permission.getPermissions().stream()
        .collect(Collectors.toMap(Permission::getOperation, Permission::getAccess));
  }

  private static ResourcePermission permissionOf(OpenMetadataClient client, TestCase testCase) {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/permissions/testCase/" + testCase.getId(), null);
    return JsonUtils.readValue(response, ResourcePermission.class);
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  /** One table carrying a table-level case with a New then Ack record and a column-level case. */
  private static Fixture createFixture(TestNamespace ns, String tag, List<EntityReference> owners) {
    String id = ns.shortPrefix(tag);
    DatabaseService service = DatabaseServiceTestFactory.createPostgresWithName("sv" + id, ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimpleWithName("sc" + id, ns, service);
    Table table = createTable("tbl" + id, schema, owners);
    Fixture fixture =
        new Fixture(
            table,
            TestCaseBuilder.create(SdkClients.adminClient())
                .name("tableTc" + id)
                .forTable(table)
                .testDefinition("tableRowCountToEqual")
                .parameter("value", "100")
                .create(),
            TestCaseBuilder.create(SdkClients.adminClient())
                .name("columnTc" + id)
                .forColumn(table, ID_COLUMN)
                .testDefinition("columnValuesToBeNotNull")
                .create());
    createStatus(fixture.tableCase(), TestCaseResolutionStatusTypes.New);
    createStatus(fixture.tableCase(), TestCaseResolutionStatusTypes.Ack);
    createStatus(fixture.columnCase(), TestCaseResolutionStatusTypes.New);
    // The Ack may land through the incident task workflow rather than in the POST itself.
    await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () -> listIncidents(SdkClients.adminClient(), originOf(fixture)).getData().size() == 3);
    return fixture;
  }

  private static Table createTable(
      String name, DatabaseSchema schema, List<EntityReference> owners) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName(ID_COLUMN).withDataType(ColumnDataType.BIGINT)))
                .withOwners(owners));
  }

  private static void createStatus(TestCase testCase, TestCaseResolutionStatusTypes type) {
    SdkClients.adminClient()
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseResolutionStatusType(type)
                .withTestCaseReference(testCase.getFullyQualifiedName()));
  }

  private static ResultList<TestCaseResolutionStatus> listIncidents(
      OpenMetadataClient client, Map<String, String> scope) {
    return readPage(client, INCIDENT_LISTING_PATH, scope);
  }

  private static ResultList<TestCaseResolutionStatus> searchIncidents(
      OpenMetadataClient client, Map<String, String> scope) {
    return readPage(client, INCIDENT_SEARCH_PATH, scope);
  }

  /** Every call spans all time, so only the scope under test decides what is listed. */
  private static ResultList<TestCaseResolutionStatus> readPage(
      OpenMetadataClient client, String path, Map<String, String> scope) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("startTs", "0")
            .queryParam("endTs", String.valueOf(System.currentTimeMillis() + RANGE_END_SLACK_MS))
            .queryParams(scope)
            .build();
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null, options);
    return JsonUtils.readValue(response, INCIDENT_PAGE);
  }

  private static Map<String, String> originOf(Fixture fixture) {
    return params(ORIGIN_ENTITY_FQN, fixture.ownedTable().getFullyQualifiedName());
  }

  private static Map<String, String> withPermissions(Map<String, String> scope) {
    Map<String, String> params = new LinkedHashMap<>(scope);
    params.put(INCLUDE_PERMISSIONS, "true");
    return params;
  }

  private static Map<String, String> params(String... keysAndValues) {
    Map<String, String> params = new LinkedHashMap<>();
    for (int index = 0; index < keysAndValues.length; index += 2) {
      params.put(keysAndValues[index], keysAndValues[index + 1]);
    }
    return params;
  }
}
