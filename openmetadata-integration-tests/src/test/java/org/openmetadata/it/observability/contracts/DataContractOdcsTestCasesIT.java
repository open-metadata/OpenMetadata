package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;

/** Test cases created from ODCS quality rules: create, link, update, keep, unlink, permissions. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class DataContractOdcsTestCasesIT {

  private static final String SKIPPED_QUALITY_RULES_HEADER = "X-OpenMetadata-Skipped-Quality-Rules";

  private TestNamespace classNs;
  private DatabaseSchema schema;

  @BeforeAll
  void createSharedSchema() {
    classNs = new TestNamespace(getClass().getSimpleName());
    schema =
        DatabaseSchemaTestFactory.createSimple(
            classNs, DatabaseServiceTestFactory.createPostgres(classNs));
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  @Test
  void testODCSImportTurnsQualityRulesIntoTestCases(TestNamespace ns) {
    Table table = createTable(ns);

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(
                odcsWithQualityRules(ns.prefix("odcs_tests"), table.getName()),
                table.getId(),
                "table");

    assertEquals(
        List.of(
            "odcs_email_format",
            "odcs_id_is_set",
            "odcs_id_is_unique",
            "odcs_known_status",
            "odcs_no_blank_emails",
            "odcs_row_count_range"),
        qualityExpectationNames(contract));
    assertNotNull(contract.getTestSuite(), "Linked test cases must get the contract test suite");
    assertEquals(9, contract.getOdcsQualityRules().size(), "Every rule stays on the contract");

    TestCase rowCount = testCaseNamed(contract, "odcs_row_count_range");
    assertEquals("tableRowCountToBeBetween", rowCount.getTestDefinition().getFullyQualifiedName());
    assertEquals("1", parameter(rowCount, "minValue"));
    assertEquals("1000", parameter(rowCount, "maxValue"));

    TestCase knownStatus = testCaseNamed(contract, "odcs_known_status");
    assertEquals(
        "<#E::table::" + table.getFullyQualifiedName() + "::columns::status>",
        knownStatus.getEntityLink());
    assertEquals("true", parameter(knownStatus, "matchEnum"));

    TestCase emailFormat = testCaseNamed(contract, "odcs_email_format");
    assertEquals("5", parameter(emailFormat, "threshold"));
    assertEquals("PERCENTAGE", parameter(emailFormat, "thresholdUnit"));

    TestCase blankEmails = testCaseNamed(contract, "odcs_no_blank_emails");
    assertTrue(
        parameter(blankEmails, "sqlExpression").contains(table.getName()),
        "The ${object} placeholder must be replaced with the table");
  }

  @Test
  void testODCSImportCanKeepQualityRulesWithoutCreatingTestCases(TestNamespace ns) {
    Table table = createTable(ns);

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(
                odcsWithQualityRules(ns.prefix("odcs_no_tests"), table.getName()),
                table.getId(),
                "table",
                false);

    assertTrue(
        nullOrEmpty(contract.getQualityExpectations()),
        () -> "No test case may be linked, found " + contract.getQualityExpectations());
    assertNull(contract.getTestSuite(), "No test suite without test cases");
    assertEquals(9, contract.getOdcsQualityRules().size(), "Every rule stays on the contract");
  }

  @Test
  void testODCSMergeImportKeepsTheContractsOwnTestCases(TestNamespace ns) {
    Table table = createTable(ns);
    TestCase ownTest = createOwnRowCountTest(ns, table);
    DataContract existing =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("odcs_merge_keep"))
                    .withEntity(table.getEntityReference())
                    .withQualityExpectations(List.of(ownTest.getEntityReference())));
    String withoutRules =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        description:
          purpose: Merged from ODCS
        """
            .formatted(UUID.randomUUID(), existing.getName());

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(withoutRules, table.getId(), "table", "merge");

    assertEquals(
        List.of(ownTest.getId()),
        merged.getQualityExpectations().stream().map(EntityReference::getId).toList());
    assertEquals(existing.getTestSuite().getId(), merged.getTestSuite().getId());
  }

  @Test
  void testODCSReplaceImportUnlinksRemovedRulesWithoutDeletingTheirTestCases(TestNamespace ns) {
    Table table = createTable(ns);
    String contractName = ns.prefix("odcs_replace_unlink");
    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithQualityRules(contractName, table.getName()), table.getId(), "table");
    TestCase dropped = testCaseNamed(first, "odcs_id_is_unique");

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithRowCountRule(contractName, table.getName()),
                table.getId(),
                "table",
                "replace");

    assertEquals(List.of("odcs_row_count_range"), qualityExpectationNames(replaced));
    assertEquals(
        dropped.getId(),
        SdkClients.adminClient().testCases().get(dropped.getId().toString()).getId(),
        "Unlinked test cases keep their history");
  }

  @Test
  void testODCSImportNeedsPermissionToCreateTestCases(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient contractAuthor = contractAuthorWithoutTestPermissions(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_no_permission"), table.getName());

    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> contractAuthor.dataContracts().importFromODCSYaml(yaml, table.getId(), "table"));
    DataContract withoutTests =
        contractAuthor.dataContracts().importFromODCSYaml(yaml, table.getId(), "table", false);

    assertEquals(403, denied.getStatusCode());
    assertTrue(
        nullOrEmpty(withoutTests.getQualityExpectations()),
        () -> "No test case may be linked, found " + withoutTests.getQualityExpectations());
  }

  @Test
  void testODCSImportWritesNoTestCasesWhenTheTableAlreadyHasAContract(TestNamespace ns) {
    Table table = createTable(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_second_contract"), table.getName());
    SdkClients.adminClient()
        .dataContracts()
        .importFromODCSYaml(yaml, table.getId(), "table", false);

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(yaml, table.getId(), "table"));

    assertEquals(400, rejected.getStatusCode());
    assertNoOdcsTestCasesOn(table);
  }

  @Test
  void testODCSImportWritesNoTestCasesWithoutPermissionForTheContract(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient testAuthor = testAuthorWithoutContractPermissions(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_no_contract_permission"), table.getName());

    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> testAuthor.dataContracts().importFromODCSYaml(yaml, table.getId(), "table"));

    assertEquals(403, denied.getStatusCode());
    assertNoOdcsTestCasesOn(table);
  }

  @Test
  void testODCSReplaceImportWithoutCreatingTestCasesKeepsTheContractsTestCases(TestNamespace ns) {
    Table table = createTable(ns);
    TestCase ownTest = createOwnRowCountTest(ns, table);
    DataContract existing =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("odcs_replace_keep"))
                    .withEntity(table.getEntityReference())
                    .withQualityExpectations(List.of(ownTest.getEntityReference())));

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithQualityRules(existing.getName(), table.getName()),
                table.getId(),
                "table",
                "replace",
                false);

    assertEquals(
        List.of(ownTest.getId()),
        replaced.getQualityExpectations().stream().map(EntityReference::getId).toList());
    assertEquals(existing.getTestSuite().getId(), replaced.getTestSuite().getId());
    assertEquals(9, replaced.getOdcsQualityRules().size());
  }

  @Test
  void testODCSImportLinksAnExistingTestCaseOnlyWhenItRunsTheSameTest(TestNamespace ns)
      throws IOException, InterruptedException {
    Table table = createTable(ns);
    TestCase sameTest =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name("exact_rows")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    TestCase otherParameters =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name("row_count_range")
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "1")
            .parameter("maxValue", "50")
            .create();
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - id: exact_rows
                name: Exact rows
                metric: rowCount
                mustBe: 100
              - id: row_count_range
                name: Row count range
                metric: rowCount
                mustBeBetween: [1, 1000]
        """
            .formatted(UUID.randomUUID(), ns.prefix("odcs_link_existing"), table.getName());

    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    HttpResponse<String> reimport = importOverHttp(yaml, table.getId());

    assertEquals(
        List.of(sameTest.getId()),
        first.getQualityExpectations().stream().map(EntityReference::getId).toList(),
        "The first import links only the test case that runs the same test");
    assertEquals(200, reimport.statusCode(), reimport::body);
    assertEquals(
        "1",
        reimport.headers().firstValue(SKIPPED_QUALITY_RULES_HEADER).orElse(null),
        "The rule whose test case runs with other parameters is reported as skipped");
    assertEquals(
        List.of(sameTest.getId()),
        JsonUtils.readValue(reimport.body(), DataContract.class).getQualityExpectations().stream()
            .map(EntityReference::getId)
            .toList(),
        "The reimport links only the test case that runs the same test");
    TestCase untouched =
        SdkClients.adminClient().testCases().get(otherParameters.getId().toString());
    assertEquals("50", parameter(untouched, "maxValue"));
  }

  @Test
  void testODCSReimportUpdatesATestCaseWhoseDefinitionWasDisabled(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestDefinition createDefinition = new CreateTestDefinition();
    createDefinition.setName(ns.prefix("odcs_custom_check"));
    createDefinition.setDescription("A check only this test uses");
    createDefinition.setEntityType(TestDefinitionEntityType.TABLE);
    createDefinition.setTestPlatforms(List.of(TestPlatform.OPEN_METADATA));
    TestDefinition definition = SdkClients.adminClient().testDefinitions().create(createDefinition);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - name: Custom check
                description: Checked before release
                type: custom
                engine: openmetadata
                implementation: '{"name":"custom_check","testDefinition":"%s"}'
        """
            .formatted(
                UUID.randomUUID(),
                ns.prefix("odcs_disabled_definition"),
                table.getName(),
                definition.getFullyQualifiedName());
    SdkClients.adminClient()
        .dataContracts()
        .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    TestDefinition disabled =
        SdkClients.adminClient().testDefinitions().get(definition.getId().toString());
    disabled.setEnabled(false);
    SdkClients.adminClient().testDefinitions().update(definition.getId().toString(), disabled);

    DataContract reimported =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                yaml.replace("Checked before release", "Checked before every release"),
                table.getId(),
                "table");

    assertEquals(
        "Checked before every release",
        testCaseNamed(reimported, "custom_check").getDescription(),
        "Only new test cases need an enabled definition, as with PUT /testCases");
  }

  @Test
  void testODCSReimportKeepsTheReviewStatusOfItsTestCases(TestNamespace ns) {
    Table table = createTable(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_keep_status"), table.getName());
    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    TestCase approved = testCaseNamed(first, "odcs_row_count_range");
    approved.setEntityStatus(EntityStatus.APPROVED);
    SdkClients.adminClient().testCases().update(approved.getId().toString(), approved);

    DataContract second =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                yaml.replace("mustBeBetween: [1, 1000]", "mustBeBetween: [1, 5000]"),
                table.getId(),
                "table");

    TestCase reimported = testCaseNamed(second, "odcs_row_count_range");
    assertEquals(
        sortedIds(first.getQualityExpectations()), sortedIds(second.getQualityExpectations()));
    assertEquals("5000", parameter(reimported, "maxValue"));
    assertEquals(EntityStatus.APPROVED, reimported.getEntityStatus());
  }

  private Table createTable(TestNamespace ns) {
    CreateTable request = new CreateTable();
    request.setName(ns.prefix("table"));
    request.setDatabaseSchema(schema.getFullyQualifiedName());
    request.setColumns(qualityRuleColumns());
    return SdkClients.adminClient().tables().create(request);
  }

  private static List<Column> qualityRuleColumns() {
    return List.of(
        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
        new Column().withName("status").withDataType(ColumnDataType.VARCHAR).withDataLength(32),
        new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
        new Column().withName("updated_at").withDataType(ColumnDataType.TIMESTAMP));
  }

  private static TestCase createOwnRowCountTest(TestNamespace ns, Table table) {
    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(ns.prefix("own_row_count"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  /** A merge import over plain HTTP, because the SDK does not expose the response headers. */
  private static HttpResponse<String> importOverHttp(String yaml, UUID tableId)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create(
                    SdkClients.getServerUrl()
                        + "/v1/dataContracts/odcs/yaml?entityType=table&mode=merge"
                        + "&createTestCases=true&entityId="
                        + tableId))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/yaml")
            .PUT(HttpRequest.BodyPublishers.ofString(yaml))
            .build();
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }

  private static String odcsWithRowCountRule(String contractName, String tableName) {
    return """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - name: Row count range
                metric: rowCount
                mustBeBetween: [1, 1000]
        """
        .formatted(UUID.randomUUID(), contractName, tableName);
  }

  private static String odcsWithQualityRules(String contractName, String tableName) {
    return """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - name: Row count range
                metric: rowCount
                mustBeBetween: [1, 1000]
              - name: No blank emails
                type: sql
                query: SELECT COUNT(*) FROM ${object} WHERE email = ''
                mustBe: 0
            properties:
              - name: id
                logicalType: integer
                quality:
                  - name: Id is set
                    metric: nullValues
                    mustBe: 0
                  - name: Id is unique
                    metric: duplicateValues
                    mustBe: 0
              - name: status
                logicalType: string
                quality:
                  - name: Known status
                    type: library
                    rule: validValues
                    validValues: [open, closed]
              - name: email
                logicalType: string
                quality:
                  - name: Email format
                    metric: invalidValues
                    arguments:
                      pattern: "^[^@]+@[^@]+$"
                    mustBeLessOrEqualTo: 5
                    unit: percent
              - name: updated_at
                logicalType: timestamp
                quality:
                  - name: Updated recently
                    metric: freshness
                    mustBeLessOrEqualTo: 24
                    unit: hours
        quality:
          - name: Steward review
            type: text
          - name: GX check
            type: custom
            engine: greatExpectations
            implementation: "type: expect_column_values_to_not_be_null"
        """
        .formatted(UUID.randomUUID(), contractName, tableName);
  }

  private static TestCase testCaseNamed(DataContract contract, String name) {
    EntityReference reference =
        contract.getQualityExpectations().stream()
            .filter(candidate -> name.equals(candidate.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No quality expectation named " + name));
    return SdkClients.adminClient().testCases().get(reference.getId().toString(), "testDefinition");
  }

  private static String parameter(TestCase testCase, String name) {
    return testCase.getParameterValues().stream()
        .filter(parameter -> name.equals(parameter.getName()))
        .map(TestCaseParameterValue::getValue)
        .findFirst()
        .orElse(null);
  }

  private static List<UUID> sortedIds(List<EntityReference> references) {
    return references.stream().map(EntityReference::getId).sorted().toList();
  }

  private static List<String> qualityExpectationNames(DataContract contract) {
    return contract.getQualityExpectations().stream()
        .map(EntityReference::getName)
        .sorted()
        .toList();
  }

  private static void assertNoOdcsTestCasesOn(Table table) {
    String tableFqn = table.getFullyQualifiedName();
    assertTestCaseMissing(tableFqn + ".odcs_row_count_range");
    assertTestCaseMissing(tableFqn + ".id.odcs_id_is_set");
  }

  private static void assertTestCaseMissing(String testCaseFqn) {
    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().testCases().getByName(testCaseFqn),
            testCaseFqn);
    assertEquals(404, missing.getStatusCode(), testCaseFqn);
  }

  private static OpenMetadataClient contractAuthorWithoutTestPermissions(TestNamespace ns) {
    return userAllowedTo(
        ns,
        "contract_author",
        allow(
            "contracts",
            "dataContract",
            MetadataOperation.CREATE,
            MetadataOperation.EDIT_ALL,
            MetadataOperation.VIEW_ALL));
  }

  private static OpenMetadataClient testAuthorWithoutContractPermissions(TestNamespace ns) {
    return userAllowedTo(
        ns,
        "test_author",
        allow("tests", "table", MetadataOperation.CREATE_TESTS, MetadataOperation.EDIT_TESTS),
        allow("test_cases", "testCase", MetadataOperation.CREATE, MetadataOperation.EDIT_ALL));
  }

  private static Rule allow(String name, String resource, MetadataOperation... operations) {
    return new Rule()
        .withName(name)
        .withResources(List.of(resource))
        .withOperations(List.of(operations))
        .withEffect(Rule.Effect.ALLOW);
  }

  /** A user whose only role allows viewing everything plus the given rules. */
  private static OpenMetadataClient userAllowedTo(TestNamespace ns, String kind, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    List<Rule> policyRules = new ArrayList<>(List.of(rules));
    policyRules.add(allow("view", "all", MetadataOperation.VIEW_ALL));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy().withName(ns.prefix(kind + "_policy")).withRules(policyRules));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(kind + "_role"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = (kind + "_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    String email = userName + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser().withName(userName).withEmail(email).withRoles(List.of(role.getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }
}
