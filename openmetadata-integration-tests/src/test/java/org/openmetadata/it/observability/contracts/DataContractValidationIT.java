package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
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
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.ContractValidation;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.datacontract.QualityValidation;
import org.openmetadata.schema.entity.datacontract.SemanticsValidation;
import org.openmetadata.schema.entity.datacontract.SlaValidation;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.DmlOperationType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.type.SystemProfile;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;

/** Data contract validation: Run now, the validate endpoints, SLA, semantics and DQ results. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataContractValidationIT {

  private static final long HOUR_MILLIS = Duration.ofHours(1).toMillis();
  // A Run now job validates a table in about a second; the bound covers a loaded CI server.
  private static final Duration RUN_NOW_TIMEOUT = Duration.ofMinutes(2);
  private static final Duration RUN_NOW_POLL = Duration.ofMillis(250);
  private static final Duration RUN_NOW_RESEND = Duration.ofSeconds(1);
  private static final Duration DQ_RESULT_TIMEOUT = Duration.ofSeconds(30);

  private TestNamespace classNs;
  private DatabaseService service;
  private DatabaseSchema schema;

  @BeforeAll
  void createSharedSchema() {
    classNs = new TestNamespace(getClass().getSimpleName());
    service = DatabaseServiceTestFactory.createPostgres(classNs);
    // Short schema and table names keep the FQN of a table's test suite inside its name column.
    schema =
        DatabaseSchemaTestFactory.createSimpleWithName(
            "sc" + classNs.uniqueShortId(), classNs, service);
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  @Test
  void testRunNowOnASchemaContractValidatesEveryTableItGoverns(TestNamespace ns) {
    DatabaseSchema ownSchema = ownSchema(ns);
    Table first = createTable(ns, ownSchema, "first");
    Table second = createTable(ns, ownSchema, "second");
    DataContract schemaContract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("schema_contract"))
                    .withEntity(ownSchema.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED)
                    .withSemantics(List.of(hasOneOwner())));

    SdkClients.adminClient().dataContracts().validate(schemaContract.getId());

    Awaitility.await(
            "tables %s and %s validated against schema contract %s"
                .formatted(first.getId(), second.getId(), schemaContract.getId()))
        .atMost(RUN_NOW_TIMEOUT)
        .pollDelay(Duration.ZERO)
        .pollInterval(RUN_NOW_POLL)
        .untilAsserted(
            () -> {
              assertEquals(
                  ContractExecutionStatus.Failed,
                  ownLatestStatus(first),
                  "own stored result of " + first.getName());
              assertEquals(
                  ContractExecutionStatus.Failed,
                  ownLatestStatus(second),
                  "own stored result of " + second.getName());
            });
  }

  /**
   * A Run now job validates the schema's tables one at a time in name order, so the changed marker's
   * new result shows the second run already passed the unchanged table.
   */
  @Test
  void testRunNowOnASchemaContractSkipsTablesThatDidNotChange(TestNamespace ns) {
    DatabaseSchema ownSchema = ownSchema(ns);
    Table unchanged = createTable(ns, ownSchema, "a_unchanged");
    Table marker = createTable(ns, ownSchema, "b_marker");
    DataContract schemaContract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("schema_contract"))
                    .withEntity(ownSchema.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED)
                    .withSemantics(List.of(hasOneOwner())));
    UUID markerFirst = runNowUntilNewOwnResult(schemaContract, marker, null);
    DataContractResult unchangedFirst = ownLatestResult(unchanged);
    assertNotNull(unchangedFirst, "the first run validates " + unchanged.getName());

    SdkClients.adminClient()
        .tables()
        .update(
            marker.getId().toString(),
            SdkClients.adminClient()
                .tables()
                .get(marker.getId().toString())
                .withDescription("Changed after the first run"));
    runNowUntilNewOwnResult(schemaContract, marker, markerFirst);

    assertEquals(
        unchangedFirst.getId(),
        ownLatestResult(unchanged).getId(),
        "the second run keeps the result of " + unchanged.getName());
  }

  @Test
  void testValidateLandsOnRequestedContractWithDuplicateActiveContracts(TestNamespace ns) {
    Table table = createTable(ns, defaultColumns());
    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("misroute_first"))
                    .withEntity(table.getEntityReference())
                    .withDescription("Contract whose semantic rule passes")
                    .withSemantics(
                        List.of(
                            new SemanticsRule()
                                .withName("Has a name")
                                .withDescription("The table must have a name")
                                .withRule("{\"!!\":{\"var\":\"name\"}}")
                                .withEnabled(true))));
    SdkClients.adminClient().dataContracts().delete(first.getId().toString());
    DataContract second =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("misroute_second"))
                    .withEntity(table.getEntityReference())
                    .withDescription("Contract whose semantic rule fails")
                    .withSemantics(
                        List.of(
                            new SemanticsRule()
                                .withName("Has another name")
                                .withDescription("The table must have a different name")
                                .withRule("{\"==\":[{\"var\":\"name\"},\"a_different_table\"]}")
                                .withEnabled(true))));
    // Restore does not rerun the create-time uniqueness check.
    SdkClients.adminClient().dataContracts().restore(first.getId().toString());

    DataContractResult firstResult =
        SdkClients.adminClient().dataContracts().validate(first.getId());
    DataContractResult secondResult =
        SdkClients.adminClient().dataContracts().validate(second.getId());

    assertEquals(first.getFullyQualifiedName(), firstResult.getDataContractFQN());
    assertEquals(second.getFullyQualifiedName(), secondResult.getDataContractFQN());
    assertEquals(ContractExecutionStatus.Success, firstResult.getContractExecutionStatus());
    assertEquals(ContractExecutionStatus.Failed, secondResult.getContractExecutionStatus());
    assertEquals(1, firstResult.getSemanticsValidation().getPassed());
    assertEquals(1, secondResult.getSemanticsValidation().getFailed());

    DataContractResult firstLatest =
        SdkClients.adminClient().dataContracts().getLatestResult(first.getId());
    DataContractResult secondLatest =
        SdkClients.adminClient().dataContracts().getLatestResult(second.getId());
    assertNotNull(firstLatest);
    assertNotNull(secondLatest);
    assertEquals(firstResult.getId(), firstLatest.getId());
    assertEquals(secondResult.getId(), secondLatest.getId());
  }

  @Test
  void testValidateContractRequestValid(TestNamespace ns) {
    Table table =
        createTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255),
                new Column().withName("amount").withDataType(ColumnDataType.DOUBLE)));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("validate_valid"))
            .withEntity(table.getEntityReference())
            .withDescription("Test validation")
            .withSchema(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                    new Column()
                        .withName("name")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(255),
                    // A different decimal type is still compatible.
                    new Column().withName("amount").withDataType(ColumnDataType.NUMBER)));

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(3, validation.getSchemaValidation().getTotal());
    assertEquals(3, validation.getSchemaValidation().getPassed());
    assertEquals(0, validation.getSchemaValidation().getFailed());
    assertEquals(List.of(), listOrEmpty(validation.getEntityErrors()));
    assertEquals(List.of(), listOrEmpty(validation.getConstraintErrors()));
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"))
            .getStatusCode(),
        "Validation must not create a contract");
  }

  @Test
  void testValidateContractRequestNameTooLong(TestNamespace ns) {
    Table table = createTable(ns, defaultColumns());

    String longName = "x".repeat(300);
    CreateDataContract request =
        new CreateDataContract()
            .withName(longName)
            .withEntity(table.getEntityReference())
            .withDescription("Test name too long");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertFalse(validation.getValid());
    assertTrue(
        validation.getEntityErrors().contains("name size must be between 1 and 256"),
        "entityErrors: " + validation.getEntityErrors());
  }

  @Test
  void testValidateContractRequestUnsupportedEntityType(TestNamespace ns) {
    Table table = createTable(ns, defaultColumns());

    EntityReference fakeEntity =
        new EntityReference().withId(table.getId()).withType("unsupportedType");

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("unsupported_type"))
            .withEntity(fakeEntity)
            .withDescription("Test unsupported entity type");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getConstraintErrors());
    assertTrue(
        validation.getConstraintErrors().stream()
            .anyMatch(e -> e.contains("not supported for data contracts")),
        "constraintErrors: " + validation.getConstraintErrors());
  }

  /**
   * Regression for the validate endpoints returning 500 instead of a structured
   * ContractValidation: an unguarded second validateSchemaFieldsAgainstEntity call threw an NPE for
   * a null entity. This input must now return 200 with valid=false.
   */
  @Test
  void testValidateContractRequestYamlNullEntityWithSchemaReturnsValidation(TestNamespace ns) {
    // Through the YAML endpoint (POST /v1/dataContracts/validate/yaml). Before the fix: HTTP 500
    // (NPE). The YAML body is a CreateDataContract with only name + schema.
    String yaml =
        "name: "
            + ns.prefix("validate_yaml_null_entity")
            + "\nschema:\n  - name: a\n    dataType: STRING\n";

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContractYaml(yaml);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getEntityErrors());
    assertTrue(
        validation.getEntityErrors().stream().anyMatch(e -> e.contains("entity")),
        "entityErrors: " + validation.getEntityErrors());
  }

  @Test
  void testSLARefreshFrequencyIsCheckedAgainstTheSlaColumnsNewestValue(TestNamespace ns) {
    Table table = createTable(ns, slaColumns());
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("sla_refresh"))
                    .withEntity(table.getEntityReference())
                    .withSla(
                        dailyRefresh()
                            .withColumnName(table.getFullyQualifiedName() + ".updated_at")));
    long now = System.currentTimeMillis();

    addUpdatedAtProfile(
        table, now - HOUR_MILLIS, Instant.ofEpochMilli(now - 2 * HOUR_MILLIS).toString());
    DataContractResult fresh = SdkClients.adminClient().dataContracts().validate(contract.getId());
    addUpdatedAtProfile(table, now, Instant.ofEpochMilli(now - 72 * HOUR_MILLIS).toString());
    DataContractResult stale = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertEquals(Boolean.TRUE, fresh.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(
        SlaValidation.RefreshedAtSource.SLA_COLUMN_PROFILE,
        fresh.getSlaValidation().getRefreshedAtSource());
    assertEquals(ContractExecutionStatus.Success, fresh.getContractExecutionStatus());
    assertEquals(Boolean.FALSE, stale.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(ContractExecutionStatus.Failed, stale.getContractExecutionStatus());
  }

  @Test
  void testSLAUsesTheLastWriteWhenTheNewestSystemProfileIsADelete(TestNamespace ns) {
    Table table = createTable(ns, slaColumns());
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("sla_latest_delete"))
                    .withEntity(table.getEntityReference())
                    .withSla(dailyRefresh()));
    long now = System.currentTimeMillis();
    long writtenAt = now - HOUR_MILLIS;
    CreateTableProfile profile =
        new CreateTableProfile()
            .withTableProfile(
                new TableProfile().withTimestamp(now).withRowCount(10.0).withColumnCount(4.0))
            .withSystemProfile(
                List.of(
                    new SystemProfile()
                        .withTimestamp(writtenAt)
                        .withOperation(DmlOperationType.INSERT)
                        .withRowsAffected(10),
                    new SystemProfile()
                        .withTimestamp(now)
                        .withOperation(DmlOperationType.DELETE)
                        .withRowsAffected(1)));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/tables/" + table.getId() + "/tableProfile", profile, Table.class);

    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertEquals(
        SlaValidation.RefreshedAtSource.SYSTEM_PROFILE,
        result.getSlaValidation().getRefreshedAtSource());
    assertEquals(writtenAt, result.getSlaValidation().getLastRefreshedAt());
    assertEquals(Boolean.TRUE, result.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(ContractExecutionStatus.Success, result.getContractExecutionStatus());
  }

  @Test
  void testSLAIsNotEvaluatedWhenNothingRecordsARefresh(TestNamespace ns) {
    Table table = createTable(ns, slaColumns());
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("sla_unknown"))
                    .withEntity(table.getEntityReference())
                    .withSla(dailyRefresh()));

    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertNull(result.getSlaValidation().getRefreshFrequencyMet());
    assertTrue(
        result.getSlaValidation().getMessage().startsWith("Not evaluated"),
        "SLA message: " + result.getSlaValidation().getMessage());
    assertEquals(ContractExecutionStatus.Success, result.getContractExecutionStatus());
  }

  @Test
  void testDisabledSemanticsRuleIsCountedAsSkippedNotPassed(TestNamespace ns) {
    Table table = createTable(ns, defaultColumns());
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("semantics_skipped"))
                    .withEntity(table.getEntityReference())
                    .withSemantics(
                        List.of(
                            new SemanticsRule()
                                .withName("Has a name")
                                .withDescription("The table has a name")
                                .withRule("{ \"!!\": { \"var\": \"name\" } }")
                                .withEnabled(true),
                            new SemanticsRule()
                                .withName("Has one owner")
                                .withDescription("The table has exactly one owner")
                                .withRule("{\"==\":[{\"size\":{\"var\":\"owners\"}},1]}")
                                .withEnabled(false))));

    SemanticsValidation semantics =
        SdkClients.adminClient()
            .dataContracts()
            .validate(contract.getId())
            .getSemanticsValidation();

    assertEquals(2, semantics.getTotal());
    assertEquals(1, semantics.getPassed());
    assertEquals(0, semantics.getFailed());
    assertEquals(1, semantics.getSkipped());
  }

  /**
   * Regression guard for the NaN qualityScore bug. When every test case referenced by a contract's
   * qualityExpectations is soft-deleted (without pruning qualityExpectations), the auto-created DQ
   * pipeline completion fires {@code onTestSuiteExecutionComplete -> updateContractDQResults ->
   * validateDQ}. There {@code testSuite.getTests()} is empty (Include.NON_DELETED) but {@code
   * testSuite.getTestCaseResultSummary()} still carries stale result rows (no tc.deleted filter in
   * the SQL), producing an empty post-filter testSummary, a 0/0.0 division that previously
   * stored/broadcast "NaN". The fix short-circuits before the division and keeps qualityScore
   * null, matching the existing empty-suite baseline.
   */
  @Test
  void testDataContractDQNoNaNWhenAllReferencedTestsSoftDeleted(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, defaultColumns());

    // Create a test case referenced by the contract's qualityExpectations.
    TestCase tc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("dq_nan_guard_tc"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Record a passing result so a row exists in data_quality_data_time_series. After the
    // soft-delete this stale row still surfaces from listLastTestCaseResultsForTestSuite (no
    // tc.deleted filter) while testSuite.getTests() excludes it (Include.NON_DELETED).
    client.testCaseResults().forTestCase(tc.getFullyQualifiedName()).passed().create();

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dq_nan_guard"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(tc.getEntityReference()))
            .withDescription(
                "Guard: qualityScore must not be NaN when all referenced tests are soft-deleted");
    DataContract contract = client.dataContracts().create(request);
    assertNotNull(
        contract.getTestSuite(), "Contract with qualityExpectations must have a testSuite");

    // Validate to create the Running result that updateContractDQResults completes. Deploying
    // the DQ pipeline is best-effort: validateContract catches a deploy failure.
    client.dataContracts().validate(contract.getId());

    // Fetch the contract's test suite + pipeline (created in postCreateOrUpdate)
    TestSuite testSuite =
        client.testSuites().get(contract.getTestSuite().getId().toString(), "pipelines");
    assertNotNull(testSuite.getPipelines(), "Contract test suite must have a pipeline");
    assertFalse(testSuite.getPipelines().isEmpty(), "Contract test suite must have a pipeline");

    IngestionPipeline pipeline =
        client.ingestionPipelines().get(testSuite.getPipelines().get(0).getId().toString());

    // Soft-delete EVERY referenced test case without touching qualityExpectations.
    client.testCases().delete(tc.getId().toString());

    // Trigger pipeline completion: fires onTestSuiteExecutionComplete -> updateContractDQResults
    // -> validateDQ (the buggy method).
    putPipelineStatus(client, pipeline, PipelineStatusType.SUCCESS);

    Awaitility.await(
            "DQ result of contract %s with all tests soft-deleted".formatted(contract.getId()))
        .atMost(DQ_RESULT_TIMEOUT)
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .untilAsserted(
            () -> {
              DataContractResult result =
                  SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());
              assertNotNull(result, "Contract must have a latest result after DQ validation");
              QualityValidation qv = result.getQualityValidation();
              assertNotNull(qv, "Quality validation must be populated after DQ update");
              assertNull(
                  qv.getQualityScore(),
                  "qualityScore must be null (not NaN) when all referenced test cases are soft-deleted");
            });
  }

  private DatabaseSchema ownSchema(TestNamespace ns) {
    return DatabaseSchemaTestFactory.create(ns, schema.getDatabase().getFullyQualifiedName());
  }

  private Table createTable(TestNamespace ns, List<Column> columns) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix("t" + ns.uniqueShortId()))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(columns));
  }

  private static Table createTable(TestNamespace ns, DatabaseSchema inSchema, String name) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(name))
                .withDatabaseSchema(inSchema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
  }

  private static List<Column> defaultColumns() {
    return List.of(
        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
        new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
        new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255));
  }

  private static List<Column> slaColumns() {
    return List.of(
        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
        new Column().withName("status").withDataType(ColumnDataType.VARCHAR).withDataLength(32),
        new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
        new Column().withName("updated_at").withDataType(ColumnDataType.TIMESTAMP));
  }

  private static SemanticsRule hasOneOwner() {
    return new SemanticsRule()
        .withName("Has one owner")
        .withDescription("Exactly one owner")
        .withRule("{\"==\":[{\"length\":{\"var\":\"owners\"}},1]}");
  }

  // The table's latest result on a contract of its own; null while it only inherits the schema's.
  private static DataContractResult ownLatestResult(Table table) {
    DataContract stored =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    return Boolean.TRUE.equals(stored.getInherited())
        ? null
        : SdkClients.adminClient().dataContracts().getLatestResult(stored.getId());
  }

  private static ContractExecutionStatus ownLatestStatus(Table table) {
    DataContractResult latest = ownLatestResult(table);
    return latest == null ? null : latest.getContractExecutionStatus();
  }

  /**
   * Run now drops a request while an earlier job of the same contract is finishing, which no route
   * shows, so it is sent on every poll until the table has a result other than {@code previous}.
   */
  private static UUID runNowUntilNewOwnResult(
      DataContract schemaContract, Table table, UUID previous) {
    return Awaitility.await(
            "a new own result of table %s (%s)".formatted(table.getName(), table.getId()))
        .atMost(RUN_NOW_TIMEOUT)
        .pollDelay(Duration.ZERO)
        .pollInterval(RUN_NOW_RESEND)
        .until(
            () -> {
              SdkClients.adminClient().dataContracts().validate(schemaContract.getId());
              return ownLatestResultId(table);
            },
            id -> id != null && !id.equals(previous));
  }

  private static UUID ownLatestResultId(Table table) {
    DataContractResult latest = ownLatestResult(table);
    return latest == null ? null : latest.getId();
  }

  private static ContractSLA dailyRefresh() {
    return new ContractSLA()
        .withRefreshFrequency(
            new RefreshFrequency().withInterval(1).withUnit(RefreshFrequency.Unit.DAY));
  }

  private static void addUpdatedAtProfile(Table table, long profiledAt, String newest) {
    CreateTableProfile profile =
        new CreateTableProfile()
            .withTableProfile(
                new TableProfile()
                    .withTimestamp(profiledAt)
                    .withRowCount(10.0)
                    .withColumnCount(4.0))
            .withColumnProfile(
                List.of(
                    new ColumnProfile()
                        .withName("updated_at")
                        .withTimestamp(profiledAt)
                        .withMax(newest)));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/tables/" + table.getId() + "/tableProfile", profile, Table.class);
  }

  private static void putPipelineStatus(
      OpenMetadataClient client, IngestionPipeline pipeline, PipelineStatusType statusType) {
    PipelineStatus status =
        new PipelineStatus()
            .withPipelineState(statusType)
            .withRunId(UUID.randomUUID().toString())
            .withTimestamp(System.currentTimeMillis());
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.PUT, path, status, PipelineStatus.class);
  }
}
