package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.it.util.DataQualitySearchFixtures.RESERVED_CHARACTER_QUERIES;
import static org.openmetadata.it.util.DataQualitySearchFixtures.SEARCH_CONVERGENCE_TIMEOUT;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Response;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.CsvJobClient;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.DimensionValue;
import org.openmetadata.schema.tests.type.TestCaseAppliedThreshold;
import org.openmetadata.schema.tests.type.TestCaseDimensionResult;
import org.openmetadata.schema.tests.type.TestCaseErrorDetails;
import org.openmetadata.schema.tests.type.TestCaseEvaluationScope;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.tests.type.TestResultValue;
import org.openmetadata.schema.tests.type.ThresholdUnit;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.BulkCreateConflictPolicy;
import org.openmetadata.schema.type.BulkCreateItemResult;
import org.openmetadata.schema.type.BulkCreateItemResult.Reason;
import org.openmetadata.schema.type.BulkCreateItemResult.Status;
import org.openmetadata.schema.type.BulkCreateResult;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableExecutionSource;
import org.openmetadata.schema.type.TableProfile.ProfileSampleType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.TestCases;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.limits.DefaultLimits;
import org.openmetadata.service.resources.dqtests.TestCaseResource;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.mask.PIIMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Integration tests for TestCase entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds test case-specific tests.
 *
 * <p>Migrated from: org.openmetadata.service.resources.dqtests.TestCaseResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class TestCaseResourceIT extends BaseEntityIT<TestCase, CreateTestCase> {
  private static final String SEARCH_FILTER_TIER = "Tier.Tier2";

  private static final Logger LOG = LoggerFactory.getLogger(TestCaseResourceIT.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  // The `fields` example documented on the testCaseResults search endpoints
  private static final String TEST_CASE_RESULT_FIELDS = "testCase,testDefinition";
  private static final RetryConfig DEADLOCK_RETRY_CONFIG =
      RetryConfig.custom()
          .maxAttempts(3)
          .intervalFunction(IntervalFunction.ofExponentialBackoff(250, 2.0))
          .retryOnException(TestCaseResourceIT::isTransientDeadlock)
          .failAfterMaxAttempts(true)
          .build();

  // Disable tests that don't apply to TestCase
  {
    supportsFollowers = false; // TestCase doesn't support followers
    supportsTags = false; // TestCase tags are handled differently
    supportsDataProducts = false; // TestCase doesn't support dataProducts
    supportsNameLengthValidation = false; // TestCase FQN includes table FQN, no strict name length
    supportsImportExport = true;
    supportsBatchImport = true;
    supportsRecursiveImport = false; // TestCase doesn't support recursive import
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected String getResourcePath() {
    return TestCaseResource.COLLECTION_PATH;
  }

  @Override
  protected CsvImportResult performImportCsv(TestNamespace ns, String csvData, boolean dryRun) {
    try {
      String containerName = getImportExportContainerName(ns);
      String result =
          SdkClients.adminClient()
              .testCases()
              .importCsv(containerName, csvData, dryRun, "testSuite");
      return JsonUtils.readValue(result, CsvImportResult.class);
    } catch (Exception e) {
      throw new RuntimeException("CSV import failed: " + e.getMessage(), e);
    }
  }

  private TestSuite lastCreatedTestSuite;

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateTestCase createMinimalRequest(TestNamespace ns) {
    Table table = createTable(ns);

    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(ns.prefix("testcase"))
        .description("Test case created by integration test")
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .build();
  }

  @Override
  protected CreateTestCase createRequest(String name, TestNamespace ns) {
    Table table = createTable(ns);

    // For invalid name tests, bypass builder validation to test server-side validation
    if (name == null || name.isEmpty() || name.contains("\n")) {
      CreateTestCase request = new CreateTestCase();
      request.setName(name);
      request.setDescription("Test case");
      request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
      request.setTestDefinition("tableRowCountToEqual");
      request.setParameterValues(
          List.of(new TestCaseParameterValue().withName("value").withValue("100")));
      return request;
    }

    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(name)
        .description("Test case")
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .build();
  }

  private Table createTable(TestNamespace ns) {
    return createTable(ns, null);
  }

  private Table createTable(TestNamespace ns, List<org.openmetadata.schema.type.TagLabel> tags) {
    // Use short names to avoid FQN length limit (256 chars)
    String shortId = ns.uniqueShortId();

    // Create service with short name using fluent API
    org.openmetadata.schema.services.connections.database.PostgresConnection conn =
        org.openmetadata.sdk.fluent.DatabaseServices.postgresConnection()
            .hostPort("localhost:5432")
            .username("test")
            .build();

    DatabaseService service =
        org.openmetadata.sdk.fluent.DatabaseServices.builder()
            .name("pg_" + shortId)
            .connection(conn)
            .description("Test Postgres service")
            .create();

    // Create database with short name
    org.openmetadata.schema.api.data.CreateDatabase dbReq =
        new org.openmetadata.schema.api.data.CreateDatabase();
    dbReq.setName("db_" + shortId);
    dbReq.setService(service.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.Database database =
        SdkClients.adminClient().databases().create(dbReq);

    // Create schema with short name
    org.openmetadata.schema.api.data.CreateDatabaseSchema schemaReq =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema();
    schemaReq.setName("s_" + shortId);
    schemaReq.setDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = SdkClients.adminClient().databaseSchemas().create(schemaReq);

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName("t_" + shortId);
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
    tableRequest.setTags(tags);

    return SdkClients.adminClient().tables().create(tableRequest);
  }

  @Override
  protected TestCase createEntity(CreateTestCase createRequest) {
    return SdkClients.adminClient().testCases().create(createRequest);
  }

  @Override
  protected TestCase getEntity(String id) {
    return SdkClients.adminClient().testCases().get(id);
  }

  @Override
  protected TestCase getEntityByName(String fqn) {
    return SdkClients.adminClient().testCases().getByName(fqn);
  }

  @Override
  protected TestCase patchEntity(String id, TestCase entity) {
    return executeWithDeadlockRetry(
        () -> SdkClients.adminClient().testCases().update(id, entity), "testCaseUpdate-" + id);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().testCases().delete(id);
  }

  private static boolean isTransientDeadlock(Throwable throwable) {
    for (Throwable current = throwable; current != null; current = current.getCause()) {
      String message = current.getMessage();
      if (message != null && message.contains("Deadlock found when trying to get lock")) {
        return true;
      }
    }
    return false;
  }

  private <T> T executeWithDeadlockRetry(Supplier<T> operation, String operationName) {
    Retry retry = Retry.of(operationName, DEADLOCK_RETRY_CONFIG);
    retry
        .getEventPublisher()
        .onRetry(
            event ->
                LOG.warn(
                    "Retrying {} after transient deadlock (attempt {}/{})",
                    operationName,
                    event.getNumberOfRetryAttempts() + 1,
                    DEADLOCK_RETRY_CONFIG.getMaxAttempts()));
    return Retry.decorateSupplier(retry, operation).get();
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().testCases().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().testCases().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "testCase";
  }

  @Override
  protected void validateCreatedEntity(TestCase entity, CreateTestCase createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getEntityLink(), "TestCase must have an entity link");
    assertNotNull(entity.getTestDefinition(), "TestCase must have a test definition");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain test case name");
  }

  @Override
  protected ListResponse<TestCase> listEntities(ListParams params) {
    return SdkClients.adminClient().testCases().list(params);
  }

  @Override
  protected TestCase getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().testCases().get(id, fields);
  }

  @Override
  protected TestCase getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().testCases().getByName(fqn, fields);
  }

  protected TestCase updateEntity(String id, CreateTestCase updateRequest) {
    return SdkClients.adminClient().testCases().upsert(updateRequest);
  }

  protected EntityHistory getEntityHistory(String id) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataQuality/testCases/" + id + "/versions", null);
    return new com.fasterxml.jackson.databind.ObjectMapper()
        .readValue(response, EntityHistory.class);
  }

  @Override
  protected TestCase getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().testCases().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(java.util.UUID id) {
    return SdkClients.adminClient().testCases().getVersionList(id);
  }

  @Override
  protected TestCase getVersion(java.util.UUID id, Double version) {
    return SdkClients.adminClient().testCases().getVersion(id, version);
  }

  @Override
  protected org.openmetadata.sdk.services.EntityServiceBase<TestCase> getEntityService() {
    return SdkClients.adminClient().testCases();
  }

  @Override
  protected String getImportExportContainerName(TestNamespace ns) {
    if (lastCreatedTestSuite == null) {
      CreateTestSuite request = new CreateTestSuite();
      request.setName(ns.prefix("export_suite"));
      request.setDescription("Test suite for export testing");
      lastCreatedTestSuite = SdkClients.adminClient().testSuites().create(request);
    }
    return lastCreatedTestSuite.getFullyQualifiedName();
  }

  @Override
  protected String importCsvForEntity(String containerName, String csvData, boolean dryRun) {
    return SdkClients.adminClient()
        .testCases()
        .importCsv(containerName, csvData, dryRun, "testSuite");
  }

  // ===================================================================
  // TEST CASE OVERRIDEN TESTS
  // ===================================================================
  @Override
  @Test
  void test_importCsvDryRun(TestNamespace ns) {
    org.junit.jupiter.api.Assumptions.assumeTrue(
        supportsImportExport, "Entity does not support import/export");

    String containerName = getImportExportContainerName(ns);
    org.junit.jupiter.api.Assumptions.assumeTrue(
        containerName != null, "Container name not provided");

    // Create an entity first
    CreateTestCase createRequest = createMinimalRequest(ns);
    TestCase entity = createEntity(createRequest);
    assertNotNull(entity, "Entity should be created");

    try {
      // Export to get valid CSV format
      String exportedCsv = SdkClients.adminClient().testCases().exportCsv(containerName);
      assertNotNull(exportedCsv, "Export should return CSV data");

      // Import with dry run - TestCase requires targetEntityType
      String result =
          SdkClients.adminClient()
              .testCases()
              .importCsv(containerName, exportedCsv, true, "testSuite");
      assertNotNull(result, "Import dry run should return a result");
    } catch (org.openmetadata.sdk.exceptions.OpenMetadataException e) {
      org.junit.jupiter.api.Assertions.fail("Import/export failed: " + e.getMessage());
    }
  }

  @Override
  @Test
  void test_importExportRoundTrip(TestNamespace ns) {
    org.junit.jupiter.api.Assumptions.assumeTrue(
        supportsImportExport, "Entity does not support import/export");

    String containerName = getImportExportContainerName(ns);
    org.junit.jupiter.api.Assumptions.assumeTrue(
        containerName != null, "Container name not provided");

    // Create an entity first
    CreateTestCase createRequest = createMinimalRequest(ns);
    TestCase entity = createEntity(createRequest);
    assertNotNull(entity, "Entity should be created");

    try {
      // Export current state
      String exportedCsv = SdkClients.adminClient().testCases().exportCsv(containerName);
      assertNotNull(exportedCsv, "Export should return CSV data");

      // Import the exported data - TestCase requires targetEntityType
      String result =
          SdkClients.adminClient()
              .testCases()
              .importCsv(containerName, exportedCsv, false, "testSuite");
      assertNotNull(result, "Import should return a result");

      // Export again and verify consistency
      String reExportedCsv = SdkClients.adminClient().testCases().exportCsv(containerName);
      assertNotNull(reExportedCsv, "Re-export should return CSV data");

      // Headers should match after round-trip
      String[] originalLines = exportedCsv.split("\n");
      String[] reExportedLines = reExportedCsv.split("\n");
      assertEquals(
          originalLines[0], reExportedLines[0], "CSV headers should match after round-trip");
    } catch (org.openmetadata.sdk.exceptions.OpenMetadataException e) {
      org.junit.jupiter.api.Assertions.fail("Import/export round-trip failed: " + e.getMessage());
    }
  }

  // ===================================================================
  // TEST CASE SPECIFIC TESTS
  // ===================================================================

  @Test
  void testListFluentAPI(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Table table = createTable(ns);

    TestCase test1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("test1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase test2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("test2"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "200")
            .create();

    ListResponse<TestCase> response =
        client
            .testCases()
            .list(
                new ListParams()
                    .setFields("testDefinition,testSuite")
                    .setLimit(10)
                    .addQueryParam("entityLink", tableEntityLink(table)));

    assertNotNull(response);
    assertTrue(idsOf(response).containsAll(List.of(test1.getId(), test2.getId())));
  }

  @Test
  void testAutoPaginationFluentAPI(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    List<UUID> created = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      created.add(
          TestCaseBuilder.create(client)
              .name(ns.prefix("autopaging_test_" + i))
              .forTable(table)
              .testDefinition("tableRowCountToEqual")
              .parameter("value", String.valueOf((i + 1) * 100))
              .create()
              .getId());
    }

    ListResponse<TestCase> response =
        client
            .testCases()
            .list(
                new ListParams()
                    .setLimit(10)
                    .setFields("testDefinition")
                    .addQueryParam("entityLink", tableEntityLink(table)));

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(idsOf(response).containsAll(created));
  }

  @Test
  void post_testCaseWithMissingOrEmptyEntityLink_4xx(TestNamespace ns) {
    CreateTestCase missingEntityLink = buildRequestWithEntityLink(ns, "no_entity_link", null);
    assertThrows(
        InvalidRequestException.class,
        () -> createEntity(missingEntityLink),
        "Creation should fail when entityLink is missing");

    CreateTestCase emptyEntityLink = buildRequestWithEntityLink(ns, "empty_entity_link", "");
    assertThrows(
        InvalidRequestException.class,
        () -> createEntity(emptyEntityLink),
        "Creation should fail when entityLink is empty");
  }

  private CreateTestCase buildRequestWithEntityLink(
      TestNamespace ns, String name, String entityLink) {
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix(name));
    request.setEntityLink(entityLink);
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    return request;
  }

  @Test
  void post_testCaseWithParameters_200_OK(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("with_params"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "50")
            .parameter("maxValue", "150")
            .build();

    TestCase created = createEntity(request);
    assertNotNull(created.getParameterValues());
    assertEquals(2, created.getParameterValues().size());
  }

  @Test
  void put_testCaseDescription_200_OK(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("update_desc"))
            .description("Original description")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setDescription("Updated description");
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_testCaseLinksToTable(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("links_to_table"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertTrue(testCase.getEntityLink().contains(table.getFullyQualifiedName()));
    assertNotNull(testCase.getTestSuite());
  }

  @Test
  void post_testWithInvalidEntityLink_4xx(TestNamespace ns) {
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("invalid_link"));
    request.setEntityLink("<invalid::link>");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    assertThrows(Exception.class, () -> createEntity(request), "Should fail with invalid link");
  }

  @Test
  void post_testWithNonExistentTable_4xx(TestNamespace ns) {
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("nonexistent_table"));
    request.setEntityLink("<#E::table::nonexistent.table>");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    assertThrows(
        Exception.class, () -> createEntity(request), "Should fail with nonexistent table");
  }

  @Test
  void post_testWithInvalidTestDefinition_4xx(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("invalid_def"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("nonExistentTestDefinition");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    assertThrows(
        Exception.class, () -> createEntity(request), "Should fail with invalid test definition");
  }

  @Test
  void post_columnLevelTest_200_OK(TestNamespace ns) {
    Table table = createTable(ns);
    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("column_test"));
    request.setEntityLink(columnLink);
    request.setTestDefinition("columnValuesToBeBetween");
    request.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("minValue").withValue("1"),
            new TestCaseParameterValue().withName("maxValue").withValue("1000")));

    TestCase created = createEntity(request);
    assertTrue(created.getEntityLink().contains("::columns::id"));
  }

  @Test
  void post_testWithInvalidColumnName_4xx(TestNamespace ns) {
    Table table = createTable(ns);
    String invalidColumnLink =
        String.format(
            "<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "nonExistentColumn");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("invalid_column"));
    request.setEntityLink(invalidColumnLink);
    request.setTestDefinition("columnValuesToBeBetween");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("minValue").withValue("1")));

    assertThrows(Exception.class, () -> createEntity(request), "Should fail with invalid column");
  }

  @Test
  void post_nestedColumnLevelTest_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTableWithNestedColumn(ns);
    TagLabel nestedColumnTag = SharedEntities.get().PERSONAL_DATA_TAG_LABEL;
    table.getColumns().getFirst().getChildren().getFirst().setTags(List.of(nestedColumnTag));
    client.tables().update(table.getId().toString(), table);
    String columnLink =
        String.format(
            "<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "address.city");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("nested_column_test"));
    request.setEntityLink(columnLink);
    // city is VARCHAR, so the definition must be one whose supportedDataTypes include it.
    request.setTestDefinition("columnValuesToMatchRegex");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("regex").withValue("^[A-Za-z ]+$")));

    TestCase created = createEntity(request);
    assertTrue(
        created.getEntityLink().contains("::columns::address.city"),
        "Nested column link should be preserved, got " + created.getEntityLink());

    long timestamp = System.currentTimeMillis();
    CreateTestCaseResult result =
        new CreateTestCaseResult()
            .withTimestamp(timestamp)
            .withTestCaseStatus(TestCaseStatus.Success)
            .withResult("All nested city values match the regex");
    client.testCaseResults().create(created.getFullyQualifiedName(), result);

    List<TestCaseResult> storedResults = listTestCaseResults(created.getFullyQualifiedName());
    assertEquals(1, storedResults.size());
    assertEquals(timestamp, storedResults.getFirst().getTimestamp());
    assertEquals(TestCaseStatus.Success, storedResults.getFirst().getTestCaseStatus());
    assertEquals(result.getResult(), storedResults.getFirst().getResult());

    TestCase fetched = client.testCases().get(created.getId().toString(), "tags,testCaseResult");
    assertEquals(columnLink, fetched.getEntityLink());
    assertNotNull(fetched.getTestCaseResult());
    assertEquals(timestamp, fetched.getTestCaseResult().getTimestamp());
    assertEquals(TestCaseStatus.Success, fetched.getTestCaseResult().getTestCaseStatus());
    assertEquals(result.getResult(), fetched.getTestCaseResult().getResult());
    assertNotNull(fetched.getTags());
    assertEquals(
        List.of(nestedColumnTag.getTagFQN()),
        fetched.getTags().stream().map(TagLabel::getTagFQN).toList(),
        "GET must inherit the tag attached only to the nested column");

    ListResponse<TestCase> listed =
        client
            .testCases()
            .list(
                new ListParams()
                    .setFields("tags,testCaseResult")
                    .setLimit(10)
                    .addQueryParam("includeAllTests", "true")
                    .addQueryParam("entityLink", tableEntityLink(table)));
    assertEquals(List.of(created.getId()), idsOf(listed));
    TestCase listedTestCase = listed.getData().getFirst();
    assertEquals(columnLink, listedTestCase.getEntityLink());
    assertNotNull(listedTestCase.getTestCaseResult());
    assertEquals(timestamp, listedTestCase.getTestCaseResult().getTimestamp());
    assertEquals(TestCaseStatus.Success, listedTestCase.getTestCaseResult().getTestCaseStatus());
    assertEquals(result.getResult(), listedTestCase.getTestCaseResult().getResult());
    assertNotNull(listedTestCase.getTags());
    assertEquals(
        List.of(nestedColumnTag.getTagFQN()),
        listedTestCase.getTags().stream().map(TagLabel::getTagFQN).toList(),
        "List responses must inherit the tag attached only to the nested column");
  }

  @Test
  void post_testWithInvalidNestedColumn_4xx(TestNamespace ns) {
    Table table = createTableWithNestedColumn(ns);
    String invalidNestedLink =
        String.format(
            "<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "address.state");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("invalid_nested_column"));
    request.setEntityLink(invalidNestedLink);
    request.setTestDefinition("columnValuesToMatchRegex");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("regex").withValue("^[A-Za-z ]+$")));

    Exception error =
        assertThrows(
            Exception.class, () -> createEntity(request), "Should fail with missing nested column");
    assertTrue(
        error.getMessage().contains("Invalid column name address.state"), error.getMessage());
  }

  @Test
  void post_testOnUnsupportedNestedColumnType_4xx(TestNamespace ns) {
    Table table = createTableWithNestedColumn(ns);
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("between_on_varchar_child"));
    // city is VARCHAR; columnValuesToBeBetween supports only numeric and temporal types.
    request.setEntityLink(
        "<#E::table::" + table.getFullyQualifiedName() + "::columns::address.city>");
    request.setTestDefinition("columnValuesToBeBetween");
    request.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("minValue").withValue("1"),
            new TestCaseParameterValue().withName("maxValue").withValue("1000")));

    Exception error = assertThrows(Exception.class, () -> createEntity(request));
    assertTrue(error.getMessage().contains("does not support column type"), error.getMessage());
  }

  private Table createTableWithNestedColumn(TestNamespace ns) {
    String shortId = ns.uniqueShortId();

    PostgresConnection conn =
        DatabaseServices.postgresConnection().hostPort("localhost:5432").username("test").build();

    DatabaseService service =
        DatabaseServices.builder()
            .name("pg_" + shortId)
            .connection(conn)
            .description("Test Postgres service")
            .create();

    CreateDatabase dbReq = new CreateDatabase();
    dbReq.setName("db_" + shortId);
    dbReq.setService(service.getFullyQualifiedName());
    Database database = SdkClients.adminClient().databases().create(dbReq);

    CreateDatabaseSchema schemaReq = new CreateDatabaseSchema();
    schemaReq.setName("s_" + shortId);
    schemaReq.setDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = SdkClients.adminClient().databaseSchemas().create(schemaReq);

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName("t_" + shortId);
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(List.of(nestedAddressColumn()));

    return SdkClients.adminClient().tables().create(tableRequest);
  }

  private Column nestedAddressColumn() {
    return new Column()
        .withName("address")
        .withDataType(ColumnDataType.STRUCT)
        .withChildren(
            List.of(
                new Column()
                    .withName("city")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));
  }

  @Test
  void test_createMultipleTestsOnSameTable_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase test1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("multi_test1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase test2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("multi_test2"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    assertEquals(test1.getTestSuite().getId(), test2.getTestSuite().getId());
    assertNotEquals(test1.getId(), test2.getId());
  }

  @Test
  void test_updateTestCaseParameterValues_200_OK(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("update_params"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("200")));

    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertEquals("200", updated.getParameterValues().get(0).getValue());
  }

  @Test
  void test_testCaseVersionHistory_200_OK(TestNamespace ns) throws Exception {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("version_test"))
            .description("Original")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setDescription("Updated");
    patchEntity(testCase.getId().toString(), testCase);

    testCase.setDescription("Updated again");
    patchEntity(testCase.getId().toString(), testCase);

    EntityHistory history = getEntityHistory(testCase.getId().toString());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void test_testCaseSoftDeleteAndRestore_200_OK(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("soft_delete_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    String testCaseId = testCase.getId().toString();

    deleteEntity(testCaseId);

    assertThrows(Exception.class, () -> getEntity(testCaseId), "Should not find deleted entity");

    restoreEntity(testCaseId);

    TestCase restored = getEntity(testCaseId);
    assertEquals(testCase.getName(), restored.getName());
  }

  @Test
  void test_testCaseSoftDeleteAndRestoreWithIncident_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("soft_delete_incident_restore"))
            .forTable(createTable(ns))
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    addResolutionStatusChild(client, testCase);

    String testCaseId = testCase.getId().toString();
    softDeleteTestCaseRecursively(client, testCaseId);
    assertThrows(Exception.class, () -> getEntity(testCaseId), "Should not find deleted entity");
    assertTrue(
        getEntityIncludeDeleted(testCaseId).getDeleted(),
        "Test case must be soft-deleted, not gone");

    restoreEntity(testCaseId);

    // include=all returns the entity regardless of deleted state, so the deleted flag is
    // observable on the restored entity.
    TestCase restored = client.testCases().get(testCaseId, null, "all");
    assertEquals(testCase.getName(), restored.getName());
    assertFalse(restored.getDeleted(), "Restored test case must not be marked deleted");
  }

  @Test
  void test_testCaseCreateOrUpdateOnSoftDeletedWithIncident_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateTestCase createRequest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("soft_delete_incident_upsert"))
            .forTable(createTable(ns))
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .build();
    TestCase testCase = client.testCases().create(createRequest);
    addResolutionStatusChild(client, testCase);

    String testCaseId = testCase.getId().toString();
    softDeleteTestCaseRecursively(client, testCaseId);
    assertThrows(Exception.class, () -> getEntity(testCaseId), "Should not find deleted entity");
    assertTrue(
        getEntityIncludeDeleted(testCaseId).getDeleted(),
        "Test case must be soft-deleted, not gone");

    // PUT create-or-update on the soft-deleted entity funnels through restoreEntity, so it
    // exercises the same restoreChildren PARENT_OF walk as the /restore endpoint.
    TestCase updated = updateEntity(testCaseId, createRequest);
    assertFalse(updated.getDeleted(), "Upsert must restore the soft-deleted test case");

    TestCase restored = client.testCases().get(testCaseId, null, "all");
    assertEquals(testCase.getName(), restored.getName());
    assertFalse(restored.getDeleted(), "Restored test case must not be marked deleted");
  }

  /**
   * Creates a resolution-status record so the test case has the TestCase --PARENT_OF-->
   * testCaseResolutionStatus child the regression walks over. The record and its PARENT_OF edge
   * are written synchronously in one transaction (persistRecord → storeRelationship), unlike the
   * incident-task mirror records, which are written asynchronously and best-effort by the incident
   * workflow. Asserting the edge count guards against a vacuous pass: without this child, neither
   * restore test reaches the time-series branch that the regression is about.
   */
  private void addResolutionStatusChild(OpenMetadataClient client, TestCase testCase) {
    CreateTestCaseResolutionStatus newStatus = new CreateTestCaseResolutionStatus();
    newStatus.setTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New);
    newStatus.setTestCaseReference(testCase.getFullyQualifiedName());
    TestCaseResolutionStatus status = client.testCaseResolutionStatuses().create(newStatus);
    assertEquals(
        1,
        countRelationshipsTo(status.getId()),
        "PARENT_OF edge to the resolution-status child must exist before soft delete");
  }

  /**
   * Soft-deletes a test case that has incident history. Its PARENT_OF child makes the entity
   * non-empty, so DELETE without recursive=true is rejected with "testCase is not empty".
   */
  private void softDeleteTestCaseRecursively(OpenMetadataClient client, String testCaseId) {
    Map<String, String> params = new HashMap<>();
    params.put("recursive", "true");
    client.testCases().delete(testCaseId, params);
  }

  @Test
  void test_testCaseHardDelete_200_OK(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("hard_delete_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    String testCaseId = testCase.getId().toString();

    hardDeleteEntity(testCaseId);

    assertThrows(Exception.class, () -> getEntity(testCaseId), "Should not find deleted entity");

    assertThrows(
        Exception.class, () -> restoreEntity(testCaseId), "Should not restore hard-deleted entity");
  }

  @Test
  void test_listTestCases_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("list_test1"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    TestCaseBuilder.create(client)
        .name(ns.prefix("list_test2"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "200")
        .create();

    // Filter by entityLink to only get test cases for this test's table
    // This avoids test pollution from parallel tests that may have deleted their tables
    String entityLink = String.format("<#E::table::%s>", table.getFullyQualifiedName());
    ListResponse<TestCase> testCases =
        client
            .testCases()
            .list(new ListParams().setLimit(100).addQueryParam("entityLink", entityLink));

    assertNotNull(testCases);
    assertTrue(testCases.getData().size() >= 2);
  }

  @Test
  void test_testCaseWithDifferentTestDefinitions(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase rowCountTest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase columnCountTest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("column_count"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    assertNotEquals(
        rowCountTest.getTestDefinition().getId(), columnCountTest.getTestDefinition().getId());
  }

  @Test
  void post_testWithMissingRequiredParameter_4xx(TestNamespace ns) {
    Table table = createTable(ns);

    // columnValuesMissingCount has a required parameter 'missingCountValue'
    // Table has columns 'id' and 'name' - use 'id' for the column link
    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("missing_param"));
    request.setEntityLink(columnLink);
    request.setTestDefinition("columnValuesMissingCount");
    request.setParameterValues(List.of()); // Missing required 'missingCountValue' parameter

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Should fail with missing required parameter");
  }

  @Test
  void post_testWithInvalidParameterValue_4xx(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("invalid_param_value"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("invalidParam").withValue("100")));

    assertThrows(
        Exception.class, () -> createEntity(request), "Should fail with invalid parameter name");
  }

  @Test
  void post_testWithUnofferedOptionValue_4xx(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("bad_strategy"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableCustomSQLQuery");
    request.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("sqlExpression").withValue("SELECT 1"),
            new TestCaseParameterValue().withName("strategy").withValue("SUM")));

    Exception error = assertThrows(Exception.class, () -> createEntity(request));
    assertTrue(error.getMessage().contains("must be one of"), error.getMessage());
  }

  @Test
  void post_testOnUnsupportedColumnType_4xx(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("length_on_number"));
    // createTable's `id` column is INT, which columnValueLengthsToBeBetween does not support.
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + "::columns::id>");
    request.setTestDefinition("columnValueLengthsToBeBetween");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("minLength").withValue("1")));

    Exception error = assertThrows(Exception.class, () -> createEntity(request));
    assertTrue(error.getMessage().contains("does not support column type"), error.getMessage());
  }

  @Test
  void post_rejectedForConformance_leavesNoTestSuite(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("post_no_suite"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + "::columns::id>");
    request.setTestDefinition("columnValueLengthsToBeBetween");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("minLength").withValue("1")));

    assertThrows(Exception.class, () -> createEntity(request));
    assertNull(tableTestSuite(table));
  }

  @Test
  void put_createWithDisabledDefinition_4xx_leavesNoTestSuite(TestNamespace ns) {
    Table table = createTable(ns);
    TestDefinition definition = disableDefinition(createTableDefinition(ns, "put_disabled"));
    CreateTestCase request =
        new CreateTestCase()
            .withName(ns.prefix("put_disabled_case"))
            .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
            .withTestDefinition(definition.getName());

    Exception error =
        assertThrows(Exception.class, () -> SdkClients.adminClient().testCases().upsert(request));
    assertTrue(error.getMessage().contains("is disabled"), error.getMessage());
    assertNull(tableTestSuite(table));
  }

  @Test
  void put_createWithMissingRequiredParameter_4xx_leavesNoTestSuite(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request =
        rowCountRequest(table, ns.prefix("put_missing_param")).withParameterValues(List.of());

    assertThrows(Exception.class, () -> SdkClients.adminClient().testCases().upsert(request));
    assertNull(tableTestSuite(table));
  }

  @Test
  void put_updateAfterDefinitionDisabled_200(TestNamespace ns) {
    Table table = createTable(ns);
    TestDefinition definition = createTableDefinition(ns, "put_update_disabled");
    CreateTestCase request =
        new CreateTestCase()
            .withName(ns.prefix("put_update_disabled_case"))
            .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
            .withTestDefinition(definition.getName());
    TestCase created = SdkClients.adminClient().testCases().upsert(request);

    disableDefinition(definition);
    request.setDescription("Edited after its definition was disabled");
    TestCase updated = SdkClients.adminClient().testCases().upsert(request);

    assertEquals(created.getId(), updated.getId());
    assertEquals(request.getDescription(), updated.getDescription());
  }

  @Test
  void csvImport_newRowDisabledDefinition_failsRealAndDryRun(TestNamespace ns) {
    Table table = createTable(ns);
    TestDefinition definition = disableDefinition(createTableDefinition(ns, "csv_disabled"));
    String csv =
        CSV_HEADER
            + csvRow(
                ns.prefix("csv_disabled_case"),
                "",
                definition.getName(),
                table.getFullyQualifiedName(),
                "");

    assertAllRowsFailed(performImportCsv(ns, csv, true), "is disabled");
    assertAllRowsFailed(performImportCsv(ns, csv, false), "is disabled");
    assertNull(tableTestSuite(table));
  }

  @Test
  void csvImport_newRowMissingRequiredParameter_failsRealAndDryRun(TestNamespace ns) {
    Table table = createTable(ns);
    String csv =
        CSV_HEADER
            + csvRow(
                ns.prefix("csv_missing_param"),
                "",
                "tableRowCountToEqual",
                table.getFullyQualifiedName(),
                "");

    assertAllRowsFailed(performImportCsv(ns, csv, true), null);
    assertAllRowsFailed(performImportCsv(ns, csv, false), null);
  }

  @Test
  void csvImport_updateExistingRow_succeeds(TestNamespace ns) {
    Table table = createTable(ns);
    String name = ns.prefix("csv_update");
    SdkClients.adminClient().testCases().upsert(rowCountRequest(table, name));
    String csv =
        CSV_HEADER
            + csvRow(
                name,
                "Edited by CSV import",
                "tableRowCountToEqual",
                table.getFullyQualifiedName(),
                ROW_COUNT_100);

    CsvImportResult result = performImportCsv(ns, csv, false);

    assertAllRowsPassed(result);
    assertTrue(importRows(result).getFirst().contains(EntityCsv.ENTITY_UPDATED));
    String fqn = table.getFullyQualifiedName() + "." + name;
    assertEquals(
        "Edited by CSV import",
        SdkClients.adminClient().testCases().getByName(fqn).getDescription());
  }

  @Test
  void csvImport_testCaseCreateAndEditAllUserCanImportAndUpdate(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    String name = ns.prefix("csv_editor_import");
    String fqn = table.getFullyQualifiedName() + "." + name;
    OpenMetadataClient editor =
        clientGrantedOnTestCase(
            ns.shortPrefix("csvedit"), MetadataOperation.CREATE, MetadataOperation.EDIT_ALL);
    String missingTestDefinition =
        String.join(",", ns.prefix("csv_editor_missing"), "", "", "", table.getFullyQualifiedName())
            + ",".repeat(7)
            + "\n";

    CsvImportResult created =
        importAsyncForTable(
            editor, table, displayNameCsv(table, name, "Created") + missingTestDefinition);

    List<String> createdRows = importRows(created);
    assertTrue(
        createdRows.getFirst().startsWith(EntityCsv.IMPORT_SUCCESS + ",")
            && createdRows.getFirst().contains(EntityCsv.ENTITY_CREATED),
        created.getImportResultsCsv());
    assertTrue(
        createdRows.get(1).startsWith(EntityCsv.IMPORT_FAILED + ",")
            && createdRows.get(1).contains(EntityCsv.fieldRequired(3)),
        created.getImportResultsCsv());
    assertEquals("Created", SdkClients.adminClient().testCases().getByName(fqn).getDisplayName());

    CsvImportResult updated =
        importAsyncForTable(editor, table, displayNameCsv(table, name, "Updated"));

    assertAllRowsPassed(updated);
    assertTrue(
        importRows(updated).getFirst().contains(EntityCsv.ENTITY_UPDATED),
        updated.getImportResultsCsv());
    assertEquals("Updated", SdkClients.adminClient().testCases().getByName(fqn).getDisplayName());
  }

  @Test
  void csvImport_dryRunMatchesRealImportRowResults(TestNamespace ns) {
    Table table = createTable(ns);
    TestDefinition disabled = disableDefinition(createTableDefinition(ns, "csv_match_disabled"));
    String csv =
        CSV_HEADER
            + csvRow(
                ns.prefix("csv_match_new"),
                "",
                "tableRowCountToEqual",
                table.getFullyQualifiedName(),
                ROW_COUNT_100)
            + csvRow(
                ns.prefix("csv_match_missing"),
                "",
                "tableRowCountToEqual",
                table.getFullyQualifiedName(),
                "")
            + csvRow(
                ns.prefix("csv_match_disabled"),
                "",
                disabled.getName(),
                table.getFullyQualifiedName(),
                "");

    List<String> dryRunNew = importRows(performImportCsv(ns, csv, true));
    List<String> realNew = importRows(performImportCsv(ns, csv, false));
    List<String> dryRunExisting = importRows(performImportCsv(ns, csv, true));
    List<String> realExisting = importRows(performImportCsv(ns, csv, false));

    assertEquals(realNew, dryRunNew);
    assertEquals(realExisting, dryRunExisting);
    assertTrue(dryRunNew.getFirst().contains(EntityCsv.ENTITY_CREATED), dryRunNew.getFirst());
    assertTrue(
        dryRunExisting.getFirst().contains(EntityCsv.ENTITY_UPDATED), dryRunExisting.getFirst());
  }

  @Test
  void csvImport_dryRun_createsNoTestSuite(TestNamespace ns) {
    Table table = createTable(ns);
    String csv =
        CSV_HEADER
            + csvRow(
                ns.prefix("csv_dry_no_suite"),
                "",
                "tableRowCountToEqual",
                table.getFullyQualifiedName(),
                ROW_COUNT_100);

    assertAllRowsPassed(performImportCsv(ns, csv, true));
    assertNull(tableTestSuite(table));
  }

  @Test
  void csvImport_keepsRowSuppliedTestSuite(TestNamespace ns) {
    Table table = createTable(ns);
    createEntity(rowCountRequest(table, ns.prefix("csv_suite_seed")));
    EntityReference suppliedSuite = tableTestSuite(table);
    String csv = rowCountCsv(table, ns.prefix("csv_supplied_suite_case"), suppliedSuite);

    assertAllRowsPassed(performImportCsv(ns, csv, true));
    assertAllRowsPassed(performImportCsv(ns, csv, false));
    TestCase imported =
        SdkClients.adminClient()
            .testCases()
            .getByName(
                table.getFullyQualifiedName() + "." + ns.prefix("csv_supplied_suite_case"),
                "testSuite,testSuites");

    assertEquals(suppliedSuite.getId(), imported.getTestSuite().getId());
    assertTrue(
        imported.getTestSuites().stream()
            .anyMatch(suite -> suite.getId().equals(lastCreatedTestSuite.getId())));
  }

  @Test
  void csvImport_rejectsLogicalSuite(TestNamespace ns) {
    Table table = createTable(ns);
    TestSuite logicalSuite =
        SdkClients.adminClient()
            .testSuites()
            .create(new CreateTestSuite().withName(ns.prefix("csv_logical_suite")));
    String name = ns.prefix("csv_logical_case");
    String csv = rowCountCsv(table, name, logicalSuite.getEntityReference());

    assertAllRowsFailed(performImportCsv(ns, csv, true), "must be the basic test suite");
    assertAllRowsFailed(performImportCsv(ns, csv, false), "must be the basic test suite");
    assertNull(tableTestSuite(table));
    assertThrows(
        OpenMetadataException.class,
        () ->
            SdkClients.adminClient()
                .testCases()
                .getByName(table.getFullyQualifiedName() + "." + name));
  }

  @Test
  void csvImport_rejectsBasicSuiteForAnotherTable(TestNamespace ns) {
    Table table = createTable(ns);
    Table suiteTable = createTable(ns);
    createEntity(rowCountRequest(suiteTable, ns.prefix("csv_other_suite_seed")));
    String name = ns.prefix("csv_other_suite_case");
    String csv = rowCountCsv(table, name, tableTestSuite(suiteTable));

    assertAllRowsFailed(performImportCsv(ns, csv, true), "must be the basic test suite");
    assertAllRowsFailed(performImportCsv(ns, csv, false), "must be the basic test suite");
    assertNull(tableTestSuite(table));
    assertThrows(
        OpenMetadataException.class,
        () ->
            SdkClients.adminClient()
                .testCases()
                .getByName(table.getFullyQualifiedName() + "." + name));
  }

  private static String rowCountCsv(Table table, String name, EntityReference suite) {
    return CSV_HEADER
        + String.join(
            ",",
            name,
            "",
            "",
            "tableRowCountToEqual",
            table.getFullyQualifiedName(),
            suite.getFullyQualifiedName(),
            ROW_COUNT_100,
            "",
            "",
            "",
            "",
            "")
        + "\n";
  }

  private static String displayNameCsv(Table table, String name, String displayName) {
    return CSV_HEADER
        + String.join(
            ",",
            name,
            displayName,
            "",
            "tableRowCountToEqual",
            table.getFullyQualifiedName(),
            "",
            ROW_COUNT_100,
            "",
            "",
            "",
            "",
            "")
        + "\n";
  }

  private static CsvImportResult importAsyncForTable(
      OpenMetadataClient client, Table table, String csv) throws Exception {
    String submitted =
        client.testCases().importCsvAsync(table.getFullyQualifiedName(), csv, false, "table");
    String jobId = JsonUtils.readTree(submitted).path("jobId").asText();
    CsvJobClient jobs = CsvJobClient.onDefaultServer();
    jobs.awaitJobStatus(jobId, "COMPLETED");
    String result =
        jobs.request("GET", "/v1/csvAsyncJobs/" + jobId + "/import-result", null).body();
    return JsonUtils.readValue(result, CsvImportResult.class);
  }

  private static final String CSV_HEADER =
      "name*,displayName,description,testDefinition*,entityFQN*,testSuite,parameterValues,"
          + "computePassedFailedRowCount,useDynamicAssertion,inspectionQuery,tags,glossaryTerms\n";
  private static final String ROW_COUNT_100 =
      "\"{\"\"name\"\":\"\"value\"\",\"\"value\"\":\"\"100\"\"}\"";

  private static String csvRow(
      String name,
      String description,
      String testDefinition,
      String entityFqn,
      String parameterValues) {
    return String.join(
            ",",
            name,
            "",
            description,
            testDefinition,
            entityFqn,
            "",
            parameterValues,
            "",
            "",
            "",
            "",
            "")
        + "\n";
  }

  private static List<String> importRows(CsvImportResult result) {
    List<String> rows = result.getImportResultsCsv().lines().skip(1).toList();
    assertFalse(rows.isEmpty(), result.getImportResultsCsv());
    return rows;
  }

  private static void assertAllRowsPassed(CsvImportResult result) {
    assertTrue(
        importRows(result).stream().allMatch(row -> row.startsWith(EntityCsv.IMPORT_SUCCESS + ",")),
        result.getImportResultsCsv());
  }

  private static void assertAllRowsFailed(CsvImportResult result, String reason) {
    assertTrue(
        importRows(result).stream().allMatch(row -> row.startsWith(EntityCsv.IMPORT_FAILED + ",")),
        result.getImportResultsCsv());
    if (reason != null) {
      assertTrue(result.getImportResultsCsv().contains(reason), result.getImportResultsCsv());
    }
  }

  private static TestDefinition createTableDefinition(TestNamespace ns, String suffix) {
    CreateTestDefinition request = new CreateTestDefinition();
    request.setName(ns.prefix(suffix));
    request.setDescription("Test definition created by integration test");
    request.setEntityType(TestDefinitionEntityType.TABLE);
    request.setTestPlatforms(List.of(TestPlatform.OPEN_METADATA));
    return SdkClients.adminClient().testDefinitions().create(request);
  }

  private static TestDefinition disableDefinition(TestDefinition definition) {
    definition.setEnabled(false);
    return SdkClients.adminClient().testDefinitions().update(definition.getId(), definition);
  }

  private static EntityReference tableTestSuite(Table table) {
    return SdkClients.adminClient()
        .tables()
        .get(table.getId().toString(), "testSuite")
        .getTestSuite();
  }

  @Test
  void patch_toUnofferedOptionValue_4xx(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("patch_bad_strategy"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableCustomSQLQuery");
    request.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("sqlExpression").withValue("SELECT 1"),
            new TestCaseParameterValue().withName("strategy").withValue("ROWS")));
    TestCase testCase = createEntity(request);

    testCase.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("sqlExpression").withValue("SELECT 1"),
            new TestCaseParameterValue().withName("strategy").withValue("SUM")));

    Exception error =
        assertThrows(Exception.class, () -> patchEntity(testCase.getId().toString(), testCase));
    assertTrue(error.getMessage().contains("must be one of"), error.getMessage());
  }

  @Test
  void createMany_reportsCreatedSkippedAndFailedInputs(TestNamespace ns) {
    final Table table = createTable(ns);
    final CreateTestCase existingRequest = rowCountRequest(table, ns.prefix("existing_outcome"));
    createEntity(existingRequest);
    final CreateTestCase fresh = rowCountRequest(table, ns.prefix("fresh_outcome"));
    final CreateTestCase invalid =
        rowCountRequest(table, ns.prefix("invalid_outcome")).withParameterValues(List.of());

    final BulkCreateResult result =
        TestCases.createMany(List.of(fresh, existingRequest, fresh, invalid)).execute();

    assertEquals(1, result.getCreatedCount());
    assertEquals(2, result.getSkippedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(
        List.of(0, 1, 2, 3),
        result.getResults().stream().map(BulkCreateItemResult::getIndex).toList());
    assertEquals(
        List.of(Status.CREATED, Status.SKIPPED, Status.SKIPPED, Status.FAILED),
        result.getResults().stream().map(BulkCreateItemResult::getStatus).toList());
    assertNull(result.getResults().get(1).getId());
    assertEquals(Reason.ALREADY_EXISTS, result.getResults().get(1).getReason());
    assertEquals(Reason.DUPLICATE_IN_REQUEST, result.getResults().get(2).getReason());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().get(3).getReason());
    assertFalse(result.getResults().get(3).getMessage().isBlank());
    assertEquals(
        fresh.getName(), getEntity(result.getResults().getFirst().getId().toString()).getName());
  }

  @Test
  void createMany_firstValidOccurrenceWinsAfterPreparationFailure(TestNamespace ns) {
    final Table table = createTable(ns);
    final CreateTestCase valid = rowCountRequest(table, ns.prefix("first_valid"));
    final CreateTestCase invalid =
        rowCountRequest(table, valid.getName()).withParameterValues(List.of());
    final BulkCreateResult result =
        SdkClients.adminClient()
            .testCases()
            .createMany(List.of(invalid, valid, valid), BulkCreateConflictPolicy.SKIP);

    assertEquals(1, result.getCreatedCount());
    assertEquals(1, result.getSkippedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(
        List.of(Status.FAILED, Status.CREATED, Status.SKIPPED),
        result.getResults().stream().map(BulkCreateItemResult::getStatus).toList());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().getFirst().getReason());
    assertEquals(Reason.DUPLICATE_IN_REQUEST, result.getResults().getLast().getReason());
    assertEquals(
        valid.getName(), getEntity(result.getResults().get(1).getId().toString()).getName());
  }

  @Test
  void createMany_failPolicyReportsConflictsAndCreatesOtherInputs(TestNamespace ns) {
    final Table table = createTable(ns);
    final CreateTestCase existingRequest = rowCountRequest(table, ns.prefix("existing_fail"));
    createEntity(existingRequest);
    final CreateTestCase fresh = rowCountRequest(table, ns.prefix("fresh_fail"));
    final BulkCreateResult result =
        TestCases.createMany(List.of(existingRequest, fresh, fresh))
            .onConflict(BulkCreateConflictPolicy.FAIL)
            .execute();

    assertEquals(1, result.getCreatedCount());
    assertEquals(0, result.getSkippedCount());
    assertEquals(2, result.getFailedCount());
    assertNull(result.getResults().getFirst().getId());
    assertEquals(Reason.ALREADY_EXISTS, result.getResults().getFirst().getReason());
    assertEquals(Reason.DUPLICATE_IN_REQUEST, result.getResults().getLast().getReason());
    assertEquals(
        List.of(Status.FAILED, Status.CREATED, Status.FAILED),
        result.getResults().stream().map(BulkCreateItemResult::getStatus).toList());
    assertEquals(
        fresh.getName(), getEntity(result.getResults().get(1).getId().toString()).getName());
  }

  @Test
  void createMany_rejectsUnknownConflictPolicyBeforeWriting(TestNamespace ns) {
    final CreateTestCase request = rowCountRequest(createTable(ns), ns.prefix("invalid_policy"));
    final OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(
                        HttpMethod.POST,
                        "/v1/dataQuality/testCases/createMany",
                        List.of(request),
                        BulkCreateResult.class,
                        RequestOptions.builder().queryParam("onConflict", "replace").build()));
    assertEquals(400, error.getStatusCode());
    assertEquals(request.getName(), createEntity(request).getName());
  }

  @Test
  void createMany_withoutPolicyPreservesArrayAndValidationErrors(TestNamespace ns) {
    final Table table = createTable(ns);
    final CreateTestCase existing = rowCountRequest(table, ns.prefix("legacy_existing"));
    createEntity(existing);
    final CreateTestCase fresh = rowCountRequest(table, ns.prefix("legacy_fresh"));
    final CreateTestCase invalid =
        rowCountRequest(table, ns.prefix("legacy_invalid")).withParameterValues(List.of());
    final OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().testCases().createMany(List.of(fresh, invalid)));
    assertEquals(400, error.getStatusCode());

    final String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/dataQuality/testCases/createMany",
                List.of(fresh, existing, fresh));
    final List<TestCase> created = JsonUtils.readObjects(response, TestCase.class);
    assertEquals(List.of(fresh.getName()), created.stream().map(TestCase::getName).toList());
    assertEquals(
        created.getFirst().getId(), getEntity(created.getFirst().getId().toString()).getId());
  }

  @Test
  void createMany_emptyRequestReportsNoOutcomes() {
    final BulkCreateResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/dataQuality/testCases/createMany",
                List.of(),
                BulkCreateResult.class,
                RequestOptions.builder().queryParam("onConflict", "skip").build());
    assertEquals(0, result.getCreatedCount());
    assertEquals(0, result.getSkippedCount());
    assertEquals(0, result.getFailedCount());
    assertTrue(result.getResults().isEmpty());
  }

  @Test
  void createMany_withOneUnofferedOptionValue_createsValidInputs(TestNamespace ns) {
    Table table = createTable(ns);
    String tableLink = "<#E::table::" + table.getFullyQualifiedName() + ">";
    CreateTestCase valid = new CreateTestCase();
    valid.setName(ns.prefix("many_valid"));
    valid.setEntityLink(tableLink);
    valid.setTestDefinition("tableRowCountToEqual");
    valid.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    CreateTestCase invalid = new CreateTestCase();
    invalid.setName(ns.prefix("many_bad_strategy"));
    invalid.setEntityLink(tableLink);
    invalid.setTestDefinition("tableCustomSQLQuery");
    invalid.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("sqlExpression").withValue("SELECT 1"),
            new TestCaseParameterValue().withName("strategy").withValue("SUM")));

    OpenMetadataClient client = SdkClients.adminClient();
    final BulkCreateResult result =
        client.testCases().createMany(List.of(valid, invalid), BulkCreateConflictPolicy.SKIP);
    assertEquals(1, result.getCreatedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().getLast().getReason());
    assertTrue(result.getResults().getLast().getMessage().contains("must be one of"));
    assertEquals(
        valid.getName(), getEntity(result.getResults().getFirst().getId().toString()).getName());
  }

  @Test
  void createMany_withDuplicateNamesInRequest_createsEachNameOnce(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request = rowCountRequest(table, ns.prefix("duplicate_in_batch"));
    request.setDescription("First occurrence");
    CreateTestCase duplicate =
        rowCountRequest(table, request.getName()).withDescription("Later occurrence");
    CreateTestCase fresh = rowCountRequest(table, ns.prefix("new_in_batch"));

    List<TestCase> created =
        createdTests(
            SdkClients.adminClient()
                .testCases()
                .createMany(List.of(request, duplicate, fresh), BulkCreateConflictPolicy.SKIP));

    assertEquals(
        List.of(request.getName(), fresh.getName()),
        created.stream().map(TestCase::getName).toList());
    for (TestCase testCase : created) {
      TestCase stored =
          SdkClients.adminClient()
              .testCases()
              .get(testCase.getId().toString(), "testSuite,testDefinition");
      assertEquals(testCase.getFullyQualifiedName(), stored.getFullyQualifiedName());
      assertNotNull(stored.getTestSuite());
      assertNotNull(stored.getTestDefinition());
    }
    assertEquals(
        request.getDescription(),
        getEntity(created.getFirst().getId().toString()).getDescription());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createMany_withExistingName_skipsDuplicateAndPreservesStoredTest(
      boolean softDeleted, TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase existingRequest = rowCountRequest(table, ns.prefix("existing_in_batch"));
    TestCase existing = createEntity(existingRequest);
    if (softDeleted) {
      deleteEntity(existing.getId().toString());
    }
    CreateTestCase freshRequest = rowCountRequest(table, ns.prefix("new_in_batch"));
    existingRequest.setDescription("Must not overwrite the existing test");

    List<TestCase> created =
        createdTests(
            SdkClients.adminClient()
                .testCases()
                .createMany(List.of(freshRequest, existingRequest), BulkCreateConflictPolicy.SKIP));

    assertEquals(List.of(freshRequest.getName()), created.stream().map(TestCase::getName).toList());
    assertEquals(
        created.getFirst().getId(),
        getEntityByName(created.getFirst().getFullyQualifiedName()).getId());
    TestCase stored =
        SdkClients.adminClient().testCases().get(existing.getId().toString(), "", "all");
    assertEquals(existing.getDescription(), stored.getDescription());
    assertEquals(softDeleted, stored.getDeleted());
    final BulkCreateResult repeated =
        SdkClients.adminClient()
            .testCases()
            .createMany(List.of(existingRequest), BulkCreateConflictPolicy.SKIP);
    assertEquals(0, repeated.getCreatedCount());
    assertEquals(1, repeated.getSkippedCount());
    assertEquals(Reason.ALREADY_EXISTS, repeated.getResults().getFirst().getReason());
    assertNull(repeated.getResults().getFirst().getId());
  }

  @Test
  void createMany_withSameNameOnDifferentTables_createsBoth(TestNamespace ns) {
    CreateTestCase first = rowCountRequest(createTable(ns), ns.prefix("same_name"));
    CreateTestCase second = rowCountRequest(createTable(ns), first.getName());

    List<TestCase> created =
        createdTests(
            SdkClients.adminClient()
                .testCases()
                .createMany(List.of(first, second), BulkCreateConflictPolicy.SKIP));

    assertEquals(2, created.size());
    assertNotEquals(
        created.getFirst().getFullyQualifiedName(), created.getLast().getFullyQualifiedName());
  }

  private static CreateTestCase rowCountRequest(Table table, String name) {
    return new CreateTestCase()
        .withName(name)
        .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
        .withTestDefinition("tableRowCountToEqual")
        .withParameterValues(
            List.of(new TestCaseParameterValue().withName("value").withValue("100")));
  }

  private List<TestCase> createdTests(BulkCreateResult result) {
    assertEquals(0, result.getFailedCount(), result.toString());
    return result.getResults().stream()
        .filter(item -> item.getStatus() == Status.CREATED)
        .map(item -> getEntity(item.getId().toString()))
        .toList();
  }

  @Test
  void patch_keepsATestOnARetypedColumnEditable(TestNamespace ns) {
    Table table = createTable(ns);
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("patch_gate"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + "::columns::name>");
    request.setTestDefinition("columnValueLengthsToBeBetween");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("minLength").withValue("1")));
    TestCase testCase = createEntity(request);

    // The stored test now targets a column type its definition does not support, as a row created
    // before the create-time check, or one whose column was retyped by ingestion, does.
    table.getColumns().stream()
        .filter(column -> column.getName().equals("name"))
        .forEach(column -> column.withDataType(ColumnDataType.INT).withDataLength(null));
    SdkClients.adminClient().tables().update(table.getId().toString(), table);

    testCase.setDescription("edited");
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);

    assertEquals("edited", updated.getDescription());
  }

  @Test
  void patch_entityLinkMoveReassignsTestSuiteToNewTable(TestNamespace ns) {
    Table originalTable = createTable(ns);
    Table newTable = createTable(ns);
    TestCase testCase = createEntity(rowCountRequest(originalTable, ns.prefix("patch_suite_move")));
    EntityReference originalSuite = tableTestSuite(originalTable);
    createEntity(rowCountRequest(newTable, ns.prefix("patch_suite_target_seed")));
    EntityReference newTableSuite = tableTestSuite(newTable);
    TestSuite logicalSuite =
        SdkClients.adminClient()
            .testSuites()
            .create(new CreateTestSuite().withName(ns.prefix("patch_move_logical_suite")));
    addTestCasesToLogicalTestSuite(
        SdkClients.adminClient(), logicalSuite.getId(), List.of(testCase.getId()));

    String entityLink = "<#E::table::" + newTable.getFullyQualifiedName() + ">";
    var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.addObject().put("op", "replace").put("path", "/entityLink").put("value", entityLink);
    TestCase patched =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PATCH,
                TestCaseResource.COLLECTION_PATH + testCase.getId(),
                patch,
                TestCase.class);
    TestCase updated =
        SdkClients.adminClient()
            .testCases()
            .get(testCase.getId().toString(), "testSuite,testSuites");

    assertEquals(entityLink, patched.getEntityLink());
    assertEquals(newTableSuite.getId(), updated.getTestSuite().getId());
    assertNotEquals(originalSuite.getId(), updated.getTestSuite().getId());
    assertTrue(
        updated.getTestSuites().stream()
            .anyMatch(suite -> suite.getId().equals(logicalSuite.getId())));
    assertFalse(
        updated.getTestSuites().stream()
            .anyMatch(suite -> suite.getId().equals(originalSuite.getId())));
    assertTrue(
        SdkClients.adminClient()
            .testSuites()
            .get(logicalSuite.getId().toString(), "tests")
            .getTests()
            .stream()
            .anyMatch(test -> test.getId().equals(testCase.getId())));
  }

  @Test
  void patch_suppliedTestSuiteIsReplacedByEntityLinkSuite(TestNamespace ns) {
    Table table = createTable(ns);
    TestCase testCase = createEntity(rowCountRequest(table, ns.prefix("patch_supplied_suite")));
    Table otherTable = createTable(ns);
    createEntity(rowCountRequest(otherTable, ns.prefix("patch_suite_seed")));
    EntityReference otherTableSuite = tableTestSuite(otherTable);

    testCase.setTestSuite(otherTableSuite);
    patchEntity(testCase.getId().toString(), testCase);
    TestCase updated =
        SdkClients.adminClient().testCases().get(testCase.getId().toString(), "testSuite");

    assertEquals(tableTestSuite(table).getId(), updated.getTestSuite().getId());
    assertNotEquals(otherTableSuite.getId(), updated.getTestSuite().getId());
  }

  @Test
  void test_testCaseWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("with_owner"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase);
  }

  @Test
  void test_testCaseDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("displayname_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setDisplayName("Custom Display Name");
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertEquals("Custom Display Name", updated.getDisplayName());
  }

  @Test
  void test_getTestCaseByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("get_by_name"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase fetched = getEntityByName(testCase.getFullyQualifiedName());
    assertEquals(testCase.getId(), fetched.getId());
    assertEquals(testCase.getName(), fetched.getName());
  }

  @Test
  void test_testCaseComputePassedFailedRowCount(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("compute_rows"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setComputePassedFailedRowCount(true);

    TestCase created = createEntity(request);
    assertTrue(created.getComputePassedFailedRowCount());
  }

  @Test
  void test_patchTestCaseComputePassedFailedRowCount(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("patch_compute"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setComputePassedFailedRowCount(true);
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertTrue(updated.getComputePassedFailedRowCount());
  }

  @Test
  void test_createTestCaseWithUseDynamicAssertion(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("dynamic_assertion"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setUseDynamicAssertion(true);

    TestCase created = createEntity(request);
    assertTrue(created.getUseDynamicAssertion());
  }

  @Test
  void test_updateTestCaseDisplayName(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("update_display"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setDisplayName("New Display Name");
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertEquals("New Display Name", updated.getDisplayName());
  }

  @Test
  void test_testCaseEntityFQN(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("fqn_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase.getFullyQualifiedName());
    assertTrue(testCase.getFullyQualifiedName().contains(testCase.getName()));
    assertTrue(testCase.getFullyQualifiedName().contains(table.getFullyQualifiedName()));
  }

  @Test
  void test_testCaseHasTestSuite(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("has_suite"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase.getTestSuite());
    assertNotNull(testCase.getTestSuite().getId());
  }

  @Test
  void test_listTestCasesWithPagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    List<UUID> created = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      created.add(
          TestCaseBuilder.create(client)
              .name(ns.prefix("page_test_" + i))
              .forTable(table)
              .testDefinition("tableRowCountToEqual")
              .parameter("value", String.valueOf((i + 1) * 100))
              .create()
              .getId());
    }

    List<UUID> paged = new ArrayList<>();
    String after = null;
    do {
      ListResponse<TestCase> page =
          client
              .testCases()
              .list(
                  new ListParams()
                      .setLimit(2)
                      .setAfter(after)
                      .addQueryParam("entityLink", tableEntityLink(table)));
      assertTrue(page.getData().size() <= 2);
      paged.addAll(idsOf(page));
      after = page.getPaging() == null ? null : page.getPaging().getAfter();
    } while (after != null);

    assertEquals(created.size(), paged.size(), "every test case is paged exactly once");
    assertTrue(paged.containsAll(created));
  }

  @Test
  void test_bulkAddTestCasesToLogicalTestSuiteByIds(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_ids_1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase testCase2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_ids_2"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    testCase1.setDescription("Edited before logical suite assignment");
    patchEntity(testCase1.getId().toString(), testCase1);
    testCase2.setDescription("Also edited before logical suite assignment");
    patchEntity(testCase2.getId().toString(), testCase2);

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_ids"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "ids");
    request.put(
        "selection",
        Map.of("ids", List.of(testCase1.getId().toString(), testCase2.getId().toString())));

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases/bulk",
            request,
            RequestOptions.builder().build());

    Awaitility.await("test cases added to logical suite and search index updated")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetched1 =
                  client.testCases().get(testCase1.getId().toString(), "testSuites");
              TestCase fetched2 =
                  client.testCases().get(testCase2.getId().toString(), "testSuites");

              assertNotNull(fetched1.getTestSuites());
              assertNotNull(fetched2.getTestSuites());
              assertTrue(
                  fetched1.getTestSuites().stream()
                      .anyMatch(ts -> ts.getId().equals(logicalSuite.getId())),
                  "testCase1 should belong to the logical suite");
              assertTrue(
                  fetched2.getTestSuites().stream()
                      .anyMatch(ts -> ts.getId().equals(logicalSuite.getId())),
                  "testCase2 should belong to the logical suite");
            });

    TestSuite updatedSuite = client.testSuites().get(logicalSuite.getId().toString(), "tests");
    assertNotNull(updatedSuite.getTests());
    assertEquals(2, updatedSuite.getTests().size());
    List<java.util.UUID> testIdsInSuite =
        updatedSuite.getTests().stream().map(ref -> ref.getId()).toList();
    assertTrue(testIdsInSuite.contains(testCase1.getId()));
    assertTrue(testIdsInSuite.contains(testCase2.getId()));

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("edited test cases added to logical suite are indexed")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                assertSearchDocContainsTestSuite(
                    queryTestCaseSearchSource(searchClient, testCase1.getId()),
                    logicalSuite.getId());
                assertSearchDocContainsTestSuite(
                    queryTestCaseSearchSource(searchClient, testCase2.getId()),
                    logicalSuite.getId());
              });
    }
  }

  @Test
  void test_bulkRemoveTestCasesFromLogicalTestSuite(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_remove_1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase testCase2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_remove_2"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_remove"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    addTestCasesToLogicalTestSuite(
        client, logicalSuite.getId(), List.of(testCase1.getId(), testCase2.getId()));

    bulkRemoveFromLogicalTestSuite(client, logicalSuite.getId(), List.of(testCase1.getId()));

    TestSuite suiteWithTests = client.testSuites().get(logicalSuite.getId().toString(), "tests");
    assertNotNull(suiteWithTests.getTests());
    assertEquals(1, suiteWithTests.getTests().size());
    assertEquals(testCase2.getId(), suiteWithTests.getTests().get(0).getId());

    TestCase removed = client.testCases().get(testCase1.getId().toString(), "testSuites");
    assertTrue(
        removed.getTestSuites().stream().noneMatch(ts -> ts.getId().equals(logicalSuite.getId())),
        "testCase1 should no longer belong to the logical suite");

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("test case removed from the logical suite is reindexed")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                assertSearchDocContainsTestSuite(
                    queryTestCaseSearchSource(searchClient, testCase2.getId()),
                    logicalSuite.getId());
                JsonNode removedSource = queryTestCaseSearchSource(searchClient, testCase1.getId());
                assertFalse(
                    searchDocContainsTestSuite(removedSource, logicalSuite.getId()),
                    "removed test case should not list the logical suite in search");
              });
    }
  }

  @Test
  void test_bulkRemoveIgnoresIdsTheLogicalSuiteDoesNotContain(TestNamespace ns) {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();

    // USER2 has no roles, so its only delete permission on these test cases comes from owning the
    // table they hang off. It cannot edit the logical suite, which is what makes this exercise the
    // per test case branch of the authorization check rather than the suite-wide one.
    Table ownedTable = createTable(ns);
    Table foreignTable = createTable(ns);
    Table fetchedOwnedTable = adminClient.tables().get(ownedTable.getId().toString(), "owners");
    fetchedOwnedTable.setOwners(List.of(shared.USER2_REF));
    adminClient.tables().update(fetchedOwnedTable.getId().toString(), fetchedOwnedTable);

    TestCase memberToRemove =
        TestCaseBuilder.create(adminClient)
            .name(ns.prefix("bulk_remove_member"))
            .forTable(ownedTable)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase memberToKeep =
        TestCaseBuilder.create(adminClient)
            .name(ns.prefix("bulk_remove_keep"))
            .forTable(ownedTable)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    // Never added to the suite, and owned by nobody, so USER2 cannot delete it either
    TestCase nonMember =
        TestCaseBuilder.create(adminClient)
            .name(ns.prefix("bulk_remove_non_member"))
            .forTable(foreignTable)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_remove_partial"));
    TestSuite logicalSuite = adminClient.testSuites().create(suiteReq);
    addTestCasesToLogicalTestSuite(
        adminClient, logicalSuite.getId(), List.of(memberToRemove.getId(), memberToKeep.getId()));

    // A member USER2 may remove, a test case the suite does not contain, and an id that does not
    // resolve at all. The last two are ignored instead of failing the whole request.
    bulkRemoveFromLogicalTestSuite(
        SdkClients.user2Client(),
        logicalSuite.getId(),
        List.of(memberToRemove.getId(), nonMember.getId(), UUID.randomUUID()));

    TestSuite suiteWithTests =
        adminClient.testSuites().get(logicalSuite.getId().toString(), "tests");
    assertNotNull(suiteWithTests.getTests());
    assertEquals(1, suiteWithTests.getTests().size());
    assertEquals(memberToKeep.getId(), suiteWithTests.getTests().get(0).getId());

    // A member USER2 cannot delete still fails, so the ids above were skipped because the suite
    // does not contain them and not because the authorization check stopped being applied
    addTestCasesToLogicalTestSuite(adminClient, logicalSuite.getId(), List.of(nonMember.getId()));
    assertThrows(
        Exception.class,
        () ->
            bulkRemoveFromLogicalTestSuite(
                SdkClients.user2Client(), logicalSuite.getId(), List.of(nonMember.getId())),
        "USER2 should not be able to remove a test case it has no delete permission on");
  }

  @Test
  void test_bulkAddAllRespectsSearchFilter(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table matchingTable = createTable(ns);
    Table otherTable = createTable(ns);

    TestCase matching1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("filtered_all_1"))
            .forTable(matchingTable)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    TestCase matching2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("filtered_all_2"))
            .forTable(matchingTable)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();
    TestCase excluded =
        TestCaseBuilder.create(client)
            .name(ns.prefix("filtered_all_other"))
            .forTable(otherTable)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Filtered "all" resolves matches from the search index, so the test cases must be
    // indexed before the bulk add runs.
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("test cases indexed before filtered bulk add")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                assertNotNull(queryTestCaseSearchSource(searchClient, matching1.getId()));
                assertNotNull(queryTestCaseSearchSource(searchClient, matching2.getId()));
                assertNotNull(queryTestCaseSearchSource(searchClient, excluded.getId()));
              });
    }

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_filtered_all"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "all");
    request.put(
        "selection",
        Map.of(
            "filter",
            Map.of(
                "entityLink",
                "<#E::table::" + matchingTable.getFullyQualifiedName() + ">",
                "includeAllTests",
                true)));

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases/bulk",
            request,
            RequestOptions.builder().build());

    Awaitility.await("only the filtered subset is added to the logical suite")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestSuite updated = client.testSuites().get(logicalSuite.getId().toString(), "tests");
              assertNotNull(updated.getTests());
              List<UUID> ids = updated.getTests().stream().map(ref -> ref.getId()).toList();
              assertEquals(2, ids.size(), "only the two matching-table test cases should be added");
              assertTrue(ids.contains(matching1.getId()));
              assertTrue(ids.contains(matching2.getId()));
              assertFalse(
                  ids.contains(excluded.getId()), "test case from other table must not be added");
            });
  }

  @Test
  void test_concurrentLogicalSuiteAddsPreserveEverySearchMembership(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("concurrent_logical_suites"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    List<TestSuite> logicalSuites =
        java.util.stream.IntStream.range(0, 6)
            .mapToObj(
                index ->
                    client
                        .testSuites()
                        .create(
                            new CreateTestSuite()
                                .withName(ns.prefix("concurrent_logical_suite_" + index))))
            .toList();
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<CompletableFuture<Void>> updates =
          logicalSuites.stream()
              .map(
                  suite ->
                      CompletableFuture.runAsync(
                          () -> {
                            try {
                              start.await();
                              addTestCasesToLogicalTestSuite(
                                  client, suite.getId(), List.of(testCase.getId()));
                            } catch (InterruptedException exception) {
                              Thread.currentThread().interrupt();
                              throw new IllegalStateException(exception);
                            }
                          },
                          executor))
              .toList();

      start.countDown();
      CompletableFuture.allOf(updates.toArray(CompletableFuture[]::new)).join();
    }

    TestCase fetched = client.testCases().get(testCase.getId().toString(), "testSuites");
    List<UUID> persistedSuiteIds = fetched.getTestSuites().stream().map(TestSuite::getId).toList();
    assertTrue(
        persistedSuiteIds.containsAll(logicalSuites.stream().map(TestSuite::getId).toList()));

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("every concurrent logical suite membership is indexed")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                JsonNode source = queryTestCaseSearchSource(searchClient, testCase.getId());
                logicalSuites.forEach(
                    suite -> assertSearchDocContainsTestSuite(source, suite.getId()));
                assertTrue(source.path("testSuitesRevision").asLong() >= logicalSuites.size());
              });
    }
  }

  @Test
  void test_concurrentLogicalSuiteTestAddsPreserveEverySearchTest(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    List<TestCase> testCases =
        java.util.stream.IntStream.range(0, 6)
            .mapToObj(
                index ->
                    TestCaseBuilder.create(client)
                        .name(ns.prefix("concurrent_logical_suite_test_" + index))
                        .forTable(table)
                        .testDefinition("tableRowCountToEqual")
                        .parameter("value", "100")
                        .create())
            .toList();
    TestSuite logicalSuite =
        client
            .testSuites()
            .create(new CreateTestSuite().withName(ns.prefix("concurrent_logical_suite_tests")));
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<CompletableFuture<Void>> updates =
          testCases.stream()
              .map(
                  testCase ->
                      CompletableFuture.runAsync(
                          () -> {
                            try {
                              start.await();
                              addTestCasesToLogicalTestSuite(
                                  client, logicalSuite.getId(), List.of(testCase.getId()));
                            } catch (InterruptedException exception) {
                              Thread.currentThread().interrupt();
                              throw new IllegalStateException(exception);
                            }
                          },
                          executor))
              .toList();

      start.countDown();
      CompletableFuture.allOf(updates.toArray(CompletableFuture[]::new)).join();
    }

    TestSuite fetched = client.testSuites().get(logicalSuite.getId().toString(), "tests");
    List<UUID> persistedTestCaseIds =
        fetched.getTests().stream().map(EntityReference::getId).toList();
    assertTrue(persistedTestCaseIds.containsAll(testCases.stream().map(TestCase::getId).toList()));

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("every concurrent logical suite test is indexed")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                JsonNode source = queryTestSuiteSearchSource(searchClient, logicalSuite.getId());
                testCases.forEach(
                    testCase -> assertSearchDocContainsTestCase(source, testCase.getId()));
                assertTrue(source.path("testsRevision").asLong() >= testCases.size());
              });
    }
  }

  @Test
  void test_bulkAddTestCasesToLogicalTestSuiteByIds_nonExistentTestCase(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_nonexistent"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "ids");
    request.put("selection", Map.of("ids", List.of(java.util.UUID.randomUUID().toString())));

    assertThrows(
        Exception.class,
        () ->
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/dataQuality/testCases/logicalTestCases/bulk",
                    request,
                    RequestOptions.builder().build()));
  }

  @Test
  void test_bulkAddTestCasesToLogicalTestSuiteByIds_basicSuiteRejected(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    CreateTestSuite basicSuiteReq = new CreateTestSuite();
    basicSuiteReq.setName(table.getFullyQualifiedName());
    basicSuiteReq.setBasicEntityReference(table.getFullyQualifiedName());
    TestSuite basicSuite = client.testSuites().create(basicSuiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", basicSuite.getId().toString());
    request.put("mode", "ids");
    request.put("selection", Map.of("ids", List.of(java.util.UUID.randomUUID().toString())));

    assertThrows(
        Exception.class,
        () ->
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/dataQuality/testCases/logicalTestCases/bulk",
                    request,
                    RequestOptions.builder().build()));
  }

  @Test
  // Adds every test case in the shared database to a suite, rewriting each one's search doc;
  // run alone so it cannot race another test's updates to its own test cases.
  @ResourceLock(value = Resources.GLOBAL, mode = ResourceAccessMode.READ_WRITE)
  void test_bulkAddAllTestCasesToLogicalTestSuite(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_all_1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase testCase2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_all_2"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_all"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "all");
    request.put("selection", Map.of());

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases/bulk",
            request,
            RequestOptions.builder().build());

    Awaitility.await("all test cases added to logical suite")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestSuite suiteWithTests =
                  client.testSuites().get(logicalSuite.getId().toString(), "tests");
              assertNotNull(suiteWithTests.getTests());
              assertTrue(
                  suiteWithTests.getTests().size() >= 2,
                  "Suite should contain at least the 2 created test cases, got "
                      + suiteWithTests.getTests().size());

              List<java.util.UUID> testIdsInSuite =
                  suiteWithTests.getTests().stream().map(ref -> ref.getId()).toList();
              assertTrue(
                  testIdsInSuite.contains(testCase1.getId()), "testCase1 should be in the suite");
              assertTrue(
                  testIdsInSuite.contains(testCase2.getId()), "testCase2 should be in the suite");

              TestCase fetched1 =
                  client.testCases().get(testCase1.getId().toString(), "testSuites");
              assertTrue(
                  fetched1.getTestSuites().stream()
                      .anyMatch(ts -> ts.getId().equals(logicalSuite.getId())),
                  "testCase1.testSuites should reference the logical suite");
            });
  }

  @Test
  // Adds every test case in the shared database to a suite, rewriting each one's search doc;
  // run alone so it cannot race another test's updates to its own test cases.
  @ResourceLock(value = Resources.GLOBAL, mode = ResourceAccessMode.READ_WRITE)
  void test_bulkAddAllTestCasesWithExcludeIds(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase included =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_exclude_inc"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase excluded =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_exclude_exc"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_exclude"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "all");
    request.put(
        "selection", Map.of("filter", Map.of("excludeIds", List.of(excluded.getId().toString()))));

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases/bulk",
            request,
            RequestOptions.builder().build());

    Awaitility.await("test cases added with exclusion applied")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestSuite suiteWithTests =
                  client.testSuites().get(logicalSuite.getId().toString(), "tests");
              assertNotNull(suiteWithTests.getTests());

              List<java.util.UUID> testIdsInSuite =
                  suiteWithTests.getTests().stream().map(ref -> ref.getId()).toList();

              assertTrue(
                  testIdsInSuite.contains(included.getId()),
                  "Included test case should be in the suite");
              assertFalse(
                  testIdsInSuite.contains(excluded.getId()),
                  "Excluded test case should NOT be in the suite");

              TestCase fetchedIncluded =
                  client.testCases().get(included.getId().toString(), "testSuites");
              assertTrue(
                  fetchedIncluded.getTestSuites().stream()
                      .anyMatch(ts -> ts.getId().equals(logicalSuite.getId())));

              TestCase fetchedExcluded =
                  client.testCases().get(excluded.getId().toString(), "testSuites");
              boolean excludedInSuite =
                  fetchedExcluded.getTestSuites() != null
                      && fetchedExcluded.getTestSuites().stream()
                          .anyMatch(ts -> ts.getId().equals(logicalSuite.getId()));
              assertFalse(
                  excludedInSuite,
                  "Excluded test case's testSuites should not reference the suite");
            });
  }

  @Test
  void test_bulkAddByIds_idempotent(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("bulk_idempotent_1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_bulk_idempotent"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "ids");
    request.put("selection", Map.of("ids", List.of(testCase.getId().toString())));

    RequestOptions options = RequestOptions.builder().build();

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/dataQuality/testCases/logicalTestCases/bulk", request, options);

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/dataQuality/testCases/logicalTestCases/bulk", request, options);

    TestSuite suiteWithTests = client.testSuites().get(logicalSuite.getId().toString(), "tests");
    assertNotNull(suiteWithTests.getTests());
    assertEquals(1, suiteWithTests.getTests().size(), "Test case should only appear once");
    assertEquals(testCase.getId(), suiteWithTests.getTests().get(0).getId());

    TestCase fetched = client.testCases().get(testCase.getId().toString(), "testSuites");
    long suiteCount =
        fetched.getTestSuites().stream()
            .filter(ts -> ts.getId().equals(logicalSuite.getId()))
            .count();
    assertEquals(1, suiteCount, "Test case should reference the suite exactly once");
  }

  @Test
  void test_deprecatedEndpointStillWorks(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("deprecated_ep_1"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_deprecated"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> legacyRequest = new HashMap<>();
    legacyRequest.put("testSuiteId", logicalSuite.getId().toString());
    legacyRequest.put("testCaseIds", List.of(testCase.getId().toString()));

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases",
            legacyRequest,
            RequestOptions.builder().build());

    Awaitility.await("deprecated endpoint adds test case")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestSuite suiteWithTests =
                  client.testSuites().get(logicalSuite.getId().toString(), "tests");
              assertNotNull(suiteWithTests.getTests());
              assertEquals(1, suiteWithTests.getTests().size());
              assertEquals(testCase.getId(), suiteWithTests.getTests().get(0).getId());

              TestCase fetched = client.testCases().get(testCase.getId().toString(), "testSuites");
              assertTrue(
                  fetched.getTestSuites().stream()
                      .anyMatch(ts -> ts.getId().equals(logicalSuite.getId())));
            });
  }

  @Test
  void test_putPreservesLogicalSuiteSearchMembership(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    CreateTestCase createRequest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("put_logical_suite"))
            .description("initial description")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .build();
    TestCase testCase = client.testCases().create(createRequest);

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_put_suite"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);
    addTestCasesToLogicalTestSuite(client, logicalSuite.getId(), List.of(testCase.getId()));

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("logical suite membership indexed before PUT")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () ->
                  assertSearchDocContainsTestSuite(
                      queryTestCaseSearchSource(searchClient, testCase.getId()),
                      logicalSuite.getId()));

      String updatedDescription = "updated via PUT " + System.currentTimeMillis();
      createRequest.setDescription(updatedDescription);
      client.testCases().upsert(createRequest);

      TestCase fetched = client.testCases().get(testCase.getId().toString(), "testSuites");
      // Read-your-write (DB + sync cache) is immediately consistent, so assert the PUT actually
      // applied here — this pins the failure to search propagation rather than a dropped update.
      assertEquals(
          updatedDescription,
          fetched.getDescription(),
          "PUT should apply the new description at the API level");
      assertTrue(
          fetched.getTestSuites().stream()
              .anyMatch(suite -> suite.getId().equals(logicalSuite.getId())),
          "PUT should preserve the logical suite graph relationship");

      // Search indexing runs synchronously post-commit, BUT a transient ES write failure falls back
      // to the async SearchIndexRetryQueue, so convergence is eventually-consistent, not strictly
      // bounded by the write returning. Poll generously (and ignore transient query hiccups) rather
      // than assuming the sync drain always wins on the first sample under heavy parallel load.
      Awaitility.await("PUT preserves logical suite membership in search")
          .atMost(SEARCH_CONVERGENCE_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                JsonNode source = queryTestCaseSearchSource(searchClient, testCase.getId());
                assertNotNull(source);
                assertEquals(updatedDescription, source.path("description").asText());
                assertSearchDocContainsTestSuite(source, logicalSuite.getId());
              });
    }
  }

  @Test
  void test_bulkAddMissingModeReturnsError(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(ns.prefix("logical_no_mode"));
    TestSuite logicalSuite = client.testSuites().create(suiteReq);

    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("selection", Map.of("ids", List.of(java.util.UUID.randomUUID().toString())));

    assertThrows(
        Exception.class,
        () ->
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/dataQuality/testCases/logicalTestCases/bulk",
                    request,
                    RequestOptions.builder().build()));
  }

  @Test
  void test_listTestCasesByEntityLink(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("by_entity1"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    TestCaseBuilder.create(client)
        .name(ns.prefix("by_entity2"))
        .forTable(table)
        .testDefinition("tableColumnCountToEqual")
        .parameter("columnCount", "2")
        .create();

    ListParams params =
        new ListParams()
            .setLimit(100)
            .addQueryParam("entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">");

    ListResponse<TestCase> testCases = client.testCases().list(params);
    assertTrue(testCases.getData().size() >= 2);
  }

  @Test
  void test_testCaseUniqueNamePerTable(TestNamespace ns) {
    Table table = createTable(ns);

    String testName = ns.prefix("unique_name");

    TestCaseBuilder.create(SdkClients.adminClient())
        .name(testName)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    assertThrows(
        Exception.class,
        () ->
            TestCaseBuilder.create(SdkClients.adminClient())
                .name(testName)
                .forTable(table)
                .testDefinition("tableColumnCountToEqual")
                .parameter("columnCount", "2")
                .create(),
        "Should not allow duplicate test name on same table");
  }

  @Test
  void test_columnNotNullTest(TestNamespace ns) {
    Table table = createTable(ns);
    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("not_null"));
    request.setEntityLink(columnLink);
    request.setTestDefinition("columnValuesToBeNotNull");
    request.setParameterValues(List.of());

    TestCase created = createEntity(request);
    assertEquals("columnValuesToBeNotNull", created.getTestDefinition().getName());
  }

  @Test
  void test_columnUniqueTest(TestNamespace ns) {
    Table table = createTable(ns);
    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("unique_col"));
    request.setEntityLink(columnLink);
    request.setTestDefinition("columnValuesToBeUnique");
    request.setParameterValues(List.of());

    TestCase created = createEntity(request);
    assertEquals("columnValuesToBeUnique", created.getTestDefinition().getName());
  }

  @Test
  void test_tableColumnCountTest(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("col_count"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    assertEquals("tableColumnCountToEqual", testCase.getTestDefinition().getName());
  }

  @Test
  void test_testCaseFQNFormat(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("fqn_format"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    String fqn = testCase.getFullyQualifiedName();
    assertTrue(fqn.contains(table.getFullyQualifiedName()));
    assertTrue(fqn.contains(testCase.getName()));
  }

  @Test
  void test_testCaseTestSuiteIsExecutable(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("executable"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase.getTestSuite());

    Map<String, String> params = new HashMap<>();
    params.put("fields", "executable");
    TestCase fetchedWithFields = getEntityWithFields(testCase.getId().toString(), "testSuite");
    assertNotNull(fetchedWithFields.getTestSuite());
  }

  @Test
  void test_updateTestCaseOwner(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("update_owner"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase);
  }

  @Test
  void test_testCaseGetById(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("get_by_id"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase fetched = getEntity(testCase.getId().toString());
    assertEquals(testCase.getId(), fetched.getId());
    assertEquals(testCase.getName(), fetched.getName());
    assertEquals(testCase.getFullyQualifiedName(), fetched.getFullyQualifiedName());
  }

  @Test
  void test_testCaseWithDomains(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("domains_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase);

    testCase.setDomains(List.of(testDomain().getEntityReference()));
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);

    TestCase fetched = getEntityWithFields(updated.getId().toString(), "domains");
    assertNotNull(fetched.getDomains());
    assertFalse(fetched.getDomains().isEmpty());
    assertEquals(testDomain().getId(), fetched.getDomains().get(0).getId());
  }

  @Test
  void test_deleteTableDeletesTestCases(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("cascade_delete_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    String testCaseId = testCase.getId().toString();

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    SdkClients.adminClient().tables().delete(table.getId().toString(), params);

    assertThrows(
        Exception.class,
        () -> getEntity(testCaseId),
        "Test case should be deleted when table is deleted");
  }

  @Test
  void test_deleteTableCascadesTestSuiteAndTestCases(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase firstCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("cascade_first"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase secondCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("cascade_second"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "200")
            .create();

    TestCase loaded = client.testCases().get(firstCase.getId().toString(), "testSuite");
    assertNotNull(loaded.getTestSuite(), "Test case must have an executable test suite");
    String testSuiteId = loaded.getTestSuite().getId().toString();

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(table.getId().toString(), params);

    assertThrows(
        Exception.class,
        () -> getEntity(firstCase.getId().toString()),
        "First test case should be deleted along with the table");
    assertThrows(
        Exception.class,
        () -> getEntity(secondCase.getId().toString()),
        "Second test case should be deleted along with the table");
    assertThrows(
        Exception.class,
        () -> client.testSuites().get(testSuiteId),
        "Executable test suite should be deleted along with the table");
  }

  @Test
  void test_listTestCasesReturnsTestSuiteFieldAfterCascade(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table tableA = createTable(ns);
    Table tableB = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("listing_tolerance_a"))
        .forTable(tableA)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    TestCase keepCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("listing_tolerance_b"))
            .forTable(tableB)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "200")
            .create();

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(tableA.getId().toString(), params);

    String entityLink = String.format("<#E::table::%s>", tableB.getFullyQualifiedName());
    ListResponse<TestCase> listed =
        client
            .testCases()
            .list(
                new ListParams()
                    .setLimit(100)
                    .addQueryParam("entityLink", entityLink)
                    .addQueryParam("fields", "testSuite"));

    assertNotNull(listed);
    assertTrue(
        listed.getData().stream().anyMatch(tc -> tc.getId().equals(keepCase.getId())),
        "Surviving test case should still be returned with testSuite field");
    listed.getData().stream()
        .filter(tc -> tc.getId().equals(keepCase.getId()))
        .findFirst()
        .ifPresent(
            tc -> assertNotNull(tc.getTestSuite(), "Surviving test case must keep its test suite"));
  }

  @Test
  void test_recursiveHardDeleteCascadesPastResolutionStatusChildren(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    List<UUID> testCaseIds = new ArrayList<>();
    List<UUID> statusIds = new ArrayList<>();
    List<UUID> stateIds = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      TestCase testCase =
          TestCaseBuilder.create(client)
              .name(ns.prefix("tcrs_cascade_delete_" + i))
              .forTable(table)
              .testDefinition("tableRowCountToEqual")
              .parameter("value", "100")
              .create();
      testCaseIds.add(testCase.getId());

      CreateTestCaseResolutionStatus newStatus = new CreateTestCaseResolutionStatus();
      newStatus.setTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New);
      newStatus.setTestCaseReference(testCase.getFullyQualifiedName());
      var status = client.testCaseResolutionStatuses().create(newStatus);
      statusIds.add(status.getId());
      stateIds.add(status.getStateId());
      assertEquals(
          1, countRowsById("test_case_resolution_status_time_series", status.getId().toString()));
      assertEquals(1, countIncidentRows(status.getStateId()));
    }

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(table.getId().toString(), params);

    for (UUID testCaseId : testCaseIds) {
      assertEquals(0, countRowsById("test_case", testCaseId.toString()));
    }
    Awaitility.await("incident children reaped after ancestor deletion")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              for (UUID statusId : statusIds) {
                assertEquals(
                    0,
                    countRowsById("test_case_resolution_status_time_series", statusId.toString()),
                    "Ancestor deletion must eventually remove incident history");
                assertEquals(0, countRelationshipsTo(statusId));
              }
              for (UUID stateId : stateIds) {
                assertEquals(
                    0,
                    countIncidentRows(stateId),
                    "Ancestor deletion must eventually remove the incident summary");
              }
            });
  }

  @Test
  void test_hardDeleteReapsResolutionStatusChildren(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("tcrs_reap_children"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    CreateTestCaseResolutionStatus newStatus = new CreateTestCaseResolutionStatus();
    newStatus.setTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New);
    newStatus.setTestCaseReference(testCase.getFullyQualifiedName());
    org.openmetadata.schema.tests.type.TestCaseResolutionStatus status =
        client.testCaseResolutionStatuses().create(newStatus);
    UUID statusId = status.getId();

    assertEquals(
        1,
        countRowsById("test_case_resolution_status_time_series", statusId.toString()),
        "resolution-status time-series row should exist before delete");
    assertEquals(
        1, countRelationshipsTo(statusId), "parentOf relationship should exist before delete");
    assertEquals(
        1, countIncidentRows(status.getStateId()), "incident summary should exist before delete");

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.testCases().delete(testCase.getId().toString(), params);

    Awaitility.await("resolution-status children reaped after hard delete")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              assertEquals(
                  0,
                  countRowsById("test_case_resolution_status_time_series", statusId.toString()),
                  "resolution-status time-series row must be hard deleted with its test case");
              assertEquals(
                  0,
                  countRelationshipsTo(statusId),
                  "parentOf relationship must be cleaned up, otherwise it is left orphaned");
              assertEquals(
                  0,
                  countIncidentRows(status.getStateId()),
                  "incident summary must be deleted with the incident's last record");
            });
  }

  private int countIncidentRows(UUID stateId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM test_case_incident WHERE stateId = :stateId")
                    .bind("stateId", stateId.toString())
                    .mapTo(Integer.class)
                    .one());
  }

  private int countRowsById(String tableName, String id) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM " + tableName + " WHERE id = :id")
                    .bind("id", id)
                    .mapTo(Integer.class)
                    .one());
  }

  private int countRelationshipsTo(UUID toId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM entity_relationship WHERE toId = :id")
                    .bind("id", toId.toString())
                    .mapTo(Integer.class)
                    .one());
  }

  @Test
  void test_testCaseInheritsFromTestDefinition(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("inherits_def_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    assertNotNull(testCase.getTestDefinition());
    assertNotNull(testCase.getTestDefinition().getId());
    assertEquals("tableRowCountToEqual", testCase.getTestDefinition().getName());
  }

  @Test
  void test_updateTestCaseParameters(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create test case with tableRowCountToBeBetween (requires minValue and maxValue)
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("update_params_test"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "50")
            .parameter("maxValue", "100")
            .create();

    // Update the parameter values (not the definition)
    testCase.setParameterValues(
        List.of(
            new org.openmetadata.schema.tests.TestCaseParameterValue()
                .withName("minValue")
                .withValue("25"),
            new org.openmetadata.schema.tests.TestCaseParameterValue()
                .withName("maxValue")
                .withValue("200")));

    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertNotNull(updated.getParameterValues());
    assertTrue(
        updated.getParameterValues().stream()
            .anyMatch(p -> "maxValue".equals(p.getName()) && "200".equals(p.getValue())));
  }

  @Test
  void test_testCaseInheritedFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("inherited_fields_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase fetchedWithFields =
        client.testCases().get(testCase.getId().toString(), "testSuite,testDefinition,owners");

    assertNotNull(fetchedWithFields.getTestSuite());
    assertNotNull(fetchedWithFields.getTestDefinition());
  }

  @Test
  void test_testCaseInheritsTableTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    Table table = createTable(ns, List.of(shared.PII_SENSITIVE_TAG_LABEL));

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("inherits_table_tags"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase fetchedWithTags = client.testCases().get(testCase.getId().toString(), "tags");
    assertNotNull(fetchedWithTags.getTags());
    assertTrue(
        fetchedWithTags.getTags().stream()
            .anyMatch(
                tag ->
                    shared.PII_SENSITIVE_TAG_LABEL.getTagFQN().equalsIgnoreCase(tag.getTagFQN())));
  }

  // Every read path decides masking through the one resolution of the link's column; this test
  // walks the paths once, the link forms below check that resolution on a single read.
  @Test
  void test_piiColumnLinksAreMaskedAcrossReadPaths(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    User owner = UserTestFactory.createUser(ns, "pii_test_owner");
    User reader = UserTestFactory.createUser(ns, "pii_test_reader");
    OpenMetadataClient readerClient =
        SdkClients.createClient(reader.getEmail(), reader.getEmail(), new String[] {});
    Table table = createPiiColumnTable(ns, "ssn", List.of(owner.getEntityReference()));
    TestCase testCase = createPiiColumnTestCase(ns, table, "ssn");
    TestCaseResult createdResult =
        admin
            .testCaseResults()
            .create(
                testCase.getFullyQualifiedName(),
                new CreateTestCaseResult()
                    .withTimestamp(System.currentTimeMillis())
                    .withTestCaseStatus(TestCaseStatus.Failed)
                    .withResult("Sensitive failure")
                    .withTestResultValue(
                        List.of(
                            new TestResultValue()
                                .withName("actual")
                                .withValue("Sensitive measure"))));

    assertPiiColumnTag(admin.testCases().get(testCase.getId().toString(), "tags"));
    assertMaskedTestCase(
        readerClient.testCases().get(testCase.getId().toString(), "testCaseResult"), testCase);
    assertMaskedTestCase(
        readerClient.testCases().getByName(testCase.getFullyQualifiedName(), "testCaseResult"),
        testCase);
    assertMaskedTestCase(
        readerClient.testCases().getVersion(testCase.getId(), testCase.getVersion()), testCase);
    EntityHistory history =
        readerClient
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                getResourcePath() + testCase.getId() + "/versions",
                null,
                EntityHistory.class);
    assertFalse(history.getVersions().isEmpty());
    history
        .getVersions()
        .forEach(
            version ->
                assertMaskedTestCase(
                    JsonUtils.readOrConvertValue(version, TestCase.class), testCase));
    ListResponse<TestCaseResult> resultsResponse =
        readerClient.testCaseResults().get(testCase.getFullyQualifiedName());
    assertEquals(1, resultsResponse.getData().size());
    for (TestCaseResult item : resultsResponse.getData()) {
      assertEquals(testCase.getFullyQualifiedName(), item.getTestCaseFQN());
      assertNull(item.getResult());
    }

    Awaitility.await("all test case read paths mask PII")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertAll(
                    () -> {
                      TestCase complete =
                          admin.testCases().get(testCase.getId().toString(), "incidentStatus");
                      assertNotNull(complete.getIncidentStatus());
                      assertTrue(
                          complete
                              .getIncidentStatus()
                              .getFailureSummary()
                              .contains("Sensitive failure"));
                      TestCase projected =
                          readerClient
                              .testCases()
                              .get(testCase.getId().toString(), "incidentStatus");
                      assertNull(projected.getIncidentStatus());
                      assertFalse(JsonUtils.pojoToJson(projected).contains("Sensitive failure"));
                    },
                    () -> {
                      for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST)) {
                        assertThrows(
                            InvalidRequestException.class,
                            () ->
                                aggregateTestCase(
                                    readerClient,
                                    "test_case_search_index",
                                    testCase.getId(),
                                    "testCaseResult.testResultValue.value.keyword",
                                    method));
                        String visible =
                            aggregateTestCase(
                                readerClient,
                                "test_case_search_index",
                                testCase.getId(),
                                "name.keyword",
                                method);
                        assertTrue(visible.contains(testCase.getName()));
                        assertFalse(visible.contains("Sensitive description"));
                      }
                    },
                    () ->
                        assertFalse(
                            searchTestHit(
                                    readerClient,
                                    "test_case_search_index",
                                    testCase.getId(),
                                    "_score",
                                    true)
                                .has("_explanation")),
                    () ->
                        assertMaskedTestCase(
                            JsonUtils.convertValueLenient(
                                JsonUtils.readTree(
                                        readerClient
                                            .getHttpClient()
                                            .executeForString(
                                                HttpMethod.GET,
                                                "/v1/search/fieldQuery",
                                                null,
                                                RequestOptions.builder()
                                                    .queryParam("index", "test_case_search_index")
                                                    .queryParam("fieldName", "id.keyword")
                                                    .queryParam(
                                                        "fieldValue", testCase.getId().toString())
                                                    .build()))
                                    .path("hits")
                                    .path("hits")
                                    .get(0)
                                    .path("_source"),
                                TestCase.class),
                            testCase),
                    () ->
                        assertThrows(
                            InvalidRequestException.class,
                            () ->
                                searchTestHit(
                                    readerClient,
                                    "test_case_search_index",
                                    testCase.getId(),
                                    "testCaseResult.testResultValue.value.keyword")),
                    () -> {
                      for (String path :
                          List.of(getResourcePath(), getResourcePath() + "search/list")) {
                        TestCase listed = readLinkedTestCase(readerClient, path, table);
                        assertMaskedTestCase(listed, testCase);
                        assertPiiColumnTag(listed);
                      }
                    },
                    () ->
                        assertMaskedTestCase(
                            JsonUtils.convertValueLenient(
                                searchTestHit(
                                        readerClient, "test_case_search_index", testCase.getId())
                                    .path("_source"),
                                TestCase.class),
                            testCase),
                    () ->
                        assertFalse(
                            searchTestHit(
                                    readerClient,
                                    "test_case_result_search_index",
                                    createdResult.getId())
                                .path("_source")
                                .has("result")),
                    () -> {
                      ListResponse<TestCaseResult> searchedResults =
                          readerClient
                              .testCaseResults()
                              .searchList(
                                  new ListParams()
                                      .addFilter("testCaseFQN", testCase.getFullyQualifiedName()));
                      assertEquals(1, searchedResults.getData().size());
                      for (TestCaseResult item : searchedResults.getData()) {
                        assertEquals(testCase.getFullyQualifiedName(), item.getTestCaseFQN());
                        assertNull(item.getResult());
                      }
                    },
                    () -> {
                      TestCaseResult latest =
                          readerClient
                              .getHttpClient()
                              .execute(
                                  HttpMethod.GET,
                                  getResourcePath() + "testCaseResults/search/latest",
                                  null,
                                  TestCaseResult.class,
                                  RequestOptions.builder()
                                      .queryParam("testCaseFQN", testCase.getFullyQualifiedName())
                                      .build());
                      assertNotNull(latest);
                      assertNull(latest.getResult());
                    }));

    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getEmail(), owner.getEmail(), new String[] {});
    for (OpenMetadataClient privileged : List.of(admin, ownerClient, SdkClients.botClient())) {
      TestCase visible =
          privileged.testCases().get(testCase.getId().toString(), "testCaseResult,incidentStatus");
      assertEquals("Sensitive description", visible.getDescription());
      assertEquals(testCase.getParameterValues(), visible.getParameterValues());
      assertEquals("Sensitive failure", visible.getTestCaseResult().getResult());
      assertTrue(visible.getIncidentStatus().getFailureSummary().contains("Sensitive failure"));
      for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST)) {
        assertTrue(
            aggregateTestCase(
                    privileged,
                    "test_case_search_index",
                    testCase.getId(),
                    "testCaseResult.testResultValue.value.keyword",
                    method)
                .contains("Sensitive measure"));
      }
      assertTrue(
          searchTestHit(privileged, "test_case_search_index", testCase.getId(), "_score", true)
              .path("_explanation")
              .toString()
              .contains("description:"));
      assertEquals(
          "Sensitive measure",
          searchTestHit(
                  privileged,
                  "test_case_search_index",
                  testCase.getId(),
                  "testCaseResult.testResultValue.value.keyword")
              .path("sort")
              .get(0)
              .asText());
      assertEquals(
          "Sensitive description",
          searchTestHit(privileged, "test_case_search_index", testCase.getId())
              .path("_source")
              .path("description")
              .asText());
      assertEquals(
          "Sensitive failure",
          JsonUtils.convertObjects(
                  privileged.testCaseResults().get(testCase.getFullyQualifiedName()).getData(),
                  TestCaseResult.class)
              .getFirst()
              .getResult());
    }
  }

  @ParameterizedTest(name = "column {0} linked as {1}")
  @CsvSource({"ssn, SSN", "contact.ssn, contact.ssn", "ssn, ssn::description"})
  void test_piiColumnLinkFormResolvesToTheTaggedColumn(
      String columnName, String linkedColumn, TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    User reader = UserTestFactory.createUser(ns, "pii_link_reader");
    OpenMetadataClient readerClient =
        SdkClients.createClient(reader.getEmail(), reader.getEmail(), new String[] {});
    Table table = createPiiColumnTable(ns, columnName, List.of());
    TestCase testCase = createPiiColumnTestCase(ns, table, linkedColumn);
    addTestCaseResult(admin, testCase, TestCaseStatus.Failed, 1L);

    assertPiiColumnTag(admin.testCases().get(testCase.getId().toString(), "tags"));
    assertMaskedTestCase(
        readerClient.testCases().get(testCase.getId().toString(), "testCaseResult"), testCase);
  }

  private Table createPiiColumnTable(
      TestNamespace ns, String columnName, List<EntityReference> owners) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    table.setColumns(
        List.of(
            new Column()
                .withName(columnName)
                .withDataType(ColumnDataType.STRING)
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN(PIIMasker.SENSITIVE_PII_TAG)
                            .withSource(TagLabel.TagSource.CLASSIFICATION)))));
    table.setOwners(owners);
    admin.tables().update(table.getId().toString(), table);
    Table storedTable = admin.tables().get(table.getId().toString(), "columns,tags");
    assertTrue(
        storedTable.getColumns().getFirst().getTags().stream()
            .anyMatch(tag -> PIIMasker.SENSITIVE_PII_TAG.equals(tag.getTagFQN())),
        "The column must carry the tag used by the PII masker");
    ns.trackRoot(Entity.DATABASE_SERVICE, table.getService().getId());
    return table;
  }

  private static TestCase createPiiColumnTestCase(
      TestNamespace ns, Table table, String linkedColumn) {
    TestCase testCase =
        SdkClients.adminClient()
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.prefix("pii_column_link"))
                    .withDescription("Sensitive description")
                    .withEntityLink(
                        "<#E::table::"
                            + table.getFullyQualifiedName()
                            + "::columns::"
                            + linkedColumn
                            + ">")
                    .withTestDefinition("columnValuesToMatchRegex")
                    .withParameterValues(
                        List.of(
                            new TestCaseParameterValue().withName("regex").withValue("^078-"))));
    ns.trackRoot(Entity.TEST_CASE, testCase);
    return testCase;
  }

  @Test
  void test_piiColumnTestCaseStaysMaskedAfterColumnSchemaDrift(TestNamespace ns) {
    // Reproduces the schema-drift exploit: a PII-tagged column carries a column test case and
    // results; the table is then re-ingested without that column (rename/drop), which deletes
    // the column's tags and leaves the test case with a dangling entityLink. While the table
    // resolves, the column path no longer does — the masking decision must fail closed for the
    // PII-restricted reader, exactly like a hard-deleted table does, while authorized callers
    // still see the full case.
    OpenMetadataClient admin = SdkClients.adminClient();
    User owner = UserTestFactory.createUser(ns, "pii_orphan_owner");
    User reader = UserTestFactory.createUser(ns, "pii_orphan_reader");
    OpenMetadataClient readerClient =
        SdkClients.createClient(reader.getEmail(), reader.getEmail(), new String[] {});
    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getEmail(), owner.getEmail(), new String[] {});

    Table table = createTable(ns);
    table.setColumns(
        List.of(
            new Column()
                .withName("ssn")
                .withDataType(ColumnDataType.STRING)
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN(PIIMasker.SENSITIVE_PII_TAG)
                            .withSource(TagLabel.TagSource.CLASSIFICATION))),
            new Column().withName("email").withDataType(ColumnDataType.STRING)));
    table.setOwners(List.of(owner.getEntityReference()));
    admin.tables().update(table.getId().toString(), table);
    ns.trackRoot(Entity.DATABASE_SERVICE, table.getService().getId());

    TestCase testCase =
        admin
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.prefix("pii_column_orphan"))
                    .withDescription("Sensitive description")
                    .withEntityLink(
                        "<#E::table::" + table.getFullyQualifiedName() + "::columns::ssn>")
                    .withTestDefinition("columnValuesToMatchRegex")
                    .withParameterValues(
                        List.of(
                            new TestCaseParameterValue().withName("regex").withValue("^078-"))));
    ns.trackRoot(Entity.TEST_CASE, testCase);
    admin
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(TestCaseStatus.Failed)
                .withResult("Sensitive failure")
                .withTestResultValue(
                    List.of(
                        new TestResultValue().withName("actual").withValue("Sensitive measure"))));

    // Sanity check: while the column still exists with its PII tag, the reader projection
    // and results are masked the same way the existing pii-column guard asserts they are.
    assertMaskedTestCase(
        readerClient.testCases().get(testCase.getId().toString(), "testCaseResult"), testCase);
    List<TestCaseResult> liveResults =
        JsonUtils.convertObjects(
            readerClient.testCaseResults().get(testCase.getFullyQualifiedName()).getData(),
            TestCaseResult.class);
    assertEquals(1, liveResults.size());
    assertNull(liveResults.getFirst().getResult());

    // Schema drift: the table is re-ingested with the `ssn` column dropped. This deletes the
    // column's tags via deleteTagsByTarget (see EntityRepository.ColumnEntityUpdater), but the
    // test case and its results survive with a dangling `entityLink`.
    Table drifted = admin.tables().get(table.getId().toString(), "columns,tags");
    drifted.setColumns(
        new ArrayList<>(
            List.of(new Column().withName("email").withDataType(ColumnDataType.STRING))));
    admin.tables().update(drifted.getId().toString(), drifted);
    Table persistedAfterDrift = admin.tables().get(table.getId().toString(), "columns,tags");
    assertTrue(
        persistedAfterDrift.getColumns().stream().noneMatch(c -> "ssn".equals(c.getName())),
        "The `ssn` column must be gone after the schema drift");

    // The PII-restricted reader still sees every read path masked — fail closed for the
    // unresolved column path, exactly like a hard-deleted table.
    assertMaskedTestCase(
        readerClient.testCases().get(testCase.getId().toString(), "testCaseResult"), testCase);
    assertMaskedTestCase(
        readerClient.testCases().getByName(testCase.getFullyQualifiedName(), "testCaseResult"),
        testCase);
    List<TestCaseResult> orphanResults =
        JsonUtils.convertObjects(
            readerClient.testCaseResults().get(testCase.getFullyQualifiedName()).getData(),
            TestCaseResult.class);
    assertEquals(1, orphanResults.size());
    assertNull(orphanResults.getFirst().getResult());

    TestCaseResult latest =
        readerClient
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                getResourcePath() + "testCaseResults/search/latest",
                null,
                TestCaseResult.class,
                RequestOptions.builder()
                    .queryParam("testCaseFQN", testCase.getFullyQualifiedName())
                    .build());
    assertNotNull(latest);
    assertNull(latest.getResult());

    TestCase listed =
        readLinkedTestCase(
            readerClient, getResourcePath(), admin.tables().get(table.getId().toString(), "tags"));
    assertMaskedTestCase(listed, testCase);

    // Authorized callers (admin and owner) still see the full case and results — the stricter
    // default only applies to PII-restricted users.
    for (OpenMetadataClient privileged : List.of(admin, ownerClient)) {
      TestCase visible =
          privileged.testCases().get(testCase.getId().toString(), "testCaseResult,incidentStatus");
      assertEquals("Sensitive description", visible.getDescription());
      assertEquals(testCase.getParameterValues(), visible.getParameterValues());
      assertEquals(
          "Sensitive failure",
          JsonUtils.convertObjects(
                  privileged.testCaseResults().get(testCase.getFullyQualifiedName()).getData(),
                  TestCaseResult.class)
              .getFirst()
              .getResult());
    }
  }

  @Test
  void test_piiColumnTestCaseIsMaskedInEmptyAndNonEmptyPatchResponses(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    Table tagged = admin.tables().get(table.getId().toString(), "columns");
    Column column =
        tagged.getColumns().stream()
            .filter(candidate -> "name".equals(candidate.getName()))
            .findFirst()
            .orElseThrow();
    column.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(PIIMasker.SENSITIVE_PII_TAG)
                .withSource(TagLabel.TagSource.CLASSIFICATION)));
    admin.tables().update(table.getId().toString(), tagged);
    TestCase created =
        admin
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.prefix("pii_patch"))
                    .withDescription("Stored description")
                    .withEntityLink(
                        "<#E::table::%s::columns::%s>"
                            .formatted(table.getFullyQualifiedName(), column.getName()))
                    .withTestDefinition("columnValuesToMatchRegex")
                    .withParameterValues(
                        List.of(
                            new TestCaseParameterValue().withName("regex").withValue("^[A-Z]+$"))));
    addTestCaseResult(admin, created, TestCaseStatus.Failed, 3L);
    String path = TestCaseResource.COLLECTION_PATH + created.getId();
    var patch = JsonUtils.getObjectMapper().createArrayNode();
    OpenMetadataClient editor =
        clientGrantedOnTestCase(ns.shortPrefix("piiPatchEditor"), MetadataOperation.EDIT_ALL);

    assertMaskedTestCase(
        editor.getHttpClient().execute(HttpMethod.PATCH, path, patch, TestCase.class), created);

    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/description")
        .put("value", "Edited description");
    TestCase updated =
        editor.getHttpClient().execute(HttpMethod.PATCH, path, patch, TestCase.class);
    assertMaskedTestCase(updated, created);
    assertNull(updated.getChangeDescription());
    assertNull(updated.getIncrementalChangeDescription());
    assertEquals(
        "Edited description", admin.testCases().get(created.getId().toString()).getDescription());
  }

  private static void assertMaskedTestCase(TestCase masked, TestCase original) {
    assertEquals(original.getName() + " [MASKED]", masked.getName());
    assertEquals(original.getId(), masked.getId());
    assertNull(masked.getDescription());
    assertTrue(nullOrEmpty(masked.getParameterValues()));
    assertNull(masked.getTestCaseResult());
    assertNull(masked.getIncidentStatus());
  }

  private static void assertPiiColumnTag(TestCase testCase) {
    assertTrue(
        testCase.getTags().stream()
            .anyMatch(tag -> PIIMasker.SENSITIVE_PII_TAG.equals(tag.getTagFQN())));
  }

  private static TestCase readLinkedTestCase(OpenMetadataClient client, String path, Table table) {
    String json =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                path,
                null,
                RequestOptions.builder()
                    .queryParam("entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">")
                    .queryParam("includeAllTests", "true")
                    .queryParam("fields", "tags,testCaseResult,incidentStatus")
                    .build());
    List<TestCase> tests = JsonUtils.readValue(json, TestCaseResource.TestCaseList.class).getData();
    assertEquals(1, tests.size());
    return tests.getFirst();
  }

  private static JsonNode searchTestHit(OpenMetadataClient client, String index, UUID id) {
    return searchTestHit(client, index, id, "_score");
  }

  private static String aggregateTestCase(
      OpenMetadataClient client, String index, UUID id, String field, HttpMethod method) {
    if (method == HttpMethod.POST) {
      return client
          .getHttpClient()
          .executeForString(
              method,
              "/v1/search/aggregate",
              new AggregationRequest()
                  .withIndex(index)
                  .withQuery("id:" + id)
                  .withFieldName(field)
                  .withFieldValue(".*")
                  .withSourceFields(List.of("name", "description", "entityLink")));
    }
    return client
        .getHttpClient()
        .executeForString(
            method,
            "/v1/search/aggregate",
            null,
            RequestOptions.builder()
                .queryParam("index", index)
                .queryParam("q", "id:" + id)
                .queryParam("field", field)
                .queryParam("value", ".*")
                .queryParam("sourceFields", "name,description,entityLink")
                .build());
  }

  private static JsonNode searchTestHit(
      OpenMetadataClient client, String index, UUID id, String sortField) {
    return searchTestHit(client, index, id, sortField, false);
  }

  private static JsonNode searchTestHit(
      OpenMetadataClient client, String index, UUID id, String sortField, boolean explain) {
    // The dedicated test case builder omits explanations; global search returns them.
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("index", explain ? "all" : index)
            .queryParam("q", "id:" + id)
            .queryParam("sort_field", sortField);
    if (explain) {
      options
          .queryParam("explain", "true")
          .queryParam("fetch_source", "false")
          .queryParam(
              "query_filter",
              "{\"query\":{\"wildcard\":{\"description\":{\"value\":\"*\",\"rewrite\":\"scoring_boolean\"}}}}");
    }
    String json =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/search/query", null, options.build());
    JsonNode hits = JsonUtils.readTree(json).path("hits").path("hits");
    assertEquals(1, hits.size());
    return hits.get(0);
  }

  @Test
  void test_testCaseWithInspectionQuery(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("inspection_query_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    String inspectionQuery = "SELECT * FROM " + table.getName() + " WHERE id IS NULL";
    testCase.setInspectionQuery(inspectionQuery);

    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertEquals(inspectionQuery, updated.getInspectionQuery());
  }

  @Test
  void test_testCaseEntityStatus(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("entity_status_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setEntityStatus(org.openmetadata.schema.type.EntityStatus.APPROVED);
    TestCase updated = patchEntity(testCase.getId().toString(), testCase);
    assertEquals(org.openmetadata.schema.type.EntityStatus.APPROVED, updated.getEntityStatus());
  }

  @Test
  void post_testWithCaseInsensitiveColumnName_200_OK(TestNamespace ns) {
    // Test case column validation is case-insensitive (see TestCaseRepository.java line 638)
    // So "ID" should match column "id" and the request should succeed
    Table table = createTable(ns);

    String caseInsensitiveColumnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "ID");

    CreateTestCase createRequest = new CreateTestCase();
    createRequest.setName(ns.prefix("case_insensitive_column"));
    createRequest.setEntityLink(caseInsensitiveColumnLink);
    createRequest.setTestDefinition("columnValuesToBeBetween");
    createRequest.setParameterValues(
        List.of(new TestCaseParameterValue().withName("minValue").withValue("1")));

    // Should succeed because column validation is case-insensitive
    TestCase created = createEntity(createRequest);
    assertNotNull(created, "Test case should be created with case-insensitive column match");
  }

  // ===================================================================
  // MIGRATED TESTS FROM TestCaseResourceTest
  // ===================================================================

  @Test
  void test_createMany(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create two tables for the test cases
    Table table1 = createTable(ns);
    Table table2 = createTableWithName(ns, "table2");

    String tableLink1 = "<#E::table::" + table1.getFullyQualifiedName() + ">";
    String tableLink2 = "<#E::table::" + table2.getFullyQualifiedName() + ">";

    // Create 10 test cases, alternating between tables
    java.util.List<CreateTestCase> createRequests = new java.util.ArrayList<>();
    for (int i = 0; i < 10; i++) {
      CreateTestCase request = new CreateTestCase();
      request.setName(ns.prefix("bulk_test_" + i));
      request.setDescription("Bulk test case " + i);
      request.setEntityLink(i % 2 == 0 ? tableLink1 : tableLink2);
      request.setTestDefinition("tableRowCountToEqual");
      request.setParameterValues(
          List.of(new TestCaseParameterValue().withName("value").withValue("100")));
      createRequests.add(request);
    }

    // Use the createMany API
    List<TestCase> createdTestCases = client.testCases().createMany(createRequests);

    // Verify all 10 were created
    assertEquals(10, createdTestCases.size());

    // Verify each test case exists and has correct entity link
    for (int i = 0; i < createdTestCases.size(); i++) {
      TestCase testCase = createdTestCases.get(i);
      assertNotNull(testCase.getId());
      assertNotNull(testCase.getFullyQualifiedName());

      // Fetch and verify
      TestCase fetched = client.testCases().get(testCase.getId().toString());
      assertNotNull(fetched);
      assertEquals(createRequests.get(i).getName(), fetched.getName());
    }
  }

  @Test
  void test_addInspectionQueryViaAPI(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create a test case
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("inspection_query_api_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Set inspection query using the API
    String inspectionQuery = "SELECT * FROM " + table.getName() + " WHERE status = 'FAILED'";
    TestCase updatedTestCase =
        client.testCases().setInspectionQuery(testCase.getId().toString(), inspectionQuery);

    // Verify the inspection query was set
    assertNotNull(updatedTestCase);
    assertEquals(inspectionQuery, updatedTestCase.getInspectionQuery());

    // Fetch and verify it persisted
    TestCase fetched = client.testCases().get(testCase.getId().toString());
    assertEquals(inspectionQuery, fetched.getInspectionQuery());
  }

  @Test
  void test_testCaseResultStateManagement(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create a test case
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("result_state_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Add multiple test case results at different timestamps
    long baseTimestamp = System.currentTimeMillis() - 86400000L * 5; // 5 days ago

    for (int i = 0; i < 5; i++) {
      long timestamp = baseTimestamp + (i * 86400000L); // Each day after base
      org.openmetadata.schema.api.tests.CreateTestCaseResult resultRequest =
          new org.openmetadata.schema.api.tests.CreateTestCaseResult();
      resultRequest.setTimestamp(timestamp);
      resultRequest.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
      resultRequest.setResult("Failure result for day " + i);

      client.testCaseResults().create(testCase.getFullyQualifiedName(), resultRequest);
    }

    // Fetch the test case and verify the latest result is the most recent
    TestCase fetchedTestCase =
        client.testCases().get(testCase.getId().toString(), "testCaseResult");
    assertNotNull(fetchedTestCase.getTestCaseResult());

    // The latest result should have the most recent timestamp
    long latestTimestamp = baseTimestamp + (4 * 86400000L);
    assertEquals(latestTimestamp, fetchedTestCase.getTestCaseResult().getTimestamp());

    // Delete the latest result
    client.testCaseResults().delete(testCase.getFullyQualifiedName(), latestTimestamp);

    // Verify the test case now has the second-most-recent result
    fetchedTestCase = client.testCases().get(testCase.getId().toString(), "testCaseResult");
    assertNotNull(fetchedTestCase.getTestCaseResult());
    long secondLatestTimestamp = baseTimestamp + (3 * 86400000L);
    assertEquals(secondLatestTimestamp, fetchedTestCase.getTestCaseResult().getTimestamp());
  }

  @Test
  void test_columnTestCaseValidation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Test with valid column
    String validColumnLink =
        String.format("<#E::table::%s::columns::id>", table.getFullyQualifiedName());

    CreateTestCase validRequest = new CreateTestCase();
    validRequest.setName(ns.prefix("valid_column_test"));
    validRequest.setEntityLink(validColumnLink);
    validRequest.setTestDefinition("columnValuesToBeNotNull");
    validRequest.setParameterValues(List.of());

    TestCase created = client.testCases().create(validRequest);
    assertNotNull(created);

    // Test with invalid column - should fail
    String invalidColumnLink =
        String.format(
            "<#E::table::%s::columns::nonexistent_column>", table.getFullyQualifiedName());

    CreateTestCase invalidRequest = new CreateTestCase();
    invalidRequest.setName(ns.prefix("invalid_column_test"));
    invalidRequest.setEntityLink(invalidColumnLink);
    invalidRequest.setTestDefinition("columnValuesToBeNotNull");

    assertThrows(
        org.openmetadata.sdk.exceptions.OpenMetadataException.class,
        () -> client.testCases().create(invalidRequest),
        "Should fail for non-existent column");
  }

  @Test
  void test_testCaseInvalidEntityLink(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Test with invalid entity link format
    CreateTestCase invalidRequest = new CreateTestCase();
    invalidRequest.setName(ns.prefix("invalid_link_test"));
    invalidRequest.setEntityLink("<#E::table::nonexistent.table>");
    invalidRequest.setTestDefinition("tableRowCountToEqual");
    invalidRequest.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    assertThrows(
        org.openmetadata.sdk.exceptions.OpenMetadataException.class,
        () -> client.testCases().create(invalidRequest),
        "Should fail for non-existent table in entity link");
  }

  @Test
  void test_listTestCasesFromSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create several test cases with unique description
    String uniqueToken = ns.shortPrefix();
    List<UUID> created = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      created.add(
          TestCaseBuilder.create(client)
              .name(ns.prefix("search_test_" + i))
              .description("Search test " + uniqueToken)
              .forTable(table)
              .testDefinition("tableRowCountToEqual")
              .parameter("value", "100")
              .create()
              .getId());
    }

    Awaitility.await("Wait for test cases to be listed")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              ListResponse<TestCase> results =
                  client
                      .testCases()
                      .list(
                          new ListParams()
                              .setLimit(100)
                              .addQueryParam("entityLink", tableEntityLink(table)));
              assertNotNull(results);
              assertTrue(idsOf(results).containsAll(created), "Should list all 5 test cases");
            });
  }

  @Test
  void test_searchListFiltersByTestDefinition(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String rowCountCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("by_definition_row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create()
            .getName();
    String columnCountCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("by_definition_column_count"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "5")
            .create()
            .getName();
    Awaitility.await("both test cases are searchable before checking the definition filter")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(
                    searchTestCasesForSuite(null, tableEntityLink(table))
                        .containsAll(List.of(rowCountCase, columnCountCase)),
                    "Both test cases must be indexed before checking the definition filter"));

    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityLink", tableEntityLink(table))
            .queryParam("testDefinition", "tableRowCountToEqual")
            .queryParam("limit", "50")
            .build();

    Awaitility.await("search/list filters test cases by test definition")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options);
              List<String> names = namesUnder(JsonUtils.readTree(response).path("data"));
              assertTrue(names.contains(rowCountCase), "Expected the row count test case");
              assertFalse(
                  names.contains(columnCountCase),
                  "A test case of another definition must be filtered out");
            });
  }

  /**
   * Regression: Lucene reserved characters in {@code q} produced a query_shard_exception. The
   * display name deliberately carries reserved characters so the test proves the term still
   * <em>matches</em>, not merely that the request stopped throwing.
   */
  @Test
  void test_searchListWithLuceneReservedCharactersInQuery(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    // A single lowercase alphanumeric token plus reserved characters. Because the reserved
    // characters are the only thing separating the token from "v2", a parser that dropped them
    // instead of matching them literally would search for `<token>v2` and stop matching this
    // entity — so this asserts the term still resolves, not merely that it avoids a 500.
    String reservedDisplayName = "dq" + ns.uniqueShortId() + "(v2)";
    String reservedTestCase = ns.prefix("reserved_hit");

    createTestCaseWithDisplayName(client, table, reservedTestCase, reservedDisplayName);

    Awaitility.await("search matches a display name containing reserved characters")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertTrue(
                    searchTestCaseNames(reservedDisplayName).contains(reservedTestCase),
                    "A reserved-character term must still match, not just avoid a 500"));

    for (String reservedQuery : RESERVED_CHARACTER_QUERIES) {
      assertDoesNotThrow(
          () -> searchTestCaseNames(reservedQuery),
          "search/list must not fail for the query " + reservedQuery);
    }
  }

  /**
   * Substring matching used to come from the UI wrapping the term in {@code *…*}. Now that {@code q}
   * is literal text there is no wildcard, and the {@code *.ngram} fields are edge_ngram, which only
   * matches token prefixes. Only {@code name.substring} / {@code displayName.substring} can match
   * from the middle of a token, so this fails if those fields leave the mapping or the field list.
   */
  @Test
  void test_searchListMatchesMidTokenSubstringWithoutAWildcard(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String token = "zq" + ns.uniqueShortId();
    String displayName = "column" + token + "between";
    String testCaseName = ns.prefix("substring_hit");

    createTestCaseWithDisplayName(client, table, testCaseName, displayName);

    Awaitility.await("search matches a substring starting mid-token")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertTrue(
                    searchTestCaseNames(token).contains(testCaseName),
                    "A mid-token substring must match without the caller supplying a wildcard"));
  }

  private void createTestCaseWithDisplayName(
      OpenMetadataClient client, Table table, String name, String displayName) {
    TestCaseBuilder.create(client)
        .name(name)
        .displayName(displayName)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  /**
   * Pins the {@code /v1/search/query} contract on a data quality index: its {@code q} is documented
   * Lucene syntax (see SearchResource), so it must keep the query_string parser. Treating it as
   * free text would silently turn field queries into literal text and return 0 hits with HTTP 200.
   */
  @Test
  void test_searchQueryEndpointHonoursLuceneSyntaxOnDataQualityIndex(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String testCaseName = ns.prefix("lucene_syntax_pin");

    TestCaseBuilder.create(client)
        .name(testCaseName)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    String fieldQuery = "name.keyword:" + testCaseName;
    Awaitility.await("/v1/search/query honours a field-scoped Lucene query")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertTrue(
                    searchQueryNames(fieldQuery).contains(testCaseName),
                    "`field:value` must stay a field query on /v1/search/query"));

    assertTrue(
        searchQueryNames(fieldQuery + " AND NOT " + fieldQuery).isEmpty(),
        "AND/NOT must be honoured as Lucene operators, not matched as literal text");
  }

  /**
   * The "Add test cases" picker scopes its list to one test suite while the user types free text.
   * Because {@code q} is a literal term on this endpoint, that scoping must travel in a
   * first-class filter param; expressing it as a Lucene fragment inside {@code q} silently returns
   * nothing. Asserts both halves of the picker's real request shape.
   */
  @Test
  void test_suiteScopedPickerQueryReturnsTheSuiteTestCases(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String tableTest = ns.prefix("picker_table_test");
    String columnTest = ns.prefix("picker_column_test");

    TestCase createdTableTest =
        TestCaseBuilder.create(client)
            .name(tableTest)
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    TestCaseBuilder.create(client)
        .name(columnTest)
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeNotNull")
        .create();

    // A second table's test case must never appear: without it the scoping assertions would still
    // be satisfiable if the server ignored `entityLink` altogether.
    Table otherTable = createTable(ns);
    String otherTableTest = ns.prefix("picker_other_table_test");
    TestCaseBuilder.create(client)
        .name(otherTableTest)
        .forTable(otherTable)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    TestCase fetched =
        client.testCases().getByName(createdTableTest.getFullyQualifiedName(), "testSuite");
    String suiteFqn = fetched.getTestSuite().getFullyQualifiedName();
    String entityLink = String.format("<#E::table::%s>", table.getFullyQualifiedName());

    Awaitility.await("the picker's suite-scoped query lists the suite's test cases")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              List<String> scoped = searchTestCasesForSuite(null, entityLink);
              assertTrue(
                  scoped.contains(tableTest), "table-level test must be listed, got: " + scoped);
              assertTrue(
                  scoped.contains(columnTest), "column-level test must be listed, got: " + scoped);
              assertFalse(
                  scoped.contains(otherTableTest),
                  "another table's test must be scoped out, got: " + scoped);
            });

    // Free text still narrows within the suite scope.
    List<String> narrowed = searchTestCasesForSuite(columnTest, entityLink);
    assertTrue(narrowed.contains(columnTest), "free text must still match inside the suite scope");
    assertFalse(narrowed.contains(tableTest), "free text must still exclude non-matching tests");

    // The counterpart of the /v1/search/query pin: on this endpoint `q` is a literal term, so a
    // Lucene fragment in it matches nothing rather than acting as a filter. This is why the picker
    // must not compose its suite scope into `q`.
    assertTrue(
        searchTestCaseNames("testSuite.fullyQualifiedName:\"" + suiteFqn + "\"").isEmpty(),
        "a Lucene expression in `q` must not silently behave like a filter on this endpoint");
  }

  /**
   * {@code TestCaseResultResource} documents its two {@code q} params identically to the test case
   * endpoints ("search query term to use in list") and reached {@code query_string} too.
   * Smoke-covers both so the free-text treatment is not silently applied unevenly.
   */
  @Test
  void test_testCaseResultSearchWithLuceneReservedCharactersInQuery(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("result_reserved_search"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    CreateTestCaseResult result = new CreateTestCaseResult();
    result.setTimestamp(System.currentTimeMillis());
    result.setTestCaseStatus(TestCaseStatus.Success);
    result.setResult("passed");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result);

    for (String reservedQuery : RESERVED_CHARACTER_QUERIES) {
      assertDoesNotThrow(
          () -> searchTestCaseResults("/search/list", reservedQuery),
          "testCaseResults/search/list must not fail for the query " + reservedQuery);
      assertDoesNotThrow(
          () -> searchTestCaseResults("/search/latest", reservedQuery),
          "testCaseResults/search/latest must not fail for the query " + reservedQuery);
    }
  }

  /**
   * A dimension result reports the bounds it was evaluated against, which differ from the
   * configured ones once a failure threshold widens them. They have to survive the write and the
   * read, or the dimension charts fall back to the configured range.
   */
  @Test
  void test_dimensionResultKeepsTheBoundsItWasEvaluatedAgainst(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("dimension_bounds"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "90")
            .parameter("maxValue", "120")
            .create();
    long timestamp = System.currentTimeMillis();

    TestCaseDimensionResult dimensionResult =
        new TestCaseDimensionResult()
            .withId(UUID.randomUUID())
            .withTestCaseResultId(UUID.randomUUID())
            .withTimestamp(timestamp)
            .withDimensionKey("channel=phone")
            .withDimensionValues(
                List.of(new DimensionValue().withName("channel").withValue("phone")))
            .withTestCaseStatus(TestCaseStatus.Failed)
            .withMinBound(63.0)
            .withMaxBound(156.0);
    CreateTestCaseResult result = new CreateTestCaseResult();
    result.setTimestamp(timestamp);
    result.setTestCaseStatus(TestCaseStatus.Success);
    result.setResult("passed");
    result.setMinBound(63.0);
    result.setMaxBound(156.0);
    result.setDimensionResults(List.of(dimensionResult));
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result);

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/dimensionResults/"
                    + URLEncoder.encode(testCase.getFullyQualifiedName(), StandardCharsets.UTF_8)
                        .replace("+", "%20"),
                null,
                RequestOptions.builder()
                    .queryParam("startTs", String.valueOf(timestamp - 1))
                    .queryParam("endTs", String.valueOf(timestamp + 1))
                    .build());
    TestCaseDimensionResult stored =
        JsonUtils.readValue(response, new TypeReference<ResultList<TestCaseDimensionResult>>() {})
            .getData()
            .stream()
            .filter(dim -> "channel=phone".equals(dim.getDimensionKey()))
            .findFirst()
            .orElseThrow();

    assertEquals(63.0, stored.getMinBound());
    assertEquals(156.0, stored.getMaxBound());
  }

  /**
   * The UI shows which rows a verdict was measured on from the result's scope, never from its
   * English message. The scope has to survive the write, and every dimension of the run inherits
   * it: ingestion sends it once, on the run.
   */
  @Test
  void post_testCaseResultWithEvaluationScope_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "result_evaluation_scope");
    long timestamp = System.currentTimeMillis();
    TestCaseEvaluationScope scope =
        new TestCaseEvaluationScope()
            .withSampled(true)
            .withProfileSample(10.0)
            .withProfileSampleType(ProfileSampleType.PERCENTAGE)
            .withPartitioned(true)
            .withPartitionColumnName("event_date")
            .withExecutionSource(
                new TableExecutionSource()
                    .withDatabaseName("demo_project")
                    .withSchemaName("demo_dataset")
                    .withTableName("events_20260101")
                    .withShardDate("2026-01-01"));

    CreateTestCaseResult create = new CreateTestCaseResult();
    create.setTimestamp(timestamp);
    create.setTestCaseStatus(TestCaseStatus.Failed);
    create.setResult("failed");
    create.setEvaluationScope(scope);
    create.setDimensionResults(
        List.of(
            new TestCaseDimensionResult()
                .withId(UUID.randomUUID())
                .withTestCaseResultId(UUID.randomUUID())
                .withTimestamp(timestamp)
                .withDimensionKey("channel=web")
                .withDimensionValues(
                    List.of(new DimensionValue().withName("channel").withValue("web")))
                .withTestCaseStatus(TestCaseStatus.Failed)));
    client.testCaseResults().create(testCase.getFullyQualifiedName(), create);

    assertEquals(
        scope,
        listTestCaseResults(testCase.getFullyQualifiedName()).getFirst().getEvaluationScope());

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/dimensionResults/"
                    + URLEncoder.encode(testCase.getFullyQualifiedName(), StandardCharsets.UTF_8)
                        .replace("+", "%20"),
                null,
                RequestOptions.builder()
                    .queryParam("startTs", String.valueOf(timestamp - 1))
                    .queryParam("endTs", String.valueOf(timestamp + 1))
                    .build());
    TestCaseDimensionResult dimension =
        JsonUtils.readValue(response, new TypeReference<ResultList<TestCaseDimensionResult>>() {})
            .getData()
            .getFirst();
    assertEquals(scope, dimension.getEvaluationScope());
  }

  private String searchTestCaseResults(String path, String query) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/dataQuality/testCases/testCaseResults" + path,
            null,
            RequestOptions.builder().queryParam("q", query).queryParam("limit", "10").build());
  }

  /**
   * {@code testCaseResults/search/latest} validated its {@code fields} param against a placeholder
   * allowed-fields set, so every real field name — including the endpoint's own documented example
   * {@code testCase,testDefinition} — came back as HTTP 400. Pins the parity with the sibling
   * {@code /search/list}, which resolves the allowed fields from the repository.
   */
  @Test
  void test_testCaseResultSearchLatestWithFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("result_latest_fields"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    CreateTestCaseResult result = new CreateTestCaseResult();
    result.setTimestamp(System.currentTimeMillis());
    result.setTestCaseStatus(TestCaseStatus.Failed);
    result.setResult("failed");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result);

    String testCaseFQN = testCase.getFullyQualifiedName();
    // Independent of search convergence: the documented `fields` example must not be rejected.
    assertDoesNotThrow(
        () -> searchLatestTestCaseResult(testCaseFQN, TEST_CASE_RESULT_FIELDS),
        "testCaseResults/search/latest must accept fields=" + TEST_CASE_RESULT_FIELDS);

    Awaitility.await("latest result of " + testCaseFQN + " indexed with its references")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String response = searchLatestTestCaseResult(testCaseFQN, TEST_CASE_RESULT_FIELDS);
              assertTrue(
                  response != null && !response.isBlank(),
                  "latest test case result must be returned once indexed");
              JsonNode latest = JsonUtils.readTree(response);
              assertEquals(testCaseFQN, latest.path("testCaseFQN").asText());
              assertEquals(
                  testCase.getId().toString(),
                  latest.path("testCase").path("id").asText(),
                  "the requested `testCase` field must be resolved, got: " + response);
              assertFalse(
                  latest.path("testDefinition").path("id").asText().isEmpty(),
                  "the requested `testDefinition` field must be resolved, got: " + response);

              ListResponse<TestCaseResult> sdkLatest =
                  client
                      .testCaseResults()
                      .searchLatest(
                          new ListParams()
                              .addFilter("testCaseFQN", testCaseFQN)
                              .setFields(TEST_CASE_RESULT_FIELDS));
              assertEquals(1, sdkLatest.getData().size());
              for (TestCaseResult item : sdkLatest.getData()) {
                assertEquals(testCaseFQN, item.getTestCaseFQN());
                assertNotNull(item.getTestCase());
                assertEquals(testCase.getId(), item.getTestCase().getId());
                assertNotNull(item.getTestDefinition());
                assertNotNull(item.getTestDefinition().getId());
              }
            });
  }

  private String searchLatestTestCaseResult(String testCaseFQN, String fields) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/dataQuality/testCases/testCaseResults/search/latest",
            null,
            RequestOptions.builder()
                .queryParam("testCaseFQN", testCaseFQN)
                .queryParam("fields", fields)
                .build());
  }

  /**
   * The picker's request shape. A null {@code query} omits {@code q} entirely rather than sending
   * {@code *}: with {@code q} parsed as literal text a lone asterisk matches nothing, so passing it
   * as a stand-in for "no search term" would silently assert against an empty list.
   */
  private List<String> searchTestCasesForSuite(String query, String entityLink) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("entityLink", entityLink)
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "50");
    if (query != null) {
      options.queryParam("q", query);
    }
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options.build());
    return namesUnder(JsonUtils.readTree(response).path("data"));
  }

  private List<String> searchTestCaseNames(String query) {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/search/list",
                null,
                RequestOptions.builder().queryParam("q", query).queryParam("limit", "50").build());
    return namesUnder(JsonUtils.readTree(response).path("data"));
  }

  private List<String> searchQueryNames(String query) {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/search/query",
                null,
                RequestOptions.builder()
                    .queryParam("q", query)
                    .queryParam("index", "testCase")
                    .queryParam("size", "50")
                    .build());
    List<String> names = new ArrayList<>();
    for (JsonNode hit : JsonUtils.readTree(response).path("hits").path("hits")) {
      names.add(hit.path("_source").path("name").asText());
    }
    return names;
  }

  private static List<String> namesUnder(JsonNode container) {
    List<String> names = new ArrayList<>();
    for (JsonNode element : container) {
      names.add(element.path("name").asText());
    }
    return names;
  }

  @Test
  void test_failedRowsSample(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create a test case
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("failed_rows_sample_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // First, add a failed test case result - required before adding failed rows sample
    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    failedResult.setTimestamp(System.currentTimeMillis());
    failedResult.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    failedResult.setResult("Test failed with row count mismatch");

    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    // Create sample data using columns that exist in the table (id column from createTable)
    org.openmetadata.schema.type.TableData sampleData =
        new org.openmetadata.schema.type.TableData();
    sampleData.setColumns(List.of("id"));
    sampleData.setRows(List.of(List.of("1"), List.of("2"), List.of("3")));

    // Add failed rows sample
    TestCase updatedTestCase =
        client.testCases().addFailedRowsSample(testCase.getId().toString(), sampleData);

    // Verify the sample data was added
    assertNotNull(updatedTestCase);

    // Fetch the sample data
    org.openmetadata.schema.type.TableData fetchedSample =
        client.testCases().getFailedRowsSample(testCase.getId().toString());

    assertNotNull(fetchedSample);
    assertEquals(1, fetchedSample.getColumns().size());
    assertEquals(3, fetchedSample.getRows().size());

    // Delete the sample data
    client.testCases().deleteFailedRowsSample(testCase.getId().toString());

    // Verify it's gone
    assertThrows(
        org.openmetadata.sdk.exceptions.OpenMetadataException.class,
        () -> client.testCases().getFailedRowsSample(testCase.getId().toString()));
  }

  @Test
  void test_emptyPatchKeepsFailedRowsSampleWhenPassingWithinThreshold(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "within_threshold_sample");
    addTestCaseResult(client, testCase, TestCaseStatus.Success, 7L);
    String id = testCase.getId().toString();
    TableData sample = idSample();
    client.testCases().addFailedRowsSample(id, sample);

    client
        .getHttpClient()
        .execute(
            HttpMethod.PATCH,
            TestCaseResource.COLLECTION_PATH + id,
            JsonUtils.getObjectMapper().createArrayNode(),
            TestCase.class);

    assertEquals(sample.getRows(), client.testCases().getFailedRowsSample(id).getRows());
  }

  @Test
  void test_failedRowsSampleRejectedWhenPassingWithoutFailedRows(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "clean_pass_sample");
    addTestCaseResult(client, testCase, TestCaseStatus.Success, 0L);

    assertThrows(
        InvalidRequestException.class,
        () -> client.testCases().addFailedRowsSample(testCase.getId().toString(), idSample()));
  }

  @Test
  void test_failedRowsSampleRejectedWithoutResult(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "no_result_sample");

    assertThrows(
        InvalidRequestException.class,
        () -> client.testCases().addFailedRowsSample(testCase.getId().toString(), idSample()));
  }

  @Test
  void test_failedRowsSampleRejectedWhenPassingWithUnknownFailedRows(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "unknown_failed_rows_sample");
    addTestCaseResult(client, testCase, TestCaseStatus.Success, null);

    assertThrows(
        InvalidRequestException.class,
        () -> client.testCases().addFailedRowsSample(testCase.getId().toString(), idSample()));
  }

  @Test
  void test_failedRowsSampleRejectedWhenAborted(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "aborted_sample");
    addTestCaseResult(client, testCase, TestCaseStatus.Aborted, 7L);

    assertThrows(
        InvalidRequestException.class,
        () -> client.testCases().addFailedRowsSample(testCase.getId().toString(), idSample()));
  }

  @Test
  void test_failedRowsSampleReplacedAndClearedOnSuccess(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "sample_lifecycle");
    long timestamp = System.currentTimeMillis();
    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(timestamp)
                .withTestCaseStatus(TestCaseStatus.Failed));
    client.testCases().addFailedRowsSample(testCase.getId().toString(), idSample());
    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(timestamp + 1)
                .withTestCaseStatus(TestCaseStatus.Success)
                .withFailedRows(7L));
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> client.testCases().getFailedRowsSample(testCase.getId().toString()))
            .getStatusCode());

    TableData replacement =
        new TableData().withColumns(List.of("id")).withRows(List.of(List.of("4")));
    client.testCases().addFailedRowsSample(testCase.getId().toString(), replacement);
    assertEquals(replacement, client.testCases().getFailedRowsSample(testCase.getId().toString()));

    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(timestamp + 2)
                .withTestCaseStatus(TestCaseStatus.Success)
                .withFailedRows(0L));
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> client.testCases().getFailedRowsSample(testCase.getId().toString()))
            .getStatusCode());
  }

  private static void addTestCaseResult(
      OpenMetadataClient client, TestCase testCase, TestCaseStatus status, Long failedRows) {
    CreateTestCaseResult result =
        new CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis())
            .withTestCaseStatus(status)
            .withFailedRows(failedRows);
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result);
  }

  private static TableData idSample() {
    return new TableData()
        .withColumns(List.of("id"))
        .withRows(List.of(List.of("1"), List.of("2"), List.of("3")));
  }

  @Test
  void failedRowsSampleDelete_isAdvertisedOnTestCaseAndEvaluatedPerEntity(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    User owner = UserTestFactory.createUser(ns, "frs_owner");
    TestCase testCase = createFailedTestCaseWithSample(ns, owner.getEntityReference());
    OpenMetadataClient ownerClient = clientFor(owner);
    OpenMetadataClient editor =
        clientGrantedOnTestCase(ns.shortPrefix("frsedit"), MetadataOperation.EDIT_ALL);
    OpenMetadataClient grantee =
        clientGrantedOnTestCase(
            ns.shortPrefix("frsdel"), MetadataOperation.DELETE_TEST_CASE_FAILED_ROWS_SAMPLE);

    assertAll(
        () -> assertEquals(Permission.Access.ALLOW, failedRowsSampleDeleteAccess(admin, testCase)),
        () ->
            assertEquals(
                Permission.Access.NOT_ALLOW, failedRowsSampleDeleteAccess(editor, testCase)),
        () ->
            assertEquals(
                Permission.Access.ALLOW, failedRowsSampleDeleteAccess(ownerClient, testCase)),
        () ->
            assertEquals(Permission.Access.ALLOW, failedRowsSampleDeleteAccess(grantee, testCase)));

    String testCaseId = testCase.getId().toString();
    OpenMetadataException forbidden =
        assertThrows(
            OpenMetadataException.class,
            () -> editor.testCases().deleteFailedRowsSample(testCaseId));
    assertEquals(403, forbidden.getStatusCode());
    ownerClient.testCases().deleteFailedRowsSample(testCaseId);
    assertFailedRowsSampleGone(admin, testCaseId);
    admin.testCases().addFailedRowsSample(testCaseId, idSample());
    grantee.testCases().deleteFailedRowsSample(testCaseId);
    assertFailedRowsSampleGone(admin, testCaseId);
  }

  @Test
  void failedRowsSampleDelete_teamOwnerAllowed_explicitDenyWins(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    User member = UserTestFactory.createUser(ns, "frs_member");
    Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.shortPrefix("frsteam"))
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withUsers(List.of(member.getId())));
    TestCase teamOwned = createFailedTestCaseWithSample(ns, team.getEntityReference());
    User deniedOwner =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("frsdeny"),
            Entity.TEST_CASE,
            MetadataOperation.DELETE_TEST_CASE_FAILED_ROWS_SAMPLE,
            null);
    TestCase denyOwned = createFailedTestCaseWithSample(ns, deniedOwner.getEntityReference());
    OpenMetadataClient memberClient = clientFor(member);
    OpenMetadataClient deniedOwnerClient = clientFor(deniedOwner);

    assertEquals(Permission.Access.ALLOW, failedRowsSampleDeleteAccess(memberClient, teamOwned));
    assertEquals(
        Permission.Access.DENY, failedRowsSampleDeleteAccess(deniedOwnerClient, denyOwned));
    String denyOwnedId = denyOwned.getId().toString();
    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> deniedOwnerClient.testCases().deleteFailedRowsSample(denyOwnedId));
    assertEquals(403, denied.getStatusCode());
    memberClient.testCases().deleteFailedRowsSample(teamOwned.getId().toString());
    assertFailedRowsSampleGone(admin, teamOwned.getId().toString());
  }

  /** A Failed test case with a stored sample, on a table owned by {@code tableOwner}. */
  private TestCase createFailedTestCaseWithSample(TestNamespace ns, EntityReference tableOwner) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    table.setOwners(List.of(tableOwner));
    admin.tables().update(table.getId().toString(), table);
    TestCase testCase =
        TestCaseBuilder.create(admin)
            .name(ns.prefix("failed_rows_delete"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    addTestCaseResult(admin, testCase, TestCaseStatus.Failed, null);
    admin.testCases().addFailedRowsSample(testCase.getId().toString(), idSample());
    return testCase;
  }

  @Test
  void patchTestCase_denyEditOwnersAndEditTagsAreEnforced(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    TestCase testCase =
        TestCaseBuilder.create(admin)
            .name(ns.prefix("deny_patch"))
            .forTable(createTable(ns))
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    String id = testCase.getId().toString();

    OpenMetadataClient ownersDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tcdo"), MetadataOperation.EDIT_OWNERS);
    TestCase withOwner = ownersDenied.testCases().get(id, "owners");
    withOwner.setOwners(List.of(shared.USER1_REF));
    assertForbidden(() -> ownersDenied.testCases().update(id, withOwner));

    TestCase withDescription = ownersDenied.testCases().get(id);
    withDescription.setDescription("edited by a user denied only EditOwners");
    assertEquals(
        "edited by a user denied only EditOwners",
        ownersDenied.testCases().update(id, withDescription).getDescription());

    OpenMetadataClient tagsDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tcdt"), MetadataOperation.EDIT_TAGS);
    TestCase withTag = tagsDenied.testCases().get(id, "tags");
    withTag.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
    assertForbidden(() -> tagsDenied.testCases().update(id, withTag));

    TestCase stored = admin.testCases().get(id, "owners,tags");
    assertTrue(stored.getOwners() == null || stored.getOwners().isEmpty());
    assertTrue(stored.getTags() == null || stored.getTags().isEmpty());
  }

  @Test
  void writeTestCase_denyEditOwnersIsEnforcedOnMixedPatchAndPut(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    CreateTestCase request = rowCountRequest(createTable(ns), ns.prefix("deny_owners_put"));
    TestCase testCase = admin.testCases().create(request);
    String id = testCase.getId().toString();

    OpenMetadataClient ownersDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tcdm"), MetadataOperation.EDIT_OWNERS);
    TestCase mixed = ownersDenied.testCases().get(id, "owners");
    mixed.setOwners(List.of(shared.USER1_REF));
    mixed.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("200")));
    assertForbidden(() -> ownersDenied.testCases().update(id, mixed));

    CreateTestCase putWithOwner = request.withOwners(List.of(shared.USER1_REF));
    assertThrows(ForbiddenException.class, () -> ownersDenied.testCases().upsert(putWithOwner));

    TestCase stored = admin.testCases().get(id, "owners");
    assertTrue(stored.getOwners() == null || stored.getOwners().isEmpty());
    assertEquals("100", stored.getParameterValues().get(0).getValue());
  }

  @Test
  void putTestCase_conditionalOwnerAndTagDeniesEvaluateStoredTestCase(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();

    // Owner-based conditional deny: parent table is owned by caller, test case by USER2.
    User nonOwnerCaller =
        userEditAllWithConditionalDenyOnTestCase(
            ns.shortPrefix("tcco"), MetadataOperation.EDIT_ALL, "!isOwner()");
    Table ownerDiffTable = createTable(ns);
    Table ownedTable = admin.tables().get(ownerDiffTable.getId().toString(), "owners");
    ownedTable.setOwners(List.of(nonOwnerCaller.getEntityReference()));
    admin.tables().update(ownedTable.getId().toString(), ownedTable);

    CreateTestCase ownerCaseRequest =
        rowCountRequest(ownerDiffTable, ns.prefix("cond_owner_put"))
            .withOwners(List.of(shared.USER2_REF));
    TestCase ownerCase = admin.testCases().create(ownerCaseRequest);
    OpenMetadataClient nonOwnerClient = clientFor(nonOwnerCaller);
    assertThrows(
        ForbiddenException.class,
        () ->
            nonOwnerClient
                .testCases()
                .upsert(
                    ownerCaseRequest
                        .withDescription("should not overwrite")
                        .withParameterValues(
                            List.of(
                                new TestCaseParameterValue().withName("value").withValue("200")))));

    TestCase storedOwnerCase = admin.testCases().get(ownerCase.getId().toString(), "owners");
    assertNull(storedOwnerCase.getDescription());
    assertEquals("100", storedOwnerCase.getParameterValues().get(0).getValue());
    assertEquals(List.of(shared.USER2_REF.getId()), ownerIds(storedOwnerCase));

    // Tag-based conditional deny: parent table has no tags, test case carries SharedPII.Sensitive.
    User tagDeniedCaller =
        userEditAllWithConditionalDenyOnTestCase(
            ns.shortPrefix("tcct"),
            MetadataOperation.EDIT_ALL,
            "matchAnyTag('" + shared.PII_SENSITIVE_TAG_LABEL.getTagFQN() + "')");
    Table untaggedTable = createTable(ns);
    CreateTestCase taggedCaseRequest =
        rowCountRequest(untaggedTable, ns.prefix("cond_tag_put"))
            .withTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
    TestCase taggedCase = admin.testCases().create(taggedCaseRequest);
    OpenMetadataClient tagDeniedClient = clientFor(tagDeniedCaller);
    assertThrows(
        ForbiddenException.class,
        () ->
            tagDeniedClient
                .testCases()
                .upsert(
                    taggedCaseRequest
                        .withDescription("should not overwrite tagged")
                        .withParameterValues(
                            List.of(
                                new TestCaseParameterValue().withName("value").withValue("300")))));

    TestCase storedTaggedCase = admin.testCases().get(taggedCase.getId().toString(), "tags");
    assertNull(storedTaggedCase.getDescription());
    assertEquals("100", storedTaggedCase.getParameterValues().get(0).getValue());
    assertTrue(
        storedTaggedCase.getTags().stream()
            .anyMatch(t -> shared.PII_SENSITIVE_TAG_LABEL.getTagFQN().equals(t.getTagFQN())));
  }

  @Test
  void putTestCase_inheritedToDirectOwnerAndTagAreDenied(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    Table table = createTable(ns);
    Table withInheritedSource = admin.tables().get(table.getId().toString(), "owners,tags");
    withInheritedSource.setOwners(List.of(shared.USER1_REF));
    withInheritedSource.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
    admin.tables().update(table.getId().toString(), withInheritedSource);

    CreateTestCase request = rowCountRequest(table, ns.prefix("inh_to_direct_put"));
    TestCase testCase = admin.testCases().create(request);
    String id = testCase.getId().toString();

    OpenMetadataClient ownersDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tcio"), MetadataOperation.EDIT_OWNERS);
    assertThrows(
        ForbiddenException.class,
        () -> ownersDenied.testCases().upsert(request.withOwners(List.of(shared.USER1_REF))));

    OpenMetadataClient tagsDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tcit"), MetadataOperation.EDIT_TAGS);
    assertThrows(
        ForbiddenException.class,
        () ->
            tagsDenied
                .testCases()
                .upsert(
                    rowCountRequest(table, testCase.getName())
                        .withTags(List.of(shared.PII_SENSITIVE_TAG_LABEL))));

    TestCase storedOwners = admin.testCases().get(id, "owners");
    assertTrue(
        storedOwners.getOwners().stream().allMatch(ref -> Boolean.TRUE.equals(ref.getInherited())),
        "Denied PUT must not pin inherited owners as direct assignments");

    // Remove the table tag and confirm the test case kept no direct tag assignment of its own.
    Table clearedTable = admin.tables().get(table.getId().toString(), "tags");
    clearedTable.setTags(List.of());
    admin.tables().update(table.getId().toString(), clearedTable);
    TestCase storedTags = admin.testCases().get(id, "tags");
    assertTrue(
        storedTags.getTags() == null || storedTags.getTags().isEmpty(),
        "Denied PUT must not pin inherited tags as direct assignments");
  }

  @Test
  void putTestCase_staleAuthorizationCannotOverwriteProtectedFields(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    CreateTestCase request =
        rowCountRequest(createTable(ns), ns.prefix("stale_auth_put"))
            .withOwners(List.of(shared.USER1_REF));
    TestCase testCase = admin.testCases().create(request);
    String id = testCase.getId().toString();

    User ownersDeniedUser =
        userEditAllButDeniedOnTestCase(ns.shortPrefix("tcsr"), MetadataOperation.EDIT_OWNERS);
    DefaultAuthorizer racingAuthorizer =
        new DefaultAuthorizer() {
          @Override
          public void authorizeRequests(
              jakarta.ws.rs.core.SecurityContext securityContext,
              List<AuthRequest> requests,
              AuthorizationLogic logic) {
            super.authorizeRequests(securityContext, requests, logic);
            // Concurrent writer updates owners from USER1 to USER2 after authorization succeeds.
            TestCase concurrent = admin.testCases().get(id, "owners");
            concurrent.setOwners(List.of(shared.USER2_REF));
            admin.testCases().update(id, concurrent);
          }
        };
    TestCaseResource resource = new TestCaseResource(racingAuthorizer, new DefaultLimits());
    CatalogSecurityContext callerContext =
        new CatalogSecurityContext(
            ownersDeniedUser::getName,
            "http",
            CatalogSecurityContext.OPENID_AUTH,
            java.util.Set.of());
    CreateTestCase stalePut =
        request
            .withOwners(List.of(shared.USER1_REF))
            .withParameterValues(
                List.of(new TestCaseParameterValue().withName("value").withValue("200")));

    assertThrows(
        PreconditionFailedException.class,
        () -> resource.createOrUpdate(null, callerContext, stalePut));

    TestCase stored = admin.testCases().get(id, "owners");
    assertEquals(List.of(shared.USER2_REF.getId()), ownerIds(stored));
    assertEquals("100", stored.getParameterValues().get(0).getValue());
  }

  @Test
  void patchTestCase_rejectsConcurrentDescriptionEdit(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    TestCase created =
        admin.testCases().create(rowCountRequest(createTable(ns), ns.prefix("stale_patch")));
    String id = created.getId().toString();
    DefaultAuthorizer authorizer =
        new DefaultAuthorizer() {
          @Override
          public void authorizeRequests(
              jakarta.ws.rs.core.SecurityContext caller,
              List<AuthRequest> requests,
              AuthorizationLogic logic) {
            super.authorizeRequests(caller, requests, logic);
            TestCase latest = admin.testCases().get(id);
            admin.testCases().update(id, latest.withDescription("concurrent edit"));
          }
        };
    TestCase edited = JsonUtils.deepCopy(created, TestCase.class).withDescription("stale edit");
    var patch = JsonUtils.getJsonPatch(created, edited);

    assertThrows(
        PreconditionFailedException.class,
        () ->
            new TestCaseResource(authorizer, new DefaultLimits())
                .patch(
                    null,
                    new CatalogSecurityContext(
                        () -> "admin",
                        "http",
                        CatalogSecurityContext.OPENID_AUTH,
                        java.util.Set.of()),
                    created.getId(),
                    patch));
    assertEquals("concurrent edit", admin.testCases().get(id).getDescription());
  }

  @Test
  void putTestCase_botKeepsStoredOwnerAndUpdatesParameters(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    User editor =
        userEditAllButDeniedOnTestCase(ns.shortPrefix("botOwner"), MetadataOperation.EDIT_OWNERS);
    User bot = CredentialFixtures.createBot(ns, "tcput");
    admin
        .users()
        .update(
            bot.getId().toString(),
            bot.withRoles(admin.users().get(editor.getId().toString(), "roles").getRoles()));
    OpenMetadataClient client =
        new OpenMetadataClient(
            OpenMetadataConfig.builder()
                .serverUrl(SdkClients.baseUrl())
                .accessToken(CredentialFixtures.botToken(bot))
                .build());
    CreateTestCase request = rowCountRequest(createTable(ns), ns.prefix("bot_put"));
    TestCase created = admin.testCases().create(request.withOwners(List.of(shared.USER1_REF)));

    CreateTestCase update =
        request
            .withOwners(List.of(shared.USER2_REF))
            .withParameterValues(
                List.of(new TestCaseParameterValue().withName("value").withValue("200")));
    assertThrows(ForbiddenException.class, () -> clientFor(editor).testCases().upsert(update));
    client.testCases().upsert(update);

    TestCase stored = admin.testCases().get(created.getId().toString(), "owners");
    assertEquals(List.of(shared.USER1_REF.getId()), ownerIds(stored));
    assertEquals("200", stored.getParameterValues().getFirst().getValue());
  }

  @Test
  void csvImport_dryRunKeepsGeneratedTestFieldsBetweenRows(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase generated = createGeneratedRowCountCase(table, ns.prefix("generated_csv"));
    String fqn = table.getFullyQualifiedName();
    String changedParameters =
        csvRowWithTags(generated.getName(), "invalid update", fqn, "")
            .replace(ROW_COUNT_100, ROW_COUNT_100.replace("100", "200"));
    String csv =
        CSV_HEADER
            + csvRowWithTags(generated.getName(), "allowed update", fqn, "")
            + changedParameters;

    CsvImportResult preview = importCsvAs(admin, fqn, csv, true);
    assertEquals(ApiStatus.PARTIAL_SUCCESS, preview.getStatus(), preview.getImportResultsCsv());
    assertEquals(1, preview.getNumberOfRowsPassed());
    assertEquals(1, preview.getNumberOfRowsFailed());
    assertNull(admin.testCases().get(generated.getId().toString()).getDescription());

    CsvImportResult applied = importCsvAs(admin, fqn, csv, false);
    assertEquals(preview.getStatus(), applied.getStatus(), applied.getImportResultsCsv());
    assertEquals(preview.getNumberOfRowsPassed(), applied.getNumberOfRowsPassed());
    assertEquals(preview.getNumberOfRowsFailed(), applied.getNumberOfRowsFailed());
    TestCase stored = admin.testCases().get(generated.getId().toString());
    assertEquals("allowed update", stored.getDescription());
    assertEquals(generated.getGeneratedBy(), stored.getGeneratedBy());
    assertEquals("100", stored.getParameterValues().getFirst().getValue());
  }

  @Test
  void csvImport_noOpChecksTheStoredVersionBeforeWritingTags(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    TagLabel tag = SharedEntities.get().PII_SENSITIVE_TAG_LABEL;
    CreateTestCase request = rowCountRequest(createTable(ns), ns.prefix("stale_csv_tags"));
    TestCase created = admin.testCases().create(request.withTags(List.of(tag)));
    String id = created.getId().toString();
    TestCaseRepository repository = testCaseRepository();
    TestCase before =
        repository.get(
            null, created.getId(), repository.getFields("*"), Include.NON_DELETED, false);
    TestCase unchanged = JsonUtils.deepCopy(before, TestCase.class);
    admin
        .testCases()
        .update(id, JsonUtils.deepCopy(before, TestCase.class).withDescription("concurrent edit"));

    assertThrows(
        PreconditionFailedException.class,
        () -> repository.updateForImportIfCurrent(null, before, unchanged, "admin"));

    TestCase stored = admin.testCases().get(id, "tags");
    assertEquals("concurrent edit", stored.getDescription());
    assertEquals(
        List.of(tag.getTagFQN()), stored.getTags().stream().map(TagLabel::getTagFQN).toList());
  }

  @Test
  void csvExportImport_roundTripKeepsOwnTagsWithoutPinningInheritedOnes(TestNamespace ns)
      throws IOException {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    List<TagLabel> ownLabels =
        List.of(shared.PII_SENSITIVE_TAG_LABEL, shared.GLOSSARY1_TERM1_LABEL);
    Table table = createTable(ns, List.of(shared.PERSONAL_DATA_TAG_LABEL));
    String fqn = table.getFullyQualifiedName();
    CreateTestCase columnTest =
        new CreateTestCase()
            .withName(ns.prefix("csv_tags_column"))
            .withEntityLink("<#E::table::" + fqn + "::columns::id>")
            .withTestDefinition("columnValuesToBeNotNull");
    List<String> names =
        List.of(rowCountRequest(table, ns.prefix("csv_tags_table")), columnTest).stream()
            .map(request -> admin.testCases().create(request.withTags(ownLabels)).getName())
            .toList();

    String exported = admin.testCases().exportCsv(fqn);
    assertExportedOwnLabels(exported, names, ownLabels);

    CsvImportResult result = importCsvAs(admin, fqn, exported, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertExportedOwnLabels(admin.testCases().exportCsv(fqn), names, ownLabels);
  }

  /** The table's PersonalData tag must not appear: a test case only reads it back as inherited. */
  private static void assertExportedOwnLabels(
      String csv, List<String> names, List<TagLabel> ownLabels) throws IOException {
    Map<String, CSVRecord> rows = new HashMap<>();
    CSVParser.parse(csv, CSVFormat.DEFAULT).forEach(row -> rows.put(row.get(0), row));
    for (String name : names) {
      CSVRecord row = rows.get(name);
      assertNotNull(row, () -> name + " missing from export:\n" + csv);
      assertEquals(ownLabels.get(0).getTagFQN(), row.get(10), name + " tags");
      assertEquals(ownLabels.get(1).getTagFQN(), row.get(11), name + " glossaryTerms");
    }
  }

  @Test
  void putTestCase_rollsBackRestoreWhenTheUpdateFails(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase generated = createGeneratedRowCountCase(table, ns.prefix("failed_restore"));
    String id = generated.getId().toString();
    admin.testCases().delete(id);
    TestCaseRepository repository = testCaseRepository();
    TestCase deleted =
        repository.get(null, generated.getId(), repository.getFields("*"), Include.DELETED, false);
    TestCase invalid =
        JsonUtils.deepCopy(deleted, TestCase.class)
            .withParameterValues(
                List.of(new TestCaseParameterValue().withName("value").withValue("200")));

    assertThrows(
        BadRequestException.class,
        () -> repository.updateIfCurrent(null, deleted, invalid, "admin"));

    TestCase stillDeleted =
        repository.get(null, generated.getId(), repository.getFields("*"), Include.DELETED, false);
    assertEquals(deleted.getVersion(), stillDeleted.getVersion());
    assertEquals(generated.getParameterValues(), stillDeleted.getParameterValues());
    TestCase restored =
        admin
            .testCases()
            .upsert(rowCountRequest(table, generated.getName()).withDescription("restored"));
    assertEquals(generated.getId(), restored.getId());
    assertEquals("restored", admin.testCases().get(id).getDescription());
  }

  private static TestCase createGeneratedRowCountCase(Table table, String name) {
    TestCase created = SdkClients.adminClient().testCases().create(rowCountRequest(table, name));
    String digest = UUID.randomUUID().toString().replace("-", "").repeat(2);
    TestCaseGeneratedBy generatedBy =
        new TestCaseGeneratedBy()
            .withIdentity(digest)
            .withContentDigest(digest)
            .withShape(new EntityReference().withId(UUID.randomUUID()).withType("ontologyShape"))
            .withConstraintId("rowCount")
            .withPart("minCount")
            .withClass(new EntityReference().withId(UUID.randomUUID()).withType("ontologyConcept"));
    return testCaseRepository()
        .updateGenerated(
            created.getId(),
            created.getEntityLink(),
            created.getParameterValues(),
            null,
            generatedBy,
            "admin");
  }

  private static TestCaseRepository testCaseRepository() {
    return (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
  }

  @Test
  void importCsv_deniesTagRemovalAndPreservesExistingOwners(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    Table table = createTable(ns);
    String name = ns.prefix("csv_tag_owner");
    TestCase testCase =
        admin
            .testCases()
            .create(
                rowCountRequest(table, name)
                    .withOwners(List.of(shared.USER1_REF))
                    .withTags(List.of(shared.PII_SENSITIVE_TAG_LABEL)));
    String id = testCase.getId().toString();

    OpenMetadataClient tagsDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tccv"), MetadataOperation.EDIT_TAGS);
    String removeTagCsv =
        CSV_HEADER
            + csvRowWithTags(name, "attempt to remove tag", table.getFullyQualifiedName(), "");

    CsvImportResult dryRunDenied =
        importCsvAs(tagsDenied, table.getFullyQualifiedName(), removeTagCsv, true);
    assertEquals(ApiStatus.FAILURE, dryRunDenied.getStatus(), dryRunDenied.getImportResultsCsv());

    CsvImportResult realDenied =
        importCsvAs(tagsDenied, table.getFullyQualifiedName(), removeTagCsv, false);
    assertEquals(ApiStatus.FAILURE, realDenied.getStatus(), realDenied.getImportResultsCsv());

    TestCase afterDenied = admin.testCases().get(id, "owners,tags");
    assertNull(afterDenied.getDescription());
    assertTrue(
        afterDenied.getTags().stream()
            .anyMatch(t -> shared.PII_SENSITIVE_TAG_LABEL.getTagFQN().equals(t.getTagFQN())));
    assertEquals(List.of(shared.USER1_REF.getId()), ownerIds(afterDenied));

    // Allowed CSV import keeping the tag updates the description and preserves direct owners.
    OpenMetadataClient ownersDenied =
        clientEditAllButDeniedOnTestCase(ns.shortPrefix("tcco2"), MetadataOperation.EDIT_OWNERS);
    String keepTagCsv =
        CSV_HEADER
            + csvRowWithTags(
                name,
                "allowed csv update",
                table.getFullyQualifiedName(),
                shared.PII_SENSITIVE_TAG_LABEL.getTagFQN());
    CsvImportResult allowed =
        importCsvAs(ownersDenied, table.getFullyQualifiedName(), keepTagCsv, false);
    assertEquals(ApiStatus.SUCCESS, allowed.getStatus(), allowed.getImportResultsCsv());

    TestCase afterAllowed = admin.testCases().get(id, "owners,tags");
    assertEquals("allowed csv update", afterAllowed.getDescription());
    assertTrue(
        afterAllowed.getTags().stream()
            .anyMatch(t -> shared.PII_SENSITIVE_TAG_LABEL.getTagFQN().equals(t.getTagFQN())));
    assertEquals(List.of(shared.USER1_REF.getId()), ownerIds(afterAllowed));
    assertTrue(
        afterAllowed.getOwners().stream().noneMatch(ref -> Boolean.TRUE.equals(ref.getInherited())),
        "Allowed CSV import must keep direct owners");

    // Dry run: row 1 creates a tagged test case, row 2 removes the tag — dry run must reject row 2.
    OpenMetadataClient createAndEditTagsDenied =
        clientCreateAndEditAllButDeniedOnTestCase(
            ns.shortPrefix("tccd"), MetadataOperation.EDIT_TAGS);
    String dryName = ns.prefix("csv_dry_chain");
    String chainedDryCsv =
        CSV_HEADER
            + csvRowWithTags(
                dryName,
                "row 1 create",
                table.getFullyQualifiedName(),
                shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())
            + csvRowWithTags(dryName, "row 2 remove tag", table.getFullyQualifiedName(), "");
    CsvImportResult chainedDryRun =
        importCsvAs(createAndEditTagsDenied, table.getFullyQualifiedName(), chainedDryCsv, true);
    assertEquals(
        ApiStatus.PARTIAL_SUCCESS, chainedDryRun.getStatus(), chainedDryRun.getImportResultsCsv());
    assertEquals(1, chainedDryRun.getNumberOfRowsPassed(), chainedDryRun.getImportResultsCsv());
    assertEquals(1, chainedDryRun.getNumberOfRowsFailed(), chainedDryRun.getImportResultsCsv());
    assertTrue(
        chainedDryRun.getImportResultsCsv().contains("EditTags denied"),
        chainedDryRun.getImportResultsCsv());
  }

  private static OpenMetadataClient clientCreateAndEditAllButDeniedOnTestCase(
      String uniquePrefix, MetadataOperation denied) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule allow =
        new Rule()
            .withName(uniquePrefix + "_allow")
            .withResources(List.of(Entity.TABLE, Entity.TEST_CASE))
            .withOperations(
                List.of(
                    MetadataOperation.VIEW_ALL,
                    MetadataOperation.CREATE,
                    MetadataOperation.EDIT_ALL))
            .withEffect(Rule.Effect.ALLOW);
    Rule deny =
        new Rule()
            .withName(uniquePrefix + "_deny")
            .withResources(List.of(Entity.TEST_CASE))
            .withOperations(List.of(denied))
            .withEffect(Rule.Effect.DENY);
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(uniquePrefix + "_policy")
                    .withDescription("Allows Create and EditAll but denies one test case operation")
                    .withRules(List.of(allow, deny)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(uniquePrefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(uniquePrefix + "_user")
                    .withEmail(uniquePrefix + "_user@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    return clientFor(user);
  }

  private static List<UUID> ownerIds(TestCase testCase) {
    return testCase.getOwners().stream().map(EntityReference::getId).toList();
  }

  private static String csvRowWithTags(
      String name, String description, String entityFqn, String tags) {
    return String.join(
            ",",
            name,
            "",
            description,
            "tableRowCountToEqual",
            entityFqn,
            "",
            ROW_COUNT_100,
            "",
            "",
            "",
            tags,
            "")
        + "\n";
  }

  private static CsvImportResult importCsvAs(
      OpenMetadataClient client, String tableFqn, String csv, boolean dryRun) {
    String raw = client.testCases().importCsv(tableFqn, csv, dryRun, "table");
    return JsonUtils.readValue(raw, CsvImportResult.class);
  }

  private static void assertForbidden(org.junit.jupiter.api.function.Executable update) {
    OpenMetadataException error = assertThrows(OpenMetadataException.class, update);
    assertTrue(
        error instanceof ForbiddenException || error.getCause() instanceof ForbiddenException,
        error.getMessage());
  }

  /** A client allowed EditAll on tables and test cases, but denied {@code denied} on test cases. */
  private static OpenMetadataClient clientEditAllButDeniedOnTestCase(
      String uniquePrefix, MetadataOperation denied) {
    return clientFor(userEditAllButDeniedOnTestCase(uniquePrefix, denied));
  }

  private static User userEditAllButDeniedOnTestCase(
      String uniquePrefix, MetadataOperation denied) {
    return userEditAllWithConditionalDenyOnTestCase(uniquePrefix, denied, null);
  }

  private static User userEditAllWithConditionalDenyOnTestCase(
      String uniquePrefix, MetadataOperation denied, String condition) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule allow =
        new Rule()
            .withName(uniquePrefix + "_allow")
            .withResources(List.of(Entity.TABLE, Entity.TEST_CASE))
            .withOperations(List.of(MetadataOperation.VIEW_ALL, MetadataOperation.EDIT_ALL))
            .withEffect(Rule.Effect.ALLOW);
    Rule deny =
        new Rule()
            .withName(uniquePrefix + "_deny")
            .withResources(List.of(Entity.TEST_CASE))
            .withOperations(List.of(denied))
            .withEffect(Rule.Effect.DENY)
            .withCondition(condition);
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(uniquePrefix + "_policy")
                    .withDescription("Allows EditAll but denies one test case operation")
                    .withRules(List.of(allow, deny)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(uniquePrefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    return admin
        .users()
        .create(
            new CreateUser()
                .withName(uniquePrefix + "_user")
                .withEmail(uniquePrefix + "_user@test.openmetadata.org")
                .withRoles(List.of(role.getId())));
  }

  private static OpenMetadataClient clientGrantedOnTestCase(
      String uniquePrefix, MetadataOperation... operations) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule allow =
        new Rule()
            .withName(uniquePrefix + "_allow")
            .withResources(List.of(Entity.TEST_CASE))
            .withOperations(List.of(operations))
            .withEffect(Rule.Effect.ALLOW);
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(uniquePrefix + "_policy")
                    .withDescription("Grants test case operations for a permission IT")
                    .withRules(List.of(allow)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(uniquePrefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(uniquePrefix + "_user")
                    .withEmail(uniquePrefix + "_user@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    return clientFor(user);
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  /** The caller's access to DeleteTestCaseFailedRowsSample, or null when it is not advertised. */
  private static Permission.Access failedRowsSampleDeleteAccess(
      OpenMetadataClient client, TestCase testCase) {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/permissions/" + Entity.TEST_CASE + "/" + testCase.getId(),
                null);
    return JsonUtils.readValue(response, ResourcePermission.class).getPermissions().stream()
        .filter(
            permission ->
                permission.getOperation() == MetadataOperation.DELETE_TEST_CASE_FAILED_ROWS_SAMPLE)
        .map(Permission::getAccess)
        .findFirst()
        .orElse(null);
  }

  private static void assertFailedRowsSampleGone(OpenMetadataClient admin, String testCaseId) {
    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class, () -> admin.testCases().getFailedRowsSample(testCaseId));
    assertEquals(404, missing.getStatusCode());
  }

  @Test
  void test_failedRowsSampleMasksPiiColumnsNamedWithDifferentCase(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    Table withPii = client.tables().get(table.getId().toString(), "columns,tags");
    withPii
        .getColumns()
        .get(1)
        .setTags(
            List.of(
                new TagLabel()
                    .withTagFQN(PIIMasker.SENSITIVE_PII_TAG)
                    .withSource(TagLabel.TagSource.CLASSIFICATION)));
    client.tables().update(withPii.getId().toString(), withPii);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("pii_failed_rows_case"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new org.openmetadata.schema.api.tests.CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
                .withResult("Row count mismatch"));
    // Failed-row samples validate column names ignoring case, so "NAME" is accepted for "name".
    client
        .testCases()
        .addFailedRowsSample(
            testCase.getId().toString(),
            new org.openmetadata.schema.type.TableData()
                .withColumns(List.of("ID", "NAME"))
                .withRows(List.of(List.of("1", "Alice"))));
    User reader = UserTestFactory.createUser(ns, "pii_failed_rows_reader");
    OpenMetadataClient readerClient =
        SdkClients.createClient(reader.getEmail(), reader.getEmail(), new String[] {});

    org.openmetadata.schema.type.TableData masked =
        readerClient.testCases().getFailedRowsSample(testCase.getId().toString());

    assertEquals(List.of("ID", "NAME [MASKED]"), masked.getColumns());
    assertEquals(List.of("1", PIIMasker.MASKED_VALUE), masked.getRows().getFirst());
  }

  private Table createTableWithName(TestNamespace ns, String nameSuffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    String shortId = ns.uniqueShortId();

    // Create service using existing pattern
    org.openmetadata.schema.services.connections.database.PostgresConnection conn =
        org.openmetadata.sdk.fluent.DatabaseServices.postgresConnection()
            .hostPort("localhost:5432")
            .username("test")
            .build();

    DatabaseService service =
        org.openmetadata.sdk.fluent.DatabaseServices.builder()
            .name("pg2_" + shortId)
            .connection(conn)
            .description("Test Postgres service")
            .create();

    // Create database
    org.openmetadata.schema.api.data.CreateDatabase dbReq =
        new org.openmetadata.schema.api.data.CreateDatabase();
    dbReq.setName("db2_" + shortId);
    dbReq.setService(service.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.Database database = client.databases().create(dbReq);

    // Create schema
    org.openmetadata.schema.api.data.CreateDatabaseSchema schemaReq =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema();
    schemaReq.setName("sc2_" + shortId);
    schemaReq.setDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(schemaReq);

    // Create table with unique name
    String tableName = shortId + nameSuffix;
    CreateTable createTable =
        new CreateTable()
            .withName(tableName)
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(
                    new Column()
                        .withName("id")
                        .withDataType(ColumnDataType.INT)
                        .withDescription("Primary key")));

    return client.tables().create(createTable);
  }

  // ===================================================================
  // TESTS USING SHARED ENTITIES
  // ===================================================================

  @Test
  void test_testCaseWithTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case with PII tag
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("tagged_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getTags());
    assertTrue(
        testCase.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())));

    // Update to add another tag
    TestCase fetched = client.testCases().get(testCase.getId().toString(), "tags");
    fetched.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL, shared.PERSONAL_DATA_TAG_LABEL));
    TestCase updated = client.testCases().update(fetched.getId().toString(), fetched);

    assertEquals(2, updated.getTags().size());
  }

  @Test
  void test_testCaseWithDescription(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create test case with detailed description
    String description = "This test case validates that the row count equals the expected value";
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("described_test_case"));
    request.setDescription(description);
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertEquals(description, testCase.getDescription());

    // Update description
    TestCase fetched = client.testCases().get(testCase.getId().toString());
    String newDescription = "Updated description for test case";
    fetched.setDescription(newDescription);
    TestCase updated = client.testCases().update(fetched.getId().toString(), fetched);

    assertEquals(newDescription, updated.getDescription());
  }

  @Test
  void test_testCaseWithSharedOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case with shared user as owner
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("owned_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setOwners(List.of(shared.USER1_REF));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getOwners());
    assertEquals(1, testCase.getOwners().size());
    assertEquals(shared.USER1.getId(), testCase.getOwners().get(0).getId());

    // Change owner to USER2
    TestCase fetched = client.testCases().get(testCase.getId().toString(), "owners");
    fetched.setOwners(List.of(shared.USER2_REF));
    TestCase updated = client.testCases().update(fetched.getId().toString(), fetched);

    assertEquals(1, updated.getOwners().size());
    assertEquals(shared.USER2.getId(), updated.getOwners().get(0).getId());
  }

  @Test
  void test_testCaseWithTeamOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case with team as owner
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("team_owned_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    // TEAM11 aliases the shared Group team used for direct ownership.
    request.setOwners(List.of(shared.TEAM11.getEntityReference()));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getOwners());
    assertEquals(1, testCase.getOwners().size());
    assertEquals(shared.TEAM11.getId(), testCase.getOwners().get(0).getId());
  }

  @Test
  void test_testCaseWithGlossaryTermTag(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case with glossary term tag
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("glossary_tagged_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setTags(List.of(shared.GLOSSARY1_TERM1_LABEL));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getTags());
    assertTrue(
        testCase.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.GLOSSARY1_TERM1_LABEL.getTagFQN())));
  }

  @Test
  void test_testCaseResolutionStatusWorkflow(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create a test case
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("resolution_workflow_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Add a failed test result to trigger incident creation
    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    failedResult.setTimestamp(System.currentTimeMillis());
    failedResult.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    failedResult.setResult("Test failed - triggering incident");

    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    // Fetch test case to get incident ID
    TestCase fetchedWithIncident =
        client.testCases().get(testCase.getId().toString(), "incidentId");

    // Create resolution status - Acknowledge the incident
    org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus ackStatus =
        new org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus();
    ackStatus.setTestCaseResolutionStatusType(
        org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Ack);
    ackStatus.setTestCaseReference(testCase.getFullyQualifiedName());

    org.openmetadata.schema.tests.type.TestCaseResolutionStatus createdAck =
        client.testCaseResolutionStatuses().create(ackStatus);

    assertNotNull(createdAck);
    assertEquals(
        org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Ack,
        createdAck.getTestCaseResolutionStatusType());

    // Create resolution status - Assign to a user
    org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus assignedStatus =
        new org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus();
    assignedStatus.setTestCaseResolutionStatusType(
        org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Assigned);
    assignedStatus.setTestCaseReference(testCase.getFullyQualifiedName());
    assignedStatus.setTestCaseResolutionStatusDetails(
        new org.openmetadata.schema.tests.type.Assigned().withAssignee(shared.USER1_REF));

    org.openmetadata.schema.tests.type.TestCaseResolutionStatus createdAssigned =
        client.testCaseResolutionStatuses().create(assignedStatus);

    assertNotNull(createdAssigned);
    assertEquals(
        org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Assigned,
        createdAssigned.getTestCaseResolutionStatusType());
  }

  @Test
  void test_searchListIncidentIdClearedAfterResolve(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("incident_search_resolve"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
                .withResult("Test failed - trigger incident"));

    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fields", "*")
            .queryParam("entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">")
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "100")
            .queryParam("offset", "0")
            .build();

    // The failure materializes the incident into the search document (compute-at-index).
    Awaitility.await("search/list shows the open incident")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(() -> assertNotNull(searchListIncidentId(client, table, testCase, options)));

    // Acknowledge then resolve: pure status transitions, no new test result.
    client
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Ack));
    client
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Resolved)
                .withTestCaseResolutionStatusDetails(
                    new org.openmetadata.schema.tests.type.Resolved()
                        .withTestCaseFailureComment("Resolved by integration test")));

    // A resolve carries no test result, so only the targeted search update can clear the pointer.
    Awaitility.await("search/list incidentId cleared after resolve")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(() -> assertNull(searchListIncidentId(client, table, testCase, options)));
  }

  private UUID searchListIncidentId(
      OpenMetadataClient client, Table table, TestCase testCase, RequestOptions options) {
    String responseJson =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options);
    TestCaseResource.TestCaseList result =
        JsonUtils.readValue(responseJson, TestCaseResource.TestCaseList.class);
    TestCase matching =
        result.getData().stream()
            .filter(tc -> testCase.getId().equals(tc.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(matching, "Expected created test case in search/list response");
    return matching.getIncidentId();
  }

  @Test
  void test_searchListReturnsIncidentIdWhenFieldsIncludeAll(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("incident_search_list"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    failedResult.setTimestamp(System.currentTimeMillis());
    failedResult.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    failedResult.setResult("Test failed - trigger incident");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    Awaitility.await("open incident on " + testCase.getName() + " set on the test case")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetched =
                  client.testCases().get(testCase.getId().toString(), "incidentId,testCaseResult");
              assertNotNull(fetched.getIncidentId());
              assertNotNull(fetched.getTestCaseResult());
            });

    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fields", "*")
            .queryParam("entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">")
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "100")
            .queryParam("offset", "0")
            .build();

    Awaitility.await("test case present in ES-backed search/list with incidentId")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String responseJson =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options);
              TestCaseResource.TestCaseList result =
                  JsonUtils.readValue(responseJson, TestCaseResource.TestCaseList.class);

              TestCase matching =
                  result.getData().stream()
                      .filter(tc -> testCase.getId().equals(tc.getId()))
                      .findFirst()
                      .orElse(null);

              assertNotNull(matching, "Expected created test case in search/list response");
              assertNotNull(
                  matching.getIncidentId(),
                  "search/list with fields=* must include incidentId even when testCaseResult is"
                      + " present");
            });
  }

  @Test
  void test_incidentStatusInlinedInGetAndSearchList(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("incident_status_inline"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis())
            .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
            .withResult("Test failed - trigger incident");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    Awaitility.await("incidentStatus populated on single get")
        .atMost(90, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetched =
                  client.testCases().get(testCase.getId().toString(), "incidentStatus");
              assertNotNull(fetched.getIncidentStatus());
              assertEquals(
                  TestCaseResolutionStatusTypes.New,
                  fetched.getIncidentStatus().getTestCaseResolutionStatusType());
            });

    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fields", "incidentStatus")
            .queryParam("entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">")
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "100")
            .queryParam("offset", "0")
            .build();

    Awaitility.await("incidentStatus inlined in ES-backed search/list")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String responseJson =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options);
              TestCaseResource.TestCaseList result =
                  JsonUtils.readValue(responseJson, TestCaseResource.TestCaseList.class);

              TestCase matching =
                  result.getData().stream()
                      .filter(tc -> testCase.getId().equals(tc.getId()))
                      .findFirst()
                      .orElse(null);

              assertNotNull(matching, "Expected created test case in search/list response");
              assertNotNull(
                  matching.getIncidentStatus(),
                  "search/list with fields=incidentStatus must inline the incident status");
              assertEquals(
                  TestCaseResolutionStatusTypes.New,
                  matching.getIncidentStatus().getTestCaseResolutionStatusType());
            });
  }

  /** The Explore panel's incidents tab lists a table's latest incidents by origin. */
  @Test
  void test_failedResultOpensANewIncidentListedForItsTable(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = createTable(ns);
    final TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("incident_by_origin"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "10")
            .create();
    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(TestCaseStatus.Failed)
                .withResult("Row count 15 exceeded maximum 10"));

    Awaitility.await("the table's latest incidents list the failure as New")
        .atMost(90, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertEquals(
                    List.of(TestCaseResolutionStatusTypes.New),
                    latestIncidentTypesOf(client, table, testCase)));
  }

  private List<TestCaseResolutionStatusTypes> latestIncidentTypesOf(
      OpenMetadataClient client, Table table, TestCase testCase) {
    final ListParams params =
        new ListParams()
            .withLatest(true)
            .withLimit(100)
            .addFilter("originEntityFQN", table.getFullyQualifiedName());
    return client.testCaseResolutionStatuses().list(params).getData().stream()
        .filter(status -> testCase.getId().equals(status.getTestCaseReference().getId()))
        .map(TestCaseResolutionStatus::getTestCaseResolutionStatusType)
        .toList();
  }

  @Test
  void test_incidentReopensAsNewAfterResolveAndNewFailure(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("incident_reopen"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis())
            .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
            .withResult("Initial failure");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    final java.util.UUID firstIncidentId =
        Awaitility.await("first incident opened on " + testCase.getName())
            .atMost(90, TimeUnit.SECONDS)
            .pollInterval(Duration.ofSeconds(2))
            .pollDelay(Duration.ZERO)
            .until(
                () -> {
                  TestCase fetched =
                      client.testCases().get(testCase.getId().toString(), "incidentId");
                  return fetched.getIncidentId();
                },
                java.util.Objects::nonNull);

    // Mirror Incident Manager flow: New -> Ack -> Resolved, then verify a new failure reopens.
    org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus ackStatus =
        new org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus()
            .withTestCaseReference(testCase.getFullyQualifiedName())
            .withTestCaseResolutionStatusType(
                org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Ack);
    client.testCaseResolutionStatuses().create(ackStatus);

    Awaitility.await("incident of " + testCase.getName() + " acknowledged")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              org.openmetadata.schema.tests.type.TestCaseResolutionStatus latestStatus =
                  latestIncidentStatus(client, testCase.getFullyQualifiedName());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Ack,
                  latestStatus.getTestCaseResolutionStatusType());
              assertEquals(firstIncidentId, latestStatus.getStateId());
            });

    org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus resolvedStatus =
        new org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus()
            .withTestCaseReference(testCase.getFullyQualifiedName())
            .withTestCaseResolutionStatusType(
                org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Resolved)
            .withTestCaseResolutionStatusDetails(
                new org.openmetadata.schema.tests.type.Resolved()
                    .withTestCaseFailureComment("Resolved by integration test"));
    client.testCaseResolutionStatuses().create(resolvedStatus);

    Awaitility.await("incident of " + testCase.getName() + " resolved")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              org.openmetadata.schema.tests.type.TestCaseResolutionStatus latestStatus =
                  latestIncidentStatus(client, testCase.getFullyQualifiedName());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Resolved,
                  latestStatus.getTestCaseResolutionStatusType());
              assertEquals(firstIncidentId, latestStatus.getStateId());
            });

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedAgain =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis() + 1)
            .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
            .withResult("Failure after resolve");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedAgain);

    Awaitility.await("new incident opened on " + testCase.getName() + " after resolve")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetched =
                  client
                      .testCases()
                      .get(testCase.getId().toString(), "incidentId,testCaseResult,testCaseStatus");
              assertNotNull(fetched.getIncidentId());
              assertNotEquals(firstIncidentId, fetched.getIncidentId());
              assertNotNull(fetched.getTestCaseResult());
              assertEquals(fetched.getIncidentId(), fetched.getTestCaseResult().getIncidentId());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseStatus.Failed,
                  fetched.getTestCaseStatus());

              org.openmetadata.schema.tests.type.TestCaseResolutionStatus latestStatus =
                  latestIncidentStatus(client, testCase.getFullyQualifiedName());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.New,
                  latestStatus.getTestCaseResolutionStatusType());
              assertEquals(fetched.getIncidentId(), latestStatus.getStateId());
            });

    Awaitility.await("reopened incident of " + testCase.getName() + " listed for its table")
        .atMost(180, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              RequestOptions options =
                  RequestOptions.builder()
                      .queryParam("fields", "*")
                      .queryParam(
                          "entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">")
                      .queryParam("includeAllTests", "true")
                      .queryParam("limit", "100")
                      .queryParam("offset", "0")
                      .build();

              String responseJson =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options);
              TestCaseResource.TestCaseList result =
                  JsonUtils.readValue(responseJson, TestCaseResource.TestCaseList.class);

              TestCase matching =
                  result.getData().stream()
                      .filter(tc -> testCase.getId().equals(tc.getId()))
                      .findFirst()
                      .orElse(null);

              assertNotNull(matching, "Expected reopened test case in search/list response");
              assertNotNull(matching.getIncidentId());
              assertNotEquals(firstIncidentId, matching.getIncidentId());
              assertNotNull(matching.getTestCaseResult());
              assertEquals(matching.getIncidentId(), matching.getTestCaseResult().getIncidentId());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseStatus.Failed,
                  matching.getTestCaseStatus());
            });
  }

  @Test
  void test_incidentIdDerivation_followsLatestUnresolvedTcrs(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("incident_derivation"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    TestCase beforeIncident = client.testCases().get(testCase.getId().toString(), "incidentId");
    assertNull(beforeIncident.getIncidentId(), "no incident yet -> incidentId must be null");

    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
                .withResult("Initial failure"));

    final UUID stateId =
        Awaitility.await("incident opened on " + testCase.getName())
            .atMost(90, TimeUnit.SECONDS)
            .pollInterval(Duration.ofSeconds(2))
            .pollDelay(Duration.ZERO)
            .until(
                () ->
                    client
                        .testCases()
                        .get(testCase.getId().toString(), "incidentId")
                        .getIncidentId(),
                java.util.Objects::nonNull);

    client
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Ack));

    Awaitility.await("Ack keeps the ongoing incident pointer")
        .atMost(90, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              org.openmetadata.schema.tests.type.TestCaseResolutionStatus latestStatus =
                  latestIncidentStatus(client, testCase.getFullyQualifiedName());
              assertEquals(
                  TestCaseResolutionStatusTypes.Ack,
                  latestStatus.getTestCaseResolutionStatusType());
              TestCase fetched = client.testCases().get(testCase.getId().toString(), "incidentId");
              assertEquals(stateId, fetched.getIncidentId());
            });

    client
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Resolved)
                .withTestCaseResolutionStatusDetails(
                    new org.openmetadata.schema.tests.type.Resolved()
                        .withTestCaseFailureComment("Resolved by integration test")));

    Awaitility.await("Resolved clears the ongoing incident pointer")
        .atMost(90, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetched = client.testCases().get(testCase.getId().toString(), "incidentId");
              assertNull(fetched.getIncidentId());
              assertNull(
                  bulkListedIncidentId(client, table, testCase),
                  "bulk list derivation must also clear the pointer after resolve");
            });

    CreateTestCaseResolutionStatus ackAfterResolve =
        new CreateTestCaseResolutionStatus()
            .withTestCaseReference(testCase.getFullyQualifiedName())
            .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Ack);
    assertThrows(
        OpenMetadataException.class,
        () -> client.testCaseResolutionStatuses().create(ackAfterResolve),
        "a resolved incident is final and must not accept Ack");
    assertNull(
        client.testCases().get(testCase.getId().toString(), "incidentId").getIncidentId(),
        "a rejected reopen must leave the incident closed");

    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis() + 1)
                .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed)
                .withResult("Failing again after resolution"));

    final UUID reopenedIncidentId =
        Awaitility.await("a failure after resolution opens a new incident")
            .atMost(90, TimeUnit.SECONDS)
            .pollInterval(Duration.ofSeconds(2))
            .pollDelay(Duration.ZERO)
            .until(
                () ->
                    client
                        .testCases()
                        .get(testCase.getId().toString(), "incidentId")
                        .getIncidentId(),
                java.util.Objects::nonNull);
    assertNotEquals(
        stateId, reopenedIncidentId, "the new failure must not reuse the resolved incident");

    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis() + 2)
                .withTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success)
                .withResult("Passing while incident open"));

    Awaitility.await("open incident stays visible while the test passes")
        .atMost(90, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              TestCase fetched =
                  client.testCases().get(testCase.getId().toString(), "incidentId,testCaseResult");
              assertNotNull(fetched.getTestCaseResult());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseStatus.Success,
                  fetched.getTestCaseResult().getTestCaseStatus());
              assertEquals(reopenedIncidentId, fetched.getIncidentId());
            });
  }

  private UUID bulkListedIncidentId(OpenMetadataClient client, Table table, TestCase testCase) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fields", "incidentId")
            .queryParam("entityLink", "<#E::table::" + table.getFullyQualifiedName() + ">")
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "100")
            .build();

    String responseJson =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/dataQuality/testCases", null, options);
    TestCaseResource.TestCaseList result =
        JsonUtils.readValue(responseJson, TestCaseResource.TestCaseList.class);

    return result.getData().stream()
        .filter(tc -> testCase.getId().equals(tc.getId()))
        .findFirst()
        .map(TestCase::getIncidentId)
        .orElse(null);
  }

  private TestCaseResolutionStatus latestIncidentStatus(
      OpenMetadataClient client, String testCaseFqn) {
    ListParams params =
        new ListParams().withLatest(true).withLimit(10).addFilter("testCaseFQN", testCaseFqn);
    ListResponse<TestCaseResolutionStatus> response =
        client.testCaseResolutionStatuses().searchList(params);
    assertEquals(1, response.getData().size());
    return response.getData().getFirst();
  }

  @Test
  void test_listTestCasesFilteredByOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case owned by USER1
    CreateTestCase request1 = new CreateTestCase();
    request1.setName(ns.prefix("owner_filter_test1"));
    request1.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request1.setTestDefinition("tableRowCountToEqual");
    request1.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request1.setOwners(List.of(shared.USER1_REF));
    client.testCases().create(request1);

    // Create test case owned by USER2
    CreateTestCase request2 = new CreateTestCase();
    request2.setName(ns.prefix("owner_filter_test2"));
    request2.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request2.setTestDefinition("tableRowCountToEqual");
    request2.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("200")));
    request2.setOwners(List.of(shared.USER2_REF));
    client.testCases().create(request2);

    // Scope the list to this table's entityLink. A global list returns test cases attached via
    // entityLink to tables that have already been hard-deleted by other concurrent tests; the SDK
    // then tries to hydrate the dead table reference and the call fails with 404. Cascade delete
    // does not clean up test cases attached via entityLink (no parent→child Relationship row).
    String entityLink = "<#E::table::" + table.getFullyQualifiedName() + ">";
    ListResponse<TestCase> allTestCases =
        client.testCases().list(new ListParams().setLimit(100).addFilter("entityLink", entityLink));
    assertTrue(allTestCases.getData().size() >= 2);
  }

  @Test
  void test_testCaseWithMultipleTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case with multiple tags from different sources
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("multi_tagged_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setTags(
        List.of(
            shared.PII_SENSITIVE_TAG_LABEL,
            shared.PERSONAL_DATA_TAG_LABEL,
            shared.GLOSSARY1_TERM1_LABEL));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getTags());
    assertEquals(3, testCase.getTags().size());

    // Verify all tag types are present
    boolean hasPiiSensitive =
        testCase.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN()));
    boolean hasPersonalData =
        testCase.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.PERSONAL_DATA_TAG_LABEL.getTagFQN()));
    boolean hasGlossaryTerm =
        testCase.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.GLOSSARY1_TERM1_LABEL.getTagFQN()));

    assertTrue(hasPiiSensitive, "Should have PII Sensitive tag");
    assertTrue(hasPersonalData, "Should have Personal Data tag");
    assertTrue(hasGlossaryTerm, "Should have Glossary term tag");
  }

  @Test
  void test_testCaseWithMultipleUserOwners(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    // Create test case with multiple user owners
    // Note: Ownership rule allows either multiple users OR single team, not mix
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("multi_owner_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setOwners(List.of(shared.USER1_REF, shared.USER2_REF));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getOwners());
    assertEquals(2, testCase.getOwners().size());
    assertTrue(testCase.getOwners().stream().anyMatch(o -> o.getId().equals(shared.USER1.getId())));
    assertTrue(testCase.getOwners().stream().anyMatch(o -> o.getId().equals(shared.USER2.getId())));
  }

  @Test
  void test_testCaseCreatedByAdmin(TestNamespace ns) {
    // Use admin client to create test case and verify createdBy/updatedBy
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("admin_created_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    TestCase testCase = client.testCases().create(request);

    assertNotNull(testCase);
    assertNotNull(testCase.getUpdatedBy());
    // Admin creates the entity
    assertEquals("admin", testCase.getUpdatedBy());
  }

  @Test
  void test_testCaseResultSummary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create test case
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("result_summary_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Add multiple results with different statuses
    long baseTime = System.currentTimeMillis() - 86400000L * 7; // 7 days ago

    // Day 1-3: Success
    for (int i = 0; i < 3; i++) {
      org.openmetadata.schema.api.tests.CreateTestCaseResult result =
          new org.openmetadata.schema.api.tests.CreateTestCaseResult();
      result.setTimestamp(baseTime + (i * 86400000L));
      result.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
      result.setResult("Day " + (i + 1) + " passed");
      client.testCaseResults().create(testCase.getFullyQualifiedName(), result);
    }

    // Day 4-5: Failed
    for (int i = 3; i < 5; i++) {
      org.openmetadata.schema.api.tests.CreateTestCaseResult result =
          new org.openmetadata.schema.api.tests.CreateTestCaseResult();
      result.setTimestamp(baseTime + (i * 86400000L));
      result.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
      result.setResult("Day " + (i + 1) + " failed");
      client.testCaseResults().create(testCase.getFullyQualifiedName(), result);
    }

    // Fetch test case with result - should have latest (failed)
    TestCase fetchedCase = client.testCases().get(testCase.getId().toString(), "testCaseResult");

    assertNotNull(fetchedCase.getTestCaseResult());
    assertEquals(
        org.openmetadata.schema.tests.type.TestCaseStatus.Failed,
        fetchedCase.getTestCaseResult().getTestCaseStatus());
  }

  @Test
  void test_deleteTestCaseResult(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create test case
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("delete_result_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Add two results
    long timestamp1 = System.currentTimeMillis() - 86400000L;
    long timestamp2 = System.currentTimeMillis();

    org.openmetadata.schema.api.tests.CreateTestCaseResult result1 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    result1.setTimestamp(timestamp1);
    result1.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
    result1.setResult("First result");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result1);

    org.openmetadata.schema.api.tests.CreateTestCaseResult result2 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    result2.setTimestamp(timestamp2);
    result2.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    result2.setResult("Second result");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result2);

    // Delete the latest result
    client.testCaseResults().delete(testCase.getFullyQualifiedName(), timestamp2);

    Awaitility.await("Wait for test case result deletion to be reflected")
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(500, TimeUnit.MILLISECONDS)
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetchedCase =
                  client.testCases().get(testCase.getId().toString(), "testCaseResult");
              assertNotNull(fetchedCase.getTestCaseResult());
              assertEquals(timestamp1, fetchedCase.getTestCaseResult().getTimestamp());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseStatus.Success,
                  fetchedCase.getTestCaseResult().getTestCaseStatus());
            });
  }

  @Test
  void post_testWithoutRequiredFields_4xx(TestNamespace ns) {
    CreateTestCase request = new CreateTestCase();
    request.setName(null);
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));

    assertThrows(Exception.class, () -> createEntity(request), "Should fail when name is null");
  }

  @Test
  void post_testWithInvalidParamValues_4xx(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request1 = new CreateTestCase();
    request1.setName(ns.prefix("invalid_param"));
    request1.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request1.setTestDefinition("columnValuesMissingCount");
    request1.setParameterValues(List.of());

    assertThrows(
        Exception.class,
        () -> createEntity(request1),
        "Should fail when required parameter is missing");

    CreateTestCase request2 = new CreateTestCase();
    request2.setName(ns.prefix("extra_param"));
    request2.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request2.setTestDefinition("tableRowCountToEqual");
    request2.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("value").withValue("100"),
            new TestCaseParameterValue().withName("invalidParameter").withValue("200")));

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Should fail when invalid parameter is provided");
  }

  @Test
  void post_testWithInvalidFailureThreshold_4xx(TestNamespace ns) {
    Table table = createTable(ns);
    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    InvalidRequestException negative =
        assertThrows(
            InvalidRequestException.class,
            () ->
                createEntity(
                    thresholdRequest(
                        ns,
                        "negative_threshold",
                        columnLink,
                        "columnValuesToBeNotNull",
                        new TestCaseParameterValue().withName("threshold").withValue("-1"))));
    assertTrue(
        negative.getMessage().contains("threshold")
            && negative.getMessage().contains("must not be negative"),
        "The error must explain the negative threshold but was: " + negative.getMessage());

    // A percentage of the failing rows cannot go past 100 for a row-countable test.
    InvalidRequestException overHundred =
        assertThrows(
            InvalidRequestException.class,
            () ->
                createEntity(
                    thresholdRequest(
                        ns,
                        "percentage_over_100",
                        columnLink,
                        "columnValuesToBeNotNull",
                        new TestCaseParameterValue().withName("threshold").withValue("150"),
                        new TestCaseParameterValue()
                            .withName("thresholdUnit")
                            .withValue("PERCENTAGE"))));
    assertTrue(
        overHundred.getMessage().contains("cannot exceed 100"),
        "The error must explain the 100% cap but was: " + overHundred.getMessage());

    // A row tolerance means nothing on the `matchEnum: false` branch.
    InvalidRequestException withoutMatchEnum =
        assertThrows(
            InvalidRequestException.class,
            () ->
                createEntity(
                    thresholdRequest(
                        ns,
                        "in_set_without_match_enum",
                        columnLink,
                        "columnValuesToBeInSet",
                        new TestCaseParameterValue().withName("allowedValues").withValue("[1,2]"),
                        new TestCaseParameterValue().withName("matchEnum").withValue("false"),
                        new TestCaseParameterValue().withName("threshold").withValue("10"))));
    assertTrue(
        withoutMatchEnum.getMessage().contains("matchEnum"),
        "The error must name matchEnum but was: " + withoutMatchEnum.getMessage());
  }

  @Test
  void post_testWithStatisticalPercentageThresholdOver100_200(TestNamespace ns) {
    Table table = createTable(ns);
    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    // The threshold is a deviation from the bounds here, not a share of the rows, so tolerating the
    // mean being 200% off is loose but coherent — the cap is class-aware, not a blanket range
    // check.
    TestCase testCase =
        createEntity(
            thresholdRequest(
                ns,
                "mean_percentage_over_100",
                columnLink,
                "columnValueMeanToBeBetween",
                new TestCaseParameterValue().withName("minValueForMeanInCol").withValue("10"),
                new TestCaseParameterValue().withName("maxValueForMeanInCol").withValue("20"),
                new TestCaseParameterValue().withName("threshold").withValue("200"),
                new TestCaseParameterValue().withName("thresholdUnit").withValue("PERCENTAGE")));

    assertNotNull(testCase.getId());
  }

  @Test
  void post_and_put_testWithNegativeCustomSqlComparisonBound_200(TestNamespace ns) {
    Table table = createTable(ns);
    String tableLink = String.format("<#E::table::%s>", table.getFullyQualifiedName());

    // `tableCustomSQLQuery` declares `thresholdUnit`, but its `threshold` is the bound the SQL
    // result is compared against through `operator` rather than a failure tolerance, so a signed
    // delta compared with `>=` legitimately carries a negative one.
    TestCase testCase =
        createEntity(
            thresholdRequest(
                ns,
                "custom_sql_negative_bound",
                tableLink,
                "tableCustomSQLQuery",
                new TestCaseParameterValue()
                    .withName("sqlExpression")
                    .withValue("SELECT SUM(c1) - SUM(c2) FROM t"),
                new TestCaseParameterValue().withName("operator").withValue(">="),
                new TestCaseParameterValue().withName("threshold").withValue("-25")));
    assertNotNull(testCase.getId());

    // `validateTestParameters` runs on update too, so the bound must also survive a PUT.
    CreateTestCase update =
        thresholdRequest(
            ns,
            "custom_sql_negative_bound",
            tableLink,
            "tableCustomSQLQuery",
            new TestCaseParameterValue()
                .withName("sqlExpression")
                .withValue("SELECT SUM(c1) - SUM(c2) FROM t"),
            new TestCaseParameterValue().withName("operator").withValue(">="),
            new TestCaseParameterValue().withName("threshold").withValue("-50"));
    update.setDescription("Tolerating a wider negative delta");
    assertNotNull(updateEntity(testCase.getId().toString(), update).getId());
  }

  private CreateTestCase thresholdRequest(
      TestNamespace ns,
      String name,
      String entityLink,
      String testDefinition,
      TestCaseParameterValue... parameterValues) {
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix(name));
    request.setEntityLink(entityLink);
    request.setTestDefinition(testDefinition);
    request.setParameterValues(List.of(parameterValues));
    return request;
  }

  @Test
  void post_testWithWrongCaseColumnName_4xx(TestNamespace ns) {
    // Note: The original test uses "C1" literal against column "c'_+# 1" - completely different
    // strings
    // This tests that a non-matching column name is rejected (not case sensitivity)
    Table table = createTable(ns);

    // Use a column name that doesn't exist - mimics original behavior
    String wrongColumnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "C1");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("wrong_case_column"));
    request.setEntityLink(wrongColumnLink);
    request.setTestDefinition("columnValuesToBeNotNull");
    request.setParameterValues(List.of());

    assertThrows(
        Exception.class, () -> createEntity(request), "Should fail with invalid column name");
  }

  @Test
  void put_testCaseResults_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    String columnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("results_test"));
    request.setEntityLink(columnLink);
    request.setTestDefinition("columnValuesMissingCount");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("missingCountValue").withValue("100")));

    TestCase testCase = createEntity(request);

    long timestamp1 = System.currentTimeMillis() - 86400000L;
    long timestamp2 = System.currentTimeMillis();

    org.openmetadata.schema.api.tests.CreateTestCaseResult result1 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    result1.setTimestamp(timestamp1);
    result1.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
    result1.setResult("First test result");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result1);

    org.openmetadata.schema.api.tests.CreateTestCaseResult result2 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    result2.setTimestamp(timestamp2);
    result2.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    result2.setResult("Second test result");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result2);

    Awaitility.await("Wait for test case result to be reflected")
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(500, TimeUnit.MILLISECONDS)
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fetchedCase =
                  client.testCases().get(testCase.getId().toString(), "testCaseResult");
              assertNotNull(fetchedCase.getTestCaseResult());
              assertEquals(timestamp2, fetchedCase.getTestCaseResult().getTimestamp());
              assertEquals(
                  org.openmetadata.schema.tests.type.TestCaseStatus.Failed,
                  fetchedCase.getTestCaseResult().getTestCaseStatus());
            });
  }

  @Test
  void post_testCaseResultWithDurationAndErrorDetails_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "result_error_details");
    CreateTestCaseResult create = abortedResultWithErrorDetails();
    client.testCaseResults().create(testCase.getFullyQualifiedName(), create);

    assertDurationAndErrorDetails(
        create,
        client.testCases().get(testCase.getId().toString(), "testCaseResult").getTestCaseResult());

    List<TestCaseResult> stored = listTestCaseResults(testCase.getFullyQualifiedName());
    assertEquals(1, stored.size());
    assertDurationAndErrorDetails(create, stored.getFirst());
  }

  @Test
  void post_testCaseResultWithoutDurationOrErrorDetails_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "result_legacy_shape");
    CreateTestCaseResult create = new CreateTestCaseResult();
    create.setTimestamp(System.currentTimeMillis());
    create.setTestCaseStatus(TestCaseStatus.Success);
    create.setResult("legacy result");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), create);

    TestCaseResult stored = listTestCaseResults(testCase.getFullyQualifiedName()).getFirst();
    assertEquals("legacy result", stored.getResult());
    assertNull(stored.getDuration());
    assertNull(stored.getErrorDetails());
  }

  @Test
  void get_testCaseResultSearchLatestWithDurationAndErrorDetails_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "result_latest_error_details");
    CreateTestCaseResult create = abortedResultWithErrorDetails();
    client.testCaseResults().create(testCase.getFullyQualifiedName(), create);

    Awaitility.await(
            "latest result of " + testCase.getName() + " indexed with duration and error details")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String response =
                  searchLatestTestCaseResult(
                      testCase.getFullyQualifiedName(), TEST_CASE_RESULT_FIELDS);
              assertTrue(
                  response != null && !response.isBlank(),
                  "latest test case result must be returned once indexed");
              assertDurationAndErrorDetails(
                  create, JsonUtils.readValue(response, TestCaseResult.class));
            });
  }

  @Test
  void get_testCaseResultSearchLatestWithEvaluationScope_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "result_latest_evaluation_scope");
    TestCaseEvaluationScope scope =
        new TestCaseEvaluationScope()
            .withSampled(true)
            .withProfileSample(1000.0)
            .withProfileSampleType(ProfileSampleType.ROWS);
    CreateTestCaseResult create = new CreateTestCaseResult();
    create.setTimestamp(System.currentTimeMillis());
    create.setTestCaseStatus(TestCaseStatus.Success);
    create.setResult("passed");
    create.setEvaluationScope(scope);
    client.testCaseResults().create(testCase.getFullyQualifiedName(), create);

    Awaitility.await(
            "latest result of " + testCase.getName() + " indexed with its evaluation scope")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String response =
                  searchLatestTestCaseResult(
                      testCase.getFullyQualifiedName(), TEST_CASE_RESULT_FIELDS);
              assertTrue(
                  response != null && !response.isBlank(),
                  "latest test case result must be returned once indexed");
              assertEquals(
                  scope, JsonUtils.readValue(response, TestCaseResult.class).getEvaluationScope());
            });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_thresholdSnapshotSurvivesPersistenceAndSearch(boolean applied, TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createRowCountTestCase(client, ns, "threshold_snapshot_" + applied);
    long timestamp = System.currentTimeMillis();
    TestCaseAppliedThreshold threshold =
        new TestCaseAppliedThreshold()
            .withApplied(applied)
            .withValue(5.0)
            .withUnit(ThresholdUnit.PERCENTAGE);
    CreateTestCaseResult create =
        new CreateTestCaseResult()
            .withTimestamp(timestamp)
            .withTestCaseStatus(TestCaseStatus.Success)
            .withAppliedThreshold(threshold)
            .withConfiguredMaxBound(110.0)
            .withMaxBound(115.5)
            .withDimensionResults(
                List.of(
                    new TestCaseDimensionResult()
                        .withId(UUID.randomUUID())
                        .withTestCaseResultId(UUID.randomUUID())
                        .withTimestamp(timestamp)
                        .withDimensionKey("channel=web")
                        .withDimensionValues(
                            List.of(new DimensionValue().withName("channel").withValue("web")))
                        .withTestCaseStatus(TestCaseStatus.Success)
                        .withConfiguredMaxBound(110.0)
                        .withMaxBound(115.5)));
    client.testCaseResults().create(testCase.getFullyQualifiedName(), create);

    TestCaseResult stored = listTestCaseResults(testCase.getFullyQualifiedName()).getFirst();
    assertEquals(threshold, stored.getAppliedThreshold());
    assertNull(stored.getConfiguredMinBound());
    assertEquals(110.0, stored.getConfiguredMaxBound());
    assertEquals(115.5, stored.getMaxBound());

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/dimensionResults/"
                    + URLEncoder.encode(testCase.getFullyQualifiedName(), StandardCharsets.UTF_8)
                        .replace("+", "%20"),
                null,
                RequestOptions.builder()
                    .queryParam("startTs", String.valueOf(timestamp - 1))
                    .queryParam("endTs", String.valueOf(timestamp + 1))
                    .build());
    TestCaseDimensionResult dimension =
        JsonUtils.readValue(response, new TypeReference<ResultList<TestCaseDimensionResult>>() {})
            .getData()
            .getFirst();
    assertEquals(threshold, dimension.getAppliedThreshold());
    assertNull(dimension.getConfiguredMinBound());
    assertEquals(110.0, dimension.getConfiguredMaxBound());
    assertEquals(115.5, dimension.getMaxBound());

    Awaitility.await("latest result of " + testCase.getName() + " indexed with its threshold")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String latest =
                  searchLatestTestCaseResult(
                      testCase.getFullyQualifiedName(), TEST_CASE_RESULT_FIELDS);
              assertTrue(latest != null && !latest.isBlank());
              TestCaseResult indexed = JsonUtils.readValue(latest, TestCaseResult.class);
              assertEquals(threshold, indexed.getAppliedThreshold());
              assertNull(indexed.getConfiguredMinBound());
              assertEquals(110.0, indexed.getConfiguredMaxBound());
              assertEquals(115.5, indexed.getMaxBound());
            });
  }

  private TestCase createRowCountTestCase(
      OpenMetadataClient client, TestNamespace ns, String name) {
    return TestCaseBuilder.create(client)
        .name(ns.prefix(name))
        .forTable(createTable(ns))
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  /** The SDK's list call deserializes into raw maps, so read the typed payload directly. */
  private List<TestCaseResult> listTestCaseResults(String testCaseFQN) {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseResults/" + testCaseFQN,
                null,
                RequestOptions.builder().build());
    return JsonUtils.readValue(response, new TypeReference<ResultList<TestCaseResult>>() {})
        .getData();
  }

  private static CreateTestCaseResult abortedResultWithErrorDetails() {
    CreateTestCaseResult create = new CreateTestCaseResult();
    create.setTimestamp(System.currentTimeMillis());
    create.setTestCaseStatus(TestCaseStatus.Aborted);
    create.setResult("Error computing tableRowCountToEqual: connection refused");
    create.setDuration(1234.5);
    create.setErrorDetails(
        new TestCaseErrorDetails()
            .withErrorType("OperationalError")
            .withMessage("connection refused")
            .withStackTrace("Traceback (most recent call last):\n  ...\nOperationalError"));
    return create;
  }

  private static void assertDurationAndErrorDetails(
      CreateTestCaseResult expected, TestCaseResult actual) {
    assertNotNull(actual);
    assertEquals(expected.getResult(), actual.getResult());
    assertEquals(expected.getDuration(), actual.getDuration());
    assertEquals(expected.getErrorDetails(), actual.getErrorDetails());
  }

  @Test
  void getTestCaseWithResult(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("with_result"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "10")
            .parameter("maxValue", "100")
            .create();

    long timestamp1 = System.currentTimeMillis() - 86400000L * 10;
    long timestamp2 = System.currentTimeMillis() - 86400000L;
    long timestamp3 = System.currentTimeMillis();

    org.openmetadata.schema.api.tests.CreateTestCaseResult createResult1 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    createResult1.setTimestamp(timestamp1);
    createResult1.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
    createResult1.setResult("Past result");
    org.openmetadata.schema.tests.type.TestCaseResult result1 =
        client.testCaseResults().create(testCase.getFullyQualifiedName(), createResult1);

    Awaitility.await("Wait for first result to be reflected")
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(500, TimeUnit.MILLISECONDS)
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fc1 = client.testCases().get(testCase.getId().toString(), "testCaseResult");
              assertEquals(result1.getTimestamp(), fc1.getTestCaseResult().getTimestamp());
            });

    org.openmetadata.schema.api.tests.CreateTestCaseResult createResult2 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    createResult2.setTimestamp(timestamp2);
    createResult2.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    createResult2.setResult("Recent result");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), createResult2);

    Awaitility.await("Wait for second result to be reflected")
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(500, TimeUnit.MILLISECONDS)
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fc2 = client.testCases().get(testCase.getId().toString(), "testCaseResult");
              assertEquals(timestamp2, fc2.getTestCaseResult().getTimestamp());
            });

    org.openmetadata.schema.api.tests.CreateTestCaseResult createResult3 =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    createResult3.setTimestamp(timestamp3);
    createResult3.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
    createResult3.setResult("Latest result");
    org.openmetadata.schema.tests.type.TestCaseResult result3 =
        client.testCaseResults().create(testCase.getFullyQualifiedName(), createResult3);

    Awaitility.await("Wait for third result to be reflected")
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(500, TimeUnit.MILLISECONDS)
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fc3 = client.testCases().get(testCase.getId().toString(), "testCaseResult");
              assertEquals(result3.getTimestamp(), fc3.getTestCaseResult().getTimestamp());
            });

    client.testCaseResults().delete(testCase.getFullyQualifiedName(), timestamp3);

    Awaitility.await("Wait for delete to be reflected")
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(500, TimeUnit.MILLISECONDS)
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestCase fc4 = client.testCases().get(testCase.getId().toString(), "testCaseResult");
              assertEquals(timestamp2, fc4.getTestCaseResult().getTimestamp());
            });
  }

  @Test
  void createUpdate_DynamicAssertionTests(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("dynamic_test"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setUseDynamicAssertion(true);

    TestCase testCase = createEntity(request);
    assertTrue(testCase.getUseDynamicAssertion());

    testCase.setUseDynamicAssertion(false);
    TestCase updated = client.testCases().update(testCase.getId().toString(), testCase);
    assertFalse(updated.getUseDynamicAssertion());
  }

  @Test
  void patch_entityComputePassedFailedRowCount(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("compute_rows_patch"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setComputePassedFailedRowCount(true);
    TestCase updated = client.testCases().update(testCase.getId().toString(), testCase);

    assertTrue(updated.getComputePassedFailedRowCount());
  }

  @Test
  void createUpdateDelete_tests_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase1 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("crud_test1"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "10")
            .parameter("maxValue", "100")
            .create();

    TestCase testCase2 =
        TestCaseBuilder.create(client)
            .name(ns.prefix("crud_test2"))
            .forTable(table)
            .testDefinition("tableColumnCountToEqual")
            .parameter("columnCount", "2")
            .create();

    assertNotNull(testCase1.getId());
    assertNotNull(testCase2.getId());

    testCase1.setDescription("Updated description");
    TestCase updated = client.testCases().update(testCase1.getId().toString(), testCase1);
    assertEquals("Updated description", updated.getDescription());

    client.testCases().delete(testCase1.getId().toString());
    assertThrows(Exception.class, () -> client.testCases().get(testCase1.getId().toString()));
  }

  @Test
  @org.junit.jupiter.api.Disabled(
      "API returns empty data instead of throwing exception after resolution")
  void resolved_test_case_deletes_sample_data(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("resolved_sample_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    failedResult.setTimestamp(System.currentTimeMillis());
    failedResult.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    failedResult.setResult("Test failed");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    org.openmetadata.schema.type.TableData sampleData =
        new org.openmetadata.schema.type.TableData();
    sampleData.setColumns(List.of("id"));
    sampleData.setRows(List.of(List.of("1"), List.of("2")));

    client.testCases().addFailedRowsSample(testCase.getId().toString(), sampleData);

    org.openmetadata.schema.type.TableData fetchedSample =
        client.testCases().getFailedRowsSample(testCase.getId().toString());
    assertNotNull(fetchedSample);

    org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus resolvedStatus =
        new org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus();
    resolvedStatus.setTestCaseResolutionStatusType(
        org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes.Resolved);
    resolvedStatus.setTestCaseReference(testCase.getFullyQualifiedName());
    resolvedStatus.setTestCaseResolutionStatusDetails(
        new org.openmetadata.schema.tests.type.Resolved().withResolvedBy(shared.USER1_REF));

    client.testCaseResolutionStatuses().create(resolvedStatus);

    assertThrows(
        Exception.class, () -> client.testCases().getFailedRowsSample(testCase.getId().toString()));
  }

  @Test
  void put_and_delete_failedRowSample_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("failed_row_sample_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    failedResult.setTimestamp(System.currentTimeMillis());
    failedResult.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    failedResult.setResult("Test failed");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    org.openmetadata.schema.type.TableData sampleData =
        new org.openmetadata.schema.type.TableData();
    sampleData.setColumns(List.of("id", "name"));
    sampleData.setRows(List.of(List.of("1", "test1"), List.of("2", "test2")));

    client.testCases().addFailedRowsSample(testCase.getId().toString(), sampleData);

    org.openmetadata.schema.type.TableData fetchedSample =
        client.testCases().getFailedRowsSample(testCase.getId().toString());

    assertNotNull(fetchedSample);
    assertEquals(2, fetchedSample.getColumns().size());
    assertEquals(2, fetchedSample.getRows().size());

    client.testCases().deleteFailedRowsSample(testCase.getId().toString());

    assertThrows(
        Exception.class, () -> client.testCases().getFailedRowsSample(testCase.getId().toString()));
  }

  @Test
  void put_failedRowSample_with_invalid_column_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("sample_invalid_col"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult failedResult =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    failedResult.setTimestamp(System.currentTimeMillis());
    failedResult.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Failed);
    failedResult.setResult("Test failed");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), failedResult);

    org.openmetadata.schema.type.TableData sampleData =
        new org.openmetadata.schema.type.TableData();
    sampleData.setColumns(List.of("arbitrary_column"));
    sampleData.setRows(List.of(List.of("data1"), List.of("data2")));

    assertThrows(
        Exception.class,
        () -> client.testCases().addFailedRowsSample(testCase.getId().toString(), sampleData),
        "Should fail with invalid column name");
  }

  @Test
  void patch_entityDescriptionAndTestAuthorizer(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("patch_desc_test"))
            .description("Original description")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    testCase.setDescription("Patched description");
    TestCase updated = client.testCases().update(testCase.getId().toString(), testCase);

    assertEquals("Patched description", updated.getDescription());
    assertNotNull(updated.getUpdatedBy());
  }

  @Test
  void wrongMinMaxTestParameter(TestNamespace ns) {
    Table table = createTable(ns);

    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("wrong_min_max"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToBeBetween");
    request.setParameterValues(
        List.of(
            new TestCaseParameterValue().withName("minValue").withValue("100"),
            new TestCaseParameterValue().withName("maxValue").withValue("50")));

    assertThrows(
        Exception.class, () -> createEntity(request), "Should fail when minValue > maxValue");
  }

  @Test
  void createTestCaseResults_wrongTs(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("wrong_ts"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    org.openmetadata.schema.api.tests.CreateTestCaseResult result =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    // Use timestamp in seconds (not milliseconds) - this should be rejected
    // 1725521153L is September 2024 in seconds, which is too small for milliseconds
    result.setTimestamp(1725521153L);
    result.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
    result.setResult("Wrong timestamp result");

    assertThrows(
        Exception.class,
        () -> client.testCaseResults().create(testCase.getFullyQualifiedName(), result),
        "Should fail with timestamp in seconds instead of milliseconds");
  }

  @Test
  void patch_testCaseResults_noChange(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("no_change_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    long timestamp = System.currentTimeMillis();

    org.openmetadata.schema.api.tests.CreateTestCaseResult result =
        new org.openmetadata.schema.api.tests.CreateTestCaseResult();
    result.setTimestamp(timestamp);
    result.setTestCaseStatus(org.openmetadata.schema.tests.type.TestCaseStatus.Success);
    result.setResult("Initial result");

    org.openmetadata.schema.tests.type.TestCaseResult createdResult =
        client.testCaseResults().create(testCase.getFullyQualifiedName(), result);

    assertNotNull(createdResult);
    assertEquals(
        org.openmetadata.schema.tests.type.TestCaseStatus.Success,
        createdResult.getTestCaseStatus());

    TestCase fetchedCase = client.testCases().get(testCase.getId().toString(), "testCaseResult");
    assertNotNull(fetchedCase.getTestCaseResult());
    assertEquals(timestamp, fetchedCase.getTestCaseResult().getTimestamp());
  }

  // ===================================================================
  // FLUENT API TESTS - Using TestCases static fluent API
  // ===================================================================

  @Test
  void testFluentCreateTestCase(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase testCase =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_create"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "50")
            .description("Created using fluent API")
            .execute();

    assertNotNull(testCase);
    assertNotNull(testCase.getId());
    assertEquals("Created using fluent API", testCase.getDescription());
  }

  @Test
  void testFluentCreateColumnLevelTest(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase testCase =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_column"))
            .forColumn(table, "id")
            .testDefinition("columnValuesToBeNotNull")
            .description("Column-level test via fluent API")
            .execute();

    assertNotNull(testCase);
    assertNotNull(testCase.getId());
    assertTrue(testCase.getEntityLink().contains("columns::id"));
  }

  @Test
  void testFluentFindAndLoad(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase created =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_find"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .execute();

    // Find by ID
    org.openmetadata.sdk.fluent.TestCases.FluentTestCase loaded =
        org.openmetadata.sdk.fluent.TestCases.find(created.getId()).fetch();

    assertNotNull(loaded);
    assertEquals(created.getId(), loaded.get().getId());
  }

  @Test
  void testFluentFindByName(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase created =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_find_name"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .execute();

    // Find by name
    org.openmetadata.sdk.fluent.TestCases.FluentTestCase loaded =
        org.openmetadata.sdk.fluent.TestCases.findByName(created.getFullyQualifiedName()).fetch();

    assertNotNull(loaded);
    assertEquals(created.getId(), loaded.get().getId());
  }

  @Test
  void testFluentUpdateAndSave(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase created =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_update"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .description("Initial description")
            .execute();

    // Update via fluent API
    org.openmetadata.sdk.fluent.TestCases.FluentTestCase loaded =
        org.openmetadata.sdk.fluent.TestCases.find(created.getId()).fetch();

    TestCase updated = loaded.withDescription("Updated description").save();

    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void testFluentDelete(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase created =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_delete"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .execute();

    // Delete via fluent API
    org.openmetadata.sdk.fluent.TestCases.find(created.getId()).delete().confirm();

    // Verify deleted
    TestCase deleted = getEntityIncludeDeleted(created.getId().toString());
    assertTrue(deleted.getDeleted());
  }

  @Test
  void testFluentList(TestNamespace ns) {
    Table table1 = createTable(ns);
    Table table2 = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    org.openmetadata.sdk.fluent.TestCases.create()
        .name(ns.prefix("fluent_list_1"))
        .forTable(table1)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .execute();

    org.openmetadata.sdk.fluent.TestCases.create()
        .name(ns.prefix("fluent_list_2"))
        .forTable(table2)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "200")
        .execute();

    // List via fluent API
    ListResponse<TestCase> response =
        org.openmetadata.sdk.fluent.TestCases.list().limit(10).execute();

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 2);
  }

  @Test
  void testFluentCreateOrUpdate(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    String testName = ns.prefix("fluent_upsert");

    // Create
    TestCase created =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(testName)
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .description("Initial")
            .createOrUpdate();

    assertNotNull(created);
    assertEquals("Initial", created.getDescription());

    // Update via createOrUpdate
    TestCase updated =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(testName)
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "200")
            .description("Updated")
            .createOrUpdate();

    assertEquals(created.getId(), updated.getId());
    assertEquals("Updated", updated.getDescription());
  }

  @Test
  void testFluentWithDynamicAssertion(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase testCase =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_dynamic"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .useDynamicAssertion(true)
            .execute();

    assertNotNull(testCase);
    assertTrue(testCase.getUseDynamicAssertion());
  }

  @Test
  void testFluentWithComputePassedFailedRows(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase testCase =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_compute"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .computePassedFailedRowCount(true)
            .execute();

    assertNotNull(testCase);
    assertTrue(testCase.getComputePassedFailedRowCount());
  }

  @Test
  void testFluentWithMultipleParameters(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase testCase =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_params"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "10")
            .parameter("maxValue", "100")
            .execute();

    assertNotNull(testCase);
    assertEquals(2, testCase.getParameterValues().size());
  }

  @Test
  void testFluentWithOwners(TestNamespace ns) {
    Table table = createTable(ns);
    SharedEntities shared = SharedEntities.get();

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase testCase =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_owners"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .owners(List.of(shared.USER1_REF))
            .execute();

    assertNotNull(testCase);
    assertNotNull(testCase.getOwners());
    assertEquals(1, testCase.getOwners().size());
  }

  @Test
  void testFluentHardDelete(TestNamespace ns) {
    Table table = createTable(ns);

    org.openmetadata.sdk.fluent.TestCases.setDefaultClient(SdkClients.adminClient());

    TestCase created =
        org.openmetadata.sdk.fluent.TestCases.create()
            .name(ns.prefix("fluent_hard_delete"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .execute();

    // Hard delete via fluent API
    org.openmetadata.sdk.fluent.TestCases.find(created.getId()).delete().permanently().confirm();

    // Verify hard deleted
    assertThrows(
        Exception.class,
        () -> getEntityIncludeDeleted(created.getId().toString()),
        "Hard deleted entity should not be retrievable");
  }

  // ===================================================================
  // CSV IMPORT WITH WILDCARD NAME TESTS
  // ===================================================================

  @Test
  void test_importCsvWithWildcardName_multipleTablesSucceeds(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table1 = createTable(ns);
    Table table2 = createTable(ns);

    String testName1 = ns.prefix("csvWild1");
    String testName2 = ns.prefix("csvWild2");

    String csvData =
        buildCsvWithHeaders()
            + buildCsvRow(
                testName1,
                "",
                "Import test 1",
                "tableRowCountToBeBetween",
                table1.getFullyQualifiedName(),
                "",
                "",
                "false",
                "false",
                "",
                "",
                "")
            + buildCsvRow(
                testName2,
                "",
                "Import test 2",
                "tableRowCountToBeBetween",
                table2.getFullyQualifiedName(),
                "",
                "",
                "false",
                "false",
                "",
                "",
                "");

    // Dry run with name="*" should succeed
    CsvImportResult dryRunResult = importCsvWithWildcard(client, csvData, true);
    assertEquals(ApiStatus.SUCCESS, dryRunResult.getStatus());
    assertEquals(2, dryRunResult.getNumberOfRowsProcessed());

    // Actual import with name="*" — previously failed because
    // processChangeEventForBulkImport would call getByName("*")
    CsvImportResult result = importCsvWithWildcard(client, csvData, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(2, result.getNumberOfRowsProcessed());

    // Verify test cases created on different tables
    TestCase tc1 =
        client
            .testCases()
            .getByName(
                table1.getFullyQualifiedName() + "." + testName1, "testDefinition,testSuite");
    assertNotNull(tc1);
    assertEquals("tableRowCountToBeBetween", tc1.getTestDefinition().getName());

    TestCase tc2 =
        client
            .testCases()
            .getByName(
                table2.getFullyQualifiedName() + "." + testName2, "testDefinition,testSuite");
    assertNotNull(tc2);
    assertEquals("tableRowCountToBeBetween", tc2.getTestDefinition().getName());

    // Test cases on different tables should belong to different test suites
    assertNotEquals(tc1.getTestSuite().getId(), tc2.getTestSuite().getId());
  }

  @Test
  void test_importCsvWithWildcardName_explicitTestSuiteTracked(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create a test case via API so a basic test suite is auto-created for this table
    TestCase setupTc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("setupForCsvSuite"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Get the auto-created basic test suite FQN
    TestCase fetched = client.testCases().getByName(setupTc.getFullyQualifiedName(), "testSuite");
    String basicSuiteFqn = fetched.getTestSuite().getFullyQualifiedName();

    String testName = ns.prefix("csvExplicitSuite");

    String csvData =
        buildCsvWithHeaders()
            + buildCsvRow(
                testName,
                "",
                "Explicit suite test",
                "tableRowCountToBeBetween",
                table.getFullyQualifiedName(),
                basicSuiteFqn,
                "",
                "false",
                "false",
                "",
                "",
                "");

    CsvImportResult result = importCsvWithWildcard(client, csvData, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(1, result.getNumberOfRowsProcessed());

    TestCase imported =
        client.testCases().getByName(table.getFullyQualifiedName() + "." + testName, "testSuite");
    assertNotNull(imported);
    assertEquals(basicSuiteFqn, imported.getTestSuite().getFullyQualifiedName());
  }

  @Test
  void test_importCsvWithWildcardName_invalidTestSuiteFails(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    String testName = ns.prefix("csvBadSuite");

    String csvData =
        buildCsvWithHeaders()
            + buildCsvRow(
                testName,
                "",
                "Bad suite test",
                "tableRowCountToBeBetween",
                table.getFullyQualifiedName(),
                "nonExistentSuite",
                "",
                "false",
                "false",
                "",
                "",
                "");

    CsvImportResult result = importCsvWithWildcard(client, csvData, false);
    assertNotEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(1, result.getNumberOfRowsFailed());
  }

  @Test
  void test_importCsvWithWildcardName_dryRunDoesNotCreateEntities(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    String testName = ns.prefix("csvDryOnly");

    String csvData =
        buildCsvWithHeaders()
            + buildCsvRow(
                testName,
                "",
                "Dry run test",
                "tableRowCountToBeBetween",
                table.getFullyQualifiedName(),
                "",
                "",
                "false",
                "false",
                "",
                "",
                "");

    CsvImportResult dryRunResult = importCsvWithWildcard(client, csvData, true);
    assertEquals(ApiStatus.SUCCESS, dryRunResult.getStatus());
    assertEquals(1, dryRunResult.getNumberOfRowsProcessed());

    // Entity should NOT exist after dry run
    String expectedFqn = table.getFullyQualifiedName() + "." + testName;
    assertThrows(
        Exception.class,
        () -> client.testCases().getByName(expectedFqn),
        "Test case should not exist after dry run");
  }

  private CsvImportResult importCsvWithWildcard(
      OpenMetadataClient client, String csvData, boolean dryRun) {
    RequestOptions options =
        RequestOptions.builder()
            .header("Content-Type", "text/plain; charset=UTF-8")
            .queryParam("dryRun", String.valueOf(dryRun))
            .build();
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT, "/v1/dataQuality/testCases/name/*/import", csvData, options);
    return JsonUtils.readValue(response, CsvImportResult.class);
  }

  private String buildCsvWithHeaders() {
    return "name*,displayName,description,testDefinition*,entityFQN*,testSuite,"
        + "parameterValues,computePassedFailedRowCount,useDynamicAssertion,"
        + "inspectionQuery,tags,glossaryTerms\n";
  }

  private String buildCsvRow(String... fields) {
    return String.join(",", fields) + "\n";
  }

  // ===================================================================
  // CSV IMPORT/EXPORT SUPPORT
  // ===================================================================

  protected String generateValidCsvData(TestNamespace ns, List<TestCase> entities) {
    if (entities == null || entities.isEmpty()) {
      return null;
    }

    StringBuilder csv = new StringBuilder();
    csv.append(
        "name,displayName,description,testDefinition,entityFQN,testSuite,parameterValues,computePassedFailedRowCount,useDynamicAssertion,inspectionQuery,tags,glossaryTerms\n");

    for (TestCase testCase : entities) {
      csv.append(escapeCSVValue(testCase.getName())).append(",");
      csv.append(escapeCSVValue(testCase.getDisplayName())).append(",");
      csv.append(escapeCSVValue(testCase.getDescription())).append(",");
      csv.append(
              escapeCSVValue(
                  testCase.getTestDefinition() != null
                      ? testCase.getTestDefinition().getName()
                      : ""))
          .append(",");
      csv.append(escapeCSVValue(testCase.getEntityFQN())).append(",");
      csv.append(
              escapeCSVValue(
                  testCase.getTestSuite() != null
                      ? testCase.getTestSuite().getFullyQualifiedName()
                      : ""))
          .append(",");
      csv.append(escapeCSVValue(formatParameterValuesForCsv(testCase.getParameterValues())))
          .append(",");
      csv.append(
              escapeCSVValue(
                  testCase.getComputePassedFailedRowCount() != null
                      ? testCase.getComputePassedFailedRowCount().toString()
                      : ""))
          .append(",");
      csv.append(
              escapeCSVValue(
                  testCase.getUseDynamicAssertion() != null
                      ? testCase.getUseDynamicAssertion().toString()
                      : ""))
          .append(",");
      csv.append(escapeCSVValue(testCase.getInspectionQuery())).append(",");
      csv.append(escapeCSVValue(formatTagsForCsv(testCase.getTags()))).append(",");
      csv.append(escapeCSVValue("")); // glossaryTerms - not available on TestCase
      csv.append("\n");
    }

    return csv.toString();
  }

  protected String generateInvalidCsvData(TestNamespace ns) {
    StringBuilder csv = new StringBuilder();
    csv.append(
        "name*,displayName,description,testDefinition*,entityFQN*,testSuite,parameterValues,computePassedFailedRowCount,useDynamicAssertion,inspectionQuery,tags,glossaryTerms\n");
    // Missing required name field
    csv.append(",Test Case,Description,,entity.fqn,,,,,,,\n");
    // Missing required testDefinition and entityFQN
    csv.append("invalid_test_case,,,,,,,,,,,\n");
    return csv.toString();
  }

  protected List<String> getRequiredCsvHeaders() {
    return List.of("name*", "testDefinition*", "entityFQN*");
  }

  protected List<String> getAllCsvHeaders() {
    return List.of(
        "name*",
        "displayName",
        "description",
        "testDefinition*",
        "entityFQN*",
        "testSuite",
        "parameterValues",
        "computePassedFailedRowCount",
        "useDynamicAssertion",
        "inspectionQuery",
        "tags",
        "glossaryTerms");
  }

  private String formatParameterValuesForCsv(List<TestCaseParameterValue> parameterValues) {
    if (parameterValues == null || parameterValues.isEmpty()) {
      return "";
    }

    return parameterValues.stream()
        .map(
            param ->
                "{\"name\":\""
                    + param.getName()
                    + "\",\"value\":"
                    + (param.getValue() != null ? "\"" + param.getValue() + "\"" : param.getValue())
                    + "}")
        .reduce((a, b) -> a + ";" + b)
        .orElse("");
  }

  @Test
  void test_testCaseInheritedMutuallyExclusiveTagsDoNotConflict(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a mutually exclusive classification with two tags
    Classification meClassification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.prefix("me_class"))
                    .withMutuallyExclusive(true)
                    .withDescription("Mutually exclusive classification for testing"));

    Tag tag1 =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("TagA")
                    .withClassification(meClassification.getName())
                    .withDescription("First exclusive tag"));
    Tag tag2 =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("TagB")
                    .withClassification(meClassification.getName())
                    .withDescription("Second exclusive tag"));

    TagLabel tagLabel1 =
        new TagLabel()
            .withTagFQN(tag1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);
    TagLabel tagLabel2 =
        new TagLabel()
            .withTagFQN(tag2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);

    // Create table and add TagA to it
    Table table = createTable(ns);
    Table fetchedTable = client.tables().get(table.getId().toString(), "tags");
    fetchedTable.setTags(List.of(tagLabel1));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    // Create test case with TagB (different tag from same mutually exclusive classification)
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("me_tag_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setTags(List.of(tagLabel2));

    TestCase testCase = client.testCases().create(request);
    assertNotNull(testCase);

    // Get test case with tags — inherited tags from table should be filtered
    TestCase fetched = client.testCases().get(testCase.getId().toString(), "tags");

    // The test case should have TagB (its own) but NOT TagA (inherited from table)
    // because they belong to the same mutually exclusive classification
    assertTrue(
        fetched.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(tag2.getFullyQualifiedName())),
        "Test case should have its own tag (TagB)");
    assertFalse(
        fetched.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(tag1.getFullyQualifiedName())),
        "Test case should NOT inherit conflicting mutually exclusive tag (TagA) from table");
  }

  @Test
  void test_testCaseInheritsNonConflictingTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();

    // Create table and add a PII tag to it
    Table table = createTable(ns);
    Table fetchedTable = client.tables().get(table.getId().toString(), "tags");
    fetchedTable.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    // Create test case with a different (non-conflicting) tag
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.prefix("inherit_tag_test_case"));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    request.setTags(List.of(shared.PERSONAL_DATA_TAG_LABEL));

    TestCase testCase = client.testCases().create(request);
    assertNotNull(testCase);

    // Get test case with tags — should have both its own and inherited tags
    TestCase fetched = client.testCases().get(testCase.getId().toString(), "tags");

    assertTrue(
        fetched.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.PERSONAL_DATA_TAG_LABEL.getTagFQN())),
        "Test case should have its own tag (PersonalData)");
    assertTrue(
        fetched.getTags().stream()
            .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())),
        "Test case should inherit non-conflicting tag (Sensitive) from table");
  }

  @Test
  void test_testCaseSearchIndexUpdatedWhenTableTagChanges(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();

    // 1. Create a table without tags and a test case linked to it
    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("search_tag_propagation"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // 2. Update the table to add a tag via PUT
    Table fetchedTable = client.tables().get(table.getId().toString(), "tags");
    fetchedTable.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    // 3. Verify the test case search index document is updated with the inherited tag
    String testCaseId = testCase.getId().toString();
    Awaitility.await(
            "Test case search index should contain inherited tag from table after table tag update")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse =
                  client
                      .search()
                      .query("id:" + testCaseId)
                      .index("test_case_search_index")
                      .size(1)
                      .execute();

              assertTrue(
                  searchResponse.contains(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN()),
                  "Test case search index should contain the inherited tag '"
                      + shared.PII_SENSITIVE_TAG_LABEL.getTagFQN()
                      + "' from the table, but got: "
                      + searchResponse);
            });
  }

  @Test
  void test_testCaseSearchIndexUpdatedWhenTableOwnerChanges(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    com.fasterxml.jackson.databind.ObjectMapper mapper =
        new com.fasterxml.jackson.databind.ObjectMapper();

    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("search_owner_propagation"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    Table fetchedTable = client.tables().get(table.getId().toString(), "owners");
    fetchedTable.setOwners(List.of(shared.USER1_REF));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    String testCaseId = testCase.getId().toString();
    Awaitility.await(
            "Test case search index should contain inherited owner from table after owner update")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse =
                  client
                      .search()
                      .query("id:" + testCaseId)
                      .index("test_case_search_index")
                      .size(1)
                      .execute();
              com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(searchResponse);
              com.fasterxml.jackson.databind.JsonNode hits = root.path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "Test case should be in search index");

              com.fasterxml.jackson.databind.JsonNode source = hits.get(0).path("_source");
              com.fasterxml.jackson.databind.JsonNode owners = source.path("owners");
              assertTrue(
                  owners.isArray() && !owners.isEmpty(),
                  "Owners should be propagated to test case search index");
              assertTrue(
                  java.util.stream.StreamSupport.stream(owners.spliterator(), false)
                      .anyMatch(o -> shared.USER1.getId().toString().equals(o.path("id").asText())),
                  "Owner in test case search index should match the user set on the table");
            });
  }

  @Test
  void test_testCaseSearchIndexUpdatedWhenTableDomainChanges(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    com.fasterxml.jackson.databind.ObjectMapper mapper =
        new com.fasterxml.jackson.databind.ObjectMapper();

    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("search_domain_propagation"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    Table fetchedTable = client.tables().get(table.getId().toString(), "domains");
    fetchedTable.setDomains(List.of(shared.DOMAIN.getEntityReference()));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    String testCaseId = testCase.getId().toString();
    String domainFqn = shared.DOMAIN.getFullyQualifiedName();
    Awaitility.await(
            "Test case search index should contain inherited domain from table after domain update")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse =
                  client
                      .search()
                      .query("id:" + testCaseId)
                      .index("test_case_search_index")
                      .size(1)
                      .execute();
              assertTrue(
                  searchResponse.contains(domainFqn),
                  "Test case search index should contain inherited domain '"
                      + domainFqn
                      + "' from the table, but got: "
                      + searchResponse);
            });
  }

  @Test
  @org.junit.jupiter.api.Disabled("Requires correct change event to be sent")
  void test_testCaseSearchIndexUpdatedWhenTableDataProductChanges(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    com.fasterxml.jackson.databind.ObjectMapper mapper =
        new com.fasterxml.jackson.databind.ObjectMapper();

    org.openmetadata.schema.entity.domains.DataProduct dataProduct =
        client
            .dataProducts()
            .create(
                new org.openmetadata.schema.api.domains.CreateDataProduct()
                    .withName(ns.prefix("dp_prop"))
                    .withDescription("DataProduct for propagation test")
                    .withDomains(List.of(shared.DOMAIN.getFullyQualifiedName())));

    Table table = createTable(ns);

    // Table must share the DataProduct's domain for the validation rule to pass
    Table fetchedTable = client.tables().get(table.getId().toString(), "dataProducts,domains");
    fetchedTable.setDomains(List.of(shared.DOMAIN.getEntityReference()));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    fetchedTable = client.tables().get(table.getId().toString(), "dataProducts,domains");
    fetchedTable.setDataProducts(List.of(dataProduct.getEntityReference()));
    client.tables().update(fetchedTable.getId().toString(), fetchedTable);

    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("search_dp_propagation"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    String testCaseId = testCase.getId().toString();
    String dpFqn = dataProduct.getFullyQualifiedName();
    Awaitility.await("Test case search index should contain inherited dataProduct from table")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse =
                  client
                      .search()
                      .query("id:" + testCaseId)
                      .index("test_case_search_index")
                      .size(1)
                      .execute();
              com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(searchResponse);
              com.fasterxml.jackson.databind.JsonNode hits = root.path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "Test case should be in search index");

              com.fasterxml.jackson.databind.JsonNode source = hits.get(0).path("_source");
              com.fasterxml.jackson.databind.JsonNode dataProducts = source.path("dataProducts");
              assertTrue(
                  dataProducts.isArray() && !dataProducts.isEmpty(),
                  "dataProducts should be propagated to test case search index");
              assertTrue(
                  java.util.stream.StreamSupport.stream(dataProducts.spliterator(), false)
                      .anyMatch(dp -> dpFqn.equals(dp.path("fullyQualifiedName").asText())),
                  "dataProduct FQN should match '" + dpFqn + "' in test case search index");
            });
  }

  private String formatTagsForCsv(List<org.openmetadata.schema.type.TagLabel> tags) {
    if (tags == null || tags.isEmpty()) {
      return "";
    }
    return tags.stream()
        .map(org.openmetadata.schema.type.TagLabel::getTagFQN)
        .reduce((a, b) -> a + ";" + b)
        .orElse("");
  }

  private String escapeCSVValue(String value) {
    if (value == null) {
      return "";
    }
    if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
      return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    return value;
  }

  // ===================================================================
  // COLUMN NAME FILTER TESTS (list and search/list endpoints)
  // ===================================================================

  @Test
  void test_listByColumnName_filtersColumnLevelTests(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    String idColumnLink =
        String.format("<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), "id");

    TestCaseBuilder.create(client)
        .name(ns.prefix("col_id_test"))
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeBetween")
        .parameter("minValue", "1")
        .parameter("maxValue", "1000")
        .create();

    TestCaseBuilder.create(client)
        .name(ns.prefix("col_name_test"))
        .forColumn(table, "name")
        .testDefinition("columnValuesToBeNotNull")
        .create();

    ListResponse<TestCase> idResults =
        client
            .testCases()
            .list(
                new ListParams()
                    .setLimit(100)
                    .addQueryParam("entityLink", idColumnLink)
                    .addQueryParam("columnName", "id"));

    assertNotNull(idResults);
    assertFalse(idResults.getData().isEmpty());
    for (TestCase tc : idResults.getData()) {
      assertTrue(
          tc.getEntityLink().contains("::columns::id"),
          "Expected column 'id' in entity link but got: " + tc.getEntityLink());
    }

    ListResponse<TestCase> nameResults =
        client
            .testCases()
            .list(
                new ListParams()
                    .setLimit(100)
                    .addQueryParam("entityFQN", table.getFullyQualifiedName())
                    .addQueryParam("includeAllTests", "true")
                    .addQueryParam("columnName", "name"));

    assertNotNull(nameResults);
    assertFalse(nameResults.getData().isEmpty());
    for (TestCase tc : nameResults.getData()) {
      assertTrue(
          tc.getEntityLink().contains("::columns::name"),
          "Expected column 'name' in entity link but got: " + tc.getEntityLink());
    }
  }

  @Test
  void test_listByColumnName_noResults(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("col_id_only"))
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeBetween")
        .parameter("minValue", "1")
        .parameter("maxValue", "1000")
        .create();

    ListResponse<TestCase> results =
        client
            .testCases()
            .list(
                new ListParams()
                    .setLimit(100)
                    .addQueryParam("entityFQN", table.getFullyQualifiedName())
                    .addQueryParam("includeAllTests", "true")
                    .addQueryParam("columnName", "nonexistent_column"));

    assertNotNull(results);
    assertTrue(results.getData().isEmpty(), "Should return no results for a non-matching column");
  }

  @Test
  void test_listByColumnName_doesNotReturnTableLevelTests(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("table_level"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    TestCaseBuilder.create(client)
        .name(ns.prefix("col_level"))
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeBetween")
        .parameter("minValue", "1")
        .parameter("maxValue", "1000")
        .create();

    ListResponse<TestCase> results =
        client
            .testCases()
            .list(
                new ListParams()
                    .setLimit(100)
                    .addQueryParam("entityFQN", table.getFullyQualifiedName())
                    .addQueryParam("includeAllTests", "true")
                    .addQueryParam("columnName", "id"));

    assertNotNull(results);
    assertFalse(results.getData().isEmpty());
    for (TestCase tc : results.getData()) {
      assertTrue(
          tc.getEntityLink().contains("::columns::id"),
          "Table-level test should not be returned when filtering by columnName");
    }
  }

  @Test
  void test_searchListByColumnName_filtersColumnLevelTests(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("search_col_id"))
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeBetween")
        .parameter("minValue", "1")
        .parameter("maxValue", "1000")
        .create();

    TestCaseBuilder.create(client)
        .name(ns.prefix("search_col_name"))
        .forColumn(table, "name")
        .testDefinition("columnValuesToBeNotNull")
        .create();

    Awaitility.await("column test cases of " + table.getName() + " listed by column name")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String response =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/dataQuality/testCases/search/list",
                          null,
                          RequestOptions.builder()
                              .queryParam("columnName", "id")
                              .queryParam(
                                  "entityLink",
                                  String.format(
                                      "<#E::table::%s::columns::id>",
                                      table.getFullyQualifiedName()))
                              .queryParam("limit", "100")
                              .build());

              assertNotNull(response);
              org.openmetadata.schema.utils.ResultList<TestCase> results =
                  JsonUtils.readValue(
                      response,
                      new com.fasterxml.jackson.core.type.TypeReference<
                          org.openmetadata.schema.utils.ResultList<TestCase>>() {});

              assertFalse(results.getData().isEmpty());
              for (TestCase tc : results.getData()) {
                assertTrue(
                    tc.getEntityLink().contains("::columns::id"),
                    "Expected column 'id' in entity link but got: " + tc.getEntityLink());
              }
            });
  }

  @Test
  void test_searchListByColumnName_noResults(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("search_no_match"))
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeBetween")
        .parameter("minValue", "1")
        .parameter("maxValue", "1000")
        .create();

    Awaitility.await("no test cases of " + table.getName() + " listed for an unknown column")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String response =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/dataQuality/testCases/search/list",
                          null,
                          RequestOptions.builder()
                              .queryParam("columnName", "nonexistent_column")
                              .queryParam(
                                  "entityLink",
                                  String.format("<#E::table::%s>", table.getFullyQualifiedName()))
                              .queryParam("limit", "100")
                              .build());

              assertNotNull(response);
              org.openmetadata.schema.utils.ResultList<TestCase> results =
                  JsonUtils.readValue(
                      response,
                      new com.fasterxml.jackson.core.type.TypeReference<
                          org.openmetadata.schema.utils.ResultList<TestCase>>() {});

              assertTrue(
                  results.getData().isEmpty(),
                  "Should return no results for a non-matching column");
            });
  }

  @Test
  void test_searchListByColumnName_doesNotReturnTableLevelTests(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCaseBuilder.create(client)
        .name(ns.prefix("search_tbl_lvl"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();

    TestCaseBuilder.create(client)
        .name(ns.prefix("search_col_lvl"))
        .forColumn(table, "id")
        .testDefinition("columnValuesToBeBetween")
        .parameter("minValue", "1")
        .parameter("maxValue", "1000")
        .create();

    Awaitility.await("only column test cases of " + table.getName() + " listed by column name")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              String response =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/dataQuality/testCases/search/list",
                          null,
                          RequestOptions.builder()
                              .queryParam("columnName", "id")
                              .queryParam(
                                  "entityLink",
                                  String.format(
                                      "<#E::table::%s::columns::id>",
                                      table.getFullyQualifiedName()))
                              .queryParam("limit", "100")
                              .build());

              assertNotNull(response);
              org.openmetadata.schema.utils.ResultList<TestCase> results =
                  JsonUtils.readValue(
                      response,
                      new com.fasterxml.jackson.core.type.TypeReference<
                          org.openmetadata.schema.utils.ResultList<TestCase>>() {});

              assertFalse(results.getData().isEmpty());
              for (TestCase tc : results.getData()) {
                assertTrue(
                    tc.getEntityLink().contains("::columns::id"),
                    "Table-level test should not appear when filtering by columnName");
              }
            });
  }

  // ===================================================================
  // TEST CASE STATUS FILTER TESTS (search/list endpoint)
  // ===================================================================

  @Test
  void test_searchListByMultipleTestCaseStatuses_matchesAnyOfThem(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase failedTestCase =
        createTestCaseWithStatus(client, ns, table, "status_failed", TestCaseStatus.Failed);
    TestCase abortedTestCase =
        createTestCaseWithStatus(client, ns, table, "status_aborted", TestCaseStatus.Aborted);
    TestCase successTestCase =
        createTestCaseWithStatus(client, ns, table, "status_success", TestCaseStatus.Success);

    String entityLink = String.format("<#E::table::%s>", table.getFullyQualifiedName());

    Awaitility.await("search/list returns test cases matching any of the requested statuses")
        .atMost(120, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<String> names =
                  searchListTestCaseNames(
                      client, entityLink, "testCaseStatus=Failed&testCaseStatus=Aborted");
              assertTrue(
                  names.contains(failedTestCase.getName()),
                  "Failed test case must match testCaseStatus=Failed&testCaseStatus=Aborted");
              assertTrue(
                  names.contains(abortedTestCase.getName()),
                  "Aborted test case must match testCaseStatus=Failed&testCaseStatus=Aborted");
              assertFalse(
                  names.contains(successTestCase.getName()),
                  "Success test case must not match testCaseStatus=Failed&testCaseStatus=Aborted");
            });

    List<String> commaSeparated =
        searchListTestCaseNames(client, entityLink, "testCaseStatus=Failed,Aborted");
    assertTrue(
        commaSeparated.contains(failedTestCase.getName()),
        "Failed test case must match the comma separated form of the filter");
    assertTrue(
        commaSeparated.contains(abortedTestCase.getName()),
        "Aborted test case must match the comma separated form of the filter");
    assertFalse(
        commaSeparated.contains(successTestCase.getName()),
        "Success test case must not match the comma separated form of the filter");

    List<String> lowerCase =
        searchListTestCaseNames(client, entityLink, "testCaseStatus=failed&testCaseStatus=aborted");
    assertTrue(
        lowerCase.contains(failedTestCase.getName()),
        "Statuses must be matched case insensitively");
    assertTrue(
        lowerCase.contains(abortedTestCase.getName()),
        "Statuses must be matched case insensitively");
    assertFalse(
        lowerCase.contains(successTestCase.getName()),
        "Case insensitive matching must not widen the filter");

    List<String> singleStatus =
        searchListTestCaseNames(client, entityLink, "testCaseStatus=Success");
    assertTrue(
        singleStatus.contains(successTestCase.getName()),
        "A single status must keep filtering on that status only");
    assertFalse(
        singleStatus.contains(failedTestCase.getName()),
        "A single status must keep filtering on that status only");
  }

  /**
   * The landing page's Data Quality card, scoped to "My data", lists failing tests with {@code
   * owner=<user>&testCaseStatus=Failed}. A test inherits its table's owner, so a failing test on a
   * table the user owns is listed, and one on a table they do not own is not.
   */
  @Test
  void test_searchListByOwnerAndFailedStatus_listsFailingTestsOnOwnedTables(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    Table owned = createTable(ns);
    Table fetched = client.tables().get(owned.getId().toString(), "owners");
    fetched.setOwners(List.of(shared.USER1_REF));
    client.tables().update(fetched.getId().toString(), fetched);
    Table unowned = createTable(ns);

    TestCase ownedFailure =
        createTestCaseWithStatus(client, ns, owned, "owned_failed", TestCaseStatus.Failed);
    TestCase unownedFailure =
        createTestCaseWithStatus(client, ns, unowned, "unowned_failed", TestCaseStatus.Failed);
    String mine = "owner=" + shared.USER1.getName() + "&testCaseStatus=Failed";

    String ownedLink = String.format("<#E::table::%s>", owned.getFullyQualifiedName());
    String unownedLink = String.format("<#E::table::%s>", unowned.getFullyQualifiedName());

    Awaitility.await("search/list scoped to an owner lists the failing test on their table")
        .atMost(120, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertTrue(
                  searchListTestCaseNames(client, ownedLink, mine)
                      .contains(ownedFailure.getName()));
              // Indexed: without the owner filter the other table's failure is listed.
              assertTrue(
                  searchListTestCaseNames(client, unownedLink, "testCaseStatus=Failed")
                      .contains(unownedFailure.getName()));
            });

    assertFalse(
        searchListTestCaseNames(client, unownedLink, mine).contains(unownedFailure.getName()),
        "a failing test on a table the user does not own is not theirs");
  }

  /**
   * The landing page's Data Quality card, scoped to "Followed", lists tests with {@code
   * followedBy=<user>}. A test's followers are its table's, so a follow lists the table's tests at
   * once, however long ago they were indexed, and an unfollow takes them out.
   */
  @Test
  void test_searchListByFollower_listsTestsOnFollowedTables(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    User follower = SharedEntities.get().USER1;
    Table followed = createTable(ns);
    Table unfollowed = createTable(ns);
    TestCase followedTest =
        createTestCaseWithStatus(client, ns, followed, "followed_failed", TestCaseStatus.Failed);
    TestCase unfollowedTest =
        createTestCaseWithStatus(
            client, ns, unfollowed, "unfollowed_failed", TestCaseStatus.Failed);
    String followedLink = String.format("<#E::table::%s>", followed.getFullyQualifiedName());
    String unfollowedLink = String.format("<#E::table::%s>", unfollowed.getFullyQualifiedName());
    String byFollower = "followedBy=" + follower.getName();

    Awaitility.await("both tests are indexed")
        .atMost(120, TimeUnit.SECONDS)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertTrue(
                  searchListTestCaseNames(client, followedLink, "")
                      .contains(followedTest.getName()));
              assertTrue(
                  searchListTestCaseNames(client, unfollowedLink, "")
                      .contains(unfollowedTest.getName()));
            });

    String followers = "/v1/tables/" + followed.getId() + "/followers";
    client.getHttpClient().execute(HttpMethod.PUT, followers, follower.getId(), ChangeEvent.class);
    assertTrue(
        searchListTestCaseNames(client, followedLink, byFollower).contains(followedTest.getName()),
        "a test on a table the user follows is followed");
    assertFalse(
        searchListTestCaseNames(client, unfollowedLink, byFollower)
            .contains(unfollowedTest.getName()),
        "a test on a table the user does not follow is not");

    client
        .getHttpClient()
        .execute(HttpMethod.DELETE, followers + "/" + follower.getId(), null, ChangeEvent.class);
    assertFalse(
        searchListTestCaseNames(client, followedLink, byFollower).contains(followedTest.getName()),
        "an unfollow takes the table's tests out");
  }

  @Test
  void test_searchListByUnknownTestCaseStatus_returnsBadRequest(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String entityLink = String.format("<#E::table::%s>", table.getFullyQualifiedName());

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () ->
                searchListTestCaseNames(
                    client, entityLink, "testCaseStatus=Failed&testCaseStatus=NotAStatus"));
    assertTrue(
        exception.getMessage().contains("NotAStatus"),
        "The error must name the invalid status but was: " + exception.getMessage());
  }

  /**
   * The Data Quality page's filter bar narrows the test case search list by service, tag, tier,
   * domain, test platform and test case type. The two test cases differ on every one of them, so
   * each filter must list exactly one.
   */
  @Test
  void test_searchListFiltersByServiceTagTierPlatformTypeAndDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    Table classified =
        createTable(ns, List.of(shared.PII_SENSITIVE_TAG_LABEL, tierLabel(SEARCH_FILTER_TIER)));
    Table domained = client.tables().get(classified.getId().toString(), "domains");
    domained.setDomains(List.of(shared.DOMAIN.getEntityReference()));
    client.tables().update(domained.getId().toString(), domained);
    Table plain = createTable(ns);
    TestCase tableCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("filter_table_case"))
            .forTable(classified)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    TestCase columnCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("filter_column_case"))
            .forColumn(plain, "id")
            .testDefinition(createDbtColumnDefinition(ns).getFullyQualifiedName())
            .create();

    Map<String, TestCase> onlyMatch = new LinkedHashMap<>();
    onlyMatch.put(filter("serviceName", classified.getService().getName()), tableCase);
    onlyMatch.put(filter("tags", shared.PII_SENSITIVE_TAG_LABEL.getTagFQN()), tableCase);
    onlyMatch.put(filter("tier", SEARCH_FILTER_TIER), tableCase);
    onlyMatch.put(filter("domain", shared.DOMAIN.getFullyQualifiedName()), tableCase);
    onlyMatch.put(filter("testPlatforms", TestPlatform.DBT.value()), columnCase);
    onlyMatch.put(filter("testCaseType", "column"), columnCase);
    List<String> links = List.of(tableEntityLink(classified), tableEntityLink(plain));

    Awaitility.await("each search/list filter lists only the test case that matches it")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                onlyMatch.forEach(
                    (query, match) ->
                        assertEquals(
                            List.of(match.getName()),
                            links.stream()
                                .flatMap(
                                    link -> searchListTestCaseNames(client, link, query).stream())
                                .toList(),
                            query)));
  }

  /**
   * A soft-deleted test case leaves the default search list and is listed with include=deleted;
   * a restore lists it again with the fields the edit drawer reads unchanged.
   */
  @Test
  void test_searchListIncludeDeletedReflectsSoftDeleteAndRestore(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, List.of(SharedEntities.get().PII_SENSITIVE_TAG_LABEL));
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("soft_delete_listing"))
            .displayName("Soft delete listing")
            .description("Listed again after a restore")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    String entityLink = tableEntityLink(table);
    TestCase listed = awaitListedRow(client, entityLink, Include.NON_DELETED, testCase);

    client
        .testCases()
        .delete(testCase.getId().toString(), Map.of("hardDelete", "false", "recursive", "true"));

    Awaitility.await("a soft-deleted test case moves to the include=deleted list")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertNull(listedRow(client, entityLink, null, testCase));
              assertNotNull(listedRow(client, entityLink, Include.DELETED, testCase));
            });

    client.testCases().restore(testCase.getId().toString());

    TestCase restored = awaitListedRow(client, entityLink, Include.NON_DELETED, testCase);
    assertEquals(listed.getDisplayName(), restored.getDisplayName());
    assertEquals(listed.getDescription(), restored.getDescription());
    assertEquals(listed.getParameterValues(), restored.getParameterValues());
    assertEquals(tagFqns(listed), tagFqns(restored));
    assertTrue(
        tagFqns(restored).contains(SharedEntities.get().PII_SENSITIVE_TAG_LABEL.getTagFQN()),
        "the restored test case keeps the tag it inherits from its table");
  }

  /**
   * The test suite details page searches its test cases with an upper-cased fragment from the
   * middle of a name. The match is case-insensitive and stays inside the suite.
   */
  @Test
  void test_searchListWithinSuiteMatchesUpperCasedNameSubstring(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String token = "zq" + ns.uniqueShortId();
    String name = "column" + token + "between";
    TestCase inSuite = createRowCountTestCase(client, createTable(ns), name);
    TestCase outsideSuite = createRowCountTestCase(client, createTable(ns), name);
    TestSuite suite =
        client.testSuites().create(new CreateTestSuite().withName(ns.prefix("substring_suite")));
    addTestCasesToLogicalTestSuite(client, suite.getId(), List.of(inSuite.getId()));
    String fragment = token.toUpperCase(Locale.ROOT);

    Awaitility.await("an upper-cased mid-name fragment matches inside the suite only")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertTrue(
                  searchListIds(client, fragment, null)
                      .containsAll(List.of(inSuite.getId(), outsideSuite.getId())),
                  "both same-named test cases match the fragment without a suite scope");
              assertEquals(
                  List.of(inSuite.getId()), searchListIds(client, fragment, suite.getId()));
            });
  }

  private static TagLabel tierLabel(String tierFqn) {
    return new TagLabel()
        .withTagFQN(tierFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static TestDefinition createDbtColumnDefinition(TestNamespace ns) {
    CreateTestDefinition request =
        new CreateTestDefinition()
            .withName(ns.prefix("dbt_column"))
            .withDescription("A column test run by dbt")
            .withEntityType(TestDefinitionEntityType.COLUMN)
            .withTestPlatforms(List.of(TestPlatform.DBT));
    return SdkClients.adminClient().testDefinitions().create(request);
  }

  private static String filter(String param, String value) {
    return param + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static List<String> tagFqns(TestCase testCase) {
    return listOrEmpty(testCase.getTags()).stream().map(TagLabel::getTagFQN).sorted().toList();
  }

  private TestCase awaitListedRow(
      OpenMetadataClient client, String entityLink, Include include, TestCase testCase) {
    return Awaitility.await("test case listed with include=" + include)
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .until(() -> listedRow(client, entityLink, include, testCase), Objects::nonNull);
  }

  private static TestCase listedRow(
      OpenMetadataClient client, String entityLink, Include include, TestCase testCase) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fields", "*")
            .queryParam("entityLink", entityLink)
            .queryParam("includeAllTests", "true")
            .queryParam("limit", "100");
    if (include != null) {
      options.queryParam("include", include.value());
    }
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options.build());
    return JsonUtils.readValue(response, new TypeReference<ResultList<TestCase>>() {})
        .getData()
        .stream()
        .filter(row -> testCase.getId().equals(row.getId()))
        .findFirst()
        .orElse(null);
  }

  private static TestCase createRowCountTestCase(
      OpenMetadataClient client, Table table, String name) {
    return TestCaseBuilder.create(client)
        .name(name)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private static List<UUID> searchListIds(OpenMetadataClient client, String q, UUID testSuiteId) {
    RequestOptions.Builder options =
        RequestOptions.builder().queryParam("q", q).queryParam("limit", "50");
    if (testSuiteId != null) {
      options.queryParam("testSuiteId", testSuiteId.toString());
    }
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataQuality/testCases/search/list", null, options.build());
    return JsonUtils.readValue(response, new TypeReference<ResultList<TestCase>>() {})
        .getData()
        .stream()
        .map(TestCase::getId)
        .toList();
  }

  private TestCase createTestCaseWithStatus(
      OpenMetadataClient client,
      TestNamespace ns,
      Table table,
      String name,
      TestCaseStatus status) {
    TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix(name))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(status)
                .withResult("Result for " + status.value()));
    return testCase;
  }

  private List<String> searchListTestCaseNames(
      OpenMetadataClient client, String entityLink, String statusQuery) {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/search/list?" + statusQuery,
                null,
                RequestOptions.builder()
                    .queryParam("entityLink", entityLink)
                    .queryParam("includeAllTests", "true")
                    .queryParam("limit", "100")
                    .build());
    ResultList<TestCase> results =
        JsonUtils.readValue(response, new TypeReference<ResultList<TestCase>>() {});
    return results.getData().stream().map(TestCase::getName).toList();
  }

  /**
   * Verifies that PATCH with op:replace on displayName succeeds even when the test case was created
   * without a displayName. The search index sets displayName to the entity name, so the UI sends
   * op:replace. The server must handle this gracefully (converting replace→add when the path is
   * absent in the persisted entity).
   */
  @Test
  void test_patchDisplayName_replaceOnMissingField_succeeds(TestNamespace ns) throws Exception {
    // Create a test case WITHOUT displayName
    CreateTestCase createRequest = createMinimalRequest(ns);
    TestCase created = createEntity(createRequest);
    assertNotNull(created.getId());
    // displayName should be null after creation (not set)

    // Simulate what the UI does: send a PATCH with op:replace for displayName
    String patchBody =
        "[{\"op\":\"replace\",\"path\":\"/displayName\"," + "\"value\":\"Updated Display Name\"}]";

    String baseUrl = SdkClients.getServerUrl();
    String token = SdkClients.getAdminToken();
    String url = String.format("%s/v1/dataQuality/testCases/%s", baseUrl, created.getId());

    java.net.http.HttpRequest request =
        java.net.http.HttpRequest.newBuilder()
            .uri(java.net.URI.create(url))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json-patch+json")
            .timeout(java.time.Duration.ofSeconds(30))
            .method("PATCH", java.net.http.HttpRequest.BodyPublishers.ofString(patchBody))
            .build();

    java.net.http.HttpResponse<String> response =
        java.net.http.HttpClient.newHttpClient()
            .send(request, java.net.http.HttpResponse.BodyHandlers.ofString());

    assertEquals(
        200,
        response.statusCode(),
        "PATCH replace on missing displayName should succeed (converted to add). "
            + "Response: "
            + response.body());

    // Verify the displayName was actually set
    TestCase updated = getEntity(created.getId().toString());
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  private void addTestCasesToLogicalTestSuite(
      OpenMetadataClient client, UUID testSuiteId, List<UUID> testCaseIds) {
    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", testSuiteId.toString());
    request.put("testCaseIds", testCaseIds.stream().map(UUID::toString).toList());

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases",
            request,
            RequestOptions.builder().build());
  }

  private void bulkRemoveFromLogicalTestSuite(
      OpenMetadataClient client, UUID testSuiteId, List<UUID> testCaseIds) {
    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", testSuiteId.toString());
    request.put("testCaseIds", testCaseIds.stream().map(UUID::toString).toList());

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/dataQuality/testCases/logicalTestCases/bulk/remove",
            request,
            RequestOptions.builder().build());
  }

  private JsonNode queryTestCaseSearchSource(Rest5Client searchClient, UUID testCaseId)
      throws Exception {
    return querySearchSource(searchClient, getTestCaseSearchIndexName(), testCaseId);
  }

  private JsonNode queryTestSuiteSearchSource(Rest5Client searchClient, UUID testSuiteId)
      throws Exception {
    return querySearchSource(searchClient, getTestSuiteSearchIndexName(), testSuiteId);
  }

  private JsonNode querySearchSource(Rest5Client searchClient, String indexName, UUID entityId)
      throws Exception {
    refreshSearchIndex(searchClient, indexName);

    String query =
        """
        {
          "size": 1,
          "query": {
            "bool": {
              "must": [
                { "term": { "_id": "%s" } }
              ]
            }
          }
        }
        """
            .formatted(entityId);

    Request request = new Request("POST", "/" + indexName + "/_search");
    request.setJsonEntity(query);
    Response response = searchClient.performRequest(request);

    assertEquals(200, response.getStatusCode());
    String body =
        new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
    JsonNode hits = MAPPER.readTree(body).path("hits").path("hits");
    return hits.size() == 0 ? null : hits.get(0).path("_source");
  }

  private void assertSearchDocContainsTestSuite(JsonNode source, UUID testSuiteId) {
    assertNotNull(source);
    assertTrue(
        source.path("testSuites").isArray(), "testSuites should be indexed in the search document");
    assertTrue(
        searchDocContainsTestSuite(source, testSuiteId),
        "search document testSuites should contain " + testSuiteId);
  }

  private boolean searchDocContainsTestSuite(JsonNode source, UUID testSuiteId) {
    if (source == null) {
      return false;
    }
    for (JsonNode suite : source.path("testSuites")) {
      if (testSuiteId.toString().equals(suite.path("id").asText())) {
        return true;
      }
    }
    return false;
  }

  private void assertSearchDocContainsTestCase(JsonNode source, UUID testCaseId) {
    assertNotNull(source);
    JsonNode tests = source.path("tests");
    assertTrue(tests.isArray(), "tests should be indexed in the search document");
    boolean found = false;
    for (JsonNode test : tests) {
      if (testCaseId.toString().equals(test.path("id").asText())) {
        found = true;
        break;
      }
    }
    assertTrue(found, "search document tests should contain " + testCaseId);
  }

  private String getTestCaseSearchIndexName() {
    return "openmetadata_test_case_search_index";
  }

  private String getTestSuiteSearchIndexName() {
    return "openmetadata_test_suite_search_index";
  }

  private static String tableEntityLink(Table table) {
    return String.format("<#E::table::%s>", table.getFullyQualifiedName());
  }

  private static List<UUID> idsOf(ListResponse<TestCase> response) {
    return response.getData().stream().map(TestCase::getId).toList();
  }

  private void refreshSearchIndex(Rest5Client searchClient, String indexName) throws Exception {
    Request request = new Request("POST", "/" + indexName + "/_refresh");
    searchClient.performRequest(request);
  }
}
