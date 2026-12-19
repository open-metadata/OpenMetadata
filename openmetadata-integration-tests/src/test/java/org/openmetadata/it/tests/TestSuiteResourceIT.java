package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.DataQualitySearchFixtures.RESERVED_CHARACTER_QUERIES;
import static org.openmetadata.it.util.DataQualitySearchFixtures.SEARCH_CONVERGENCE_TIMEOUT;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Response;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.TestSuitePipeline;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.DataQualityReportBatchRequest;
import org.openmetadata.schema.tests.DataQualityReportBatchResponse;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.DataQualityReportRequest;
import org.openmetadata.schema.tests.type.DataQualityReportResult;
import org.openmetadata.schema.tests.type.TestSummary;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.dqtests.TestSuiteResource;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineResource;

/**
 * Integration tests for TestSuite entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds test suite-specific tests.
 *
 * <p>Migrated from: org.openmetadata.service.resources.dqtests.TestSuiteResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class TestSuiteResourceIT extends BaseEntityIT<TestSuite, CreateTestSuite> {
  private static final String TIER = "Tier.Tier3";
  private static final String CERTIFICATION = "Certification.Gold";
  private static final String ORIGIN_ENTITY_FIELD = "originEntityFQN";
  private static final String STATUS_FIELD = "testCaseResult.testCaseStatus";

  private static final String TEST_CASE_RESULT_SUMMARY_FIELD = "testCaseResultSummary";

  // Disable tests that don't apply to TestSuite
  {
    supportsEntityStatus = false;
    supportsFollowers = false; // TestSuite doesn't support followers
    supportsDataProducts = false; // TestSuite doesn't support dataProducts
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected String getResourcePath() {
    return TestSuiteResource.COLLECTION_PATH;
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateTestSuite createMinimalRequest(TestNamespace ns) {
    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite"));
    request.setDescription("Test suite created by integration test");

    return request;
  }

  @Override
  protected CreateTestSuite createRequest(String name, TestNamespace ns) {
    CreateTestSuite request = new CreateTestSuite();
    request.setName(name);
    request.setDescription("Test suite");

    return request;
  }

  @Override
  protected TestSuite createEntity(CreateTestSuite createRequest) {
    return SdkClients.adminClient().testSuites().create(createRequest);
  }

  @Override
  protected TestSuite getEntity(String id) {
    return SdkClients.adminClient().testSuites().get(id);
  }

  @Override
  protected TestSuite getEntityByName(String fqn) {
    return SdkClients.adminClient().testSuites().getByName(fqn);
  }

  @Override
  protected TestSuite patchEntity(String id, TestSuite entity) {
    return SdkClients.adminClient().testSuites().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().testSuites().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().testSuites().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().testSuites().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "testSuite";
  }

  @Override
  protected void validateCreatedEntity(TestSuite entity, CreateTestSuite createRequest) {
    assertEquals(createRequest.getName(), entity.getName());

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain test suite name");
  }

  @Override
  protected ListResponse<TestSuite> listEntities(ListParams params) {
    return SdkClients.adminClient().testSuites().list(params);
  }

  @Override
  protected TestSuite getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().testSuites().get(id, fields);
  }

  @Override
  protected TestSuite getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().testSuites().getByName(fqn, fields);
  }

  @Override
  protected TestSuite getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().testSuites().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().testSuites().getVersionList(id);
  }

  @Override
  protected TestSuite getVersion(UUID id, Double version) {
    return SdkClients.adminClient().testSuites().getVersion(id.toString(), version);
  }

  // ===================================================================
  // TEST SUITE-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_testSuiteMinimal_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_minimal"));

    TestSuite testSuite = createEntity(request);
    assertNotNull(testSuite);
    assertNotNull(testSuite.getId());
  }

  @Test
  void put_testSuiteDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_update_desc"));
    request.setDescription("Initial description");

    TestSuite testSuite = createEntity(request);
    assertEquals("Initial description", testSuite.getDescription());

    // Update description
    testSuite.setDescription("Updated description");
    TestSuite updated = patchEntity(testSuite.getId().toString(), testSuite);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_testSuiteNameUniqueness(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create first test suite
    String name = ns.prefix("unique_testsuite");
    CreateTestSuite request1 = new CreateTestSuite();
    request1.setName(name);
    request1.setDescription("First test suite");

    TestSuite testSuite1 = createEntity(request1);
    assertNotNull(testSuite1);

    // Attempt to create duplicate
    CreateTestSuite request2 = new CreateTestSuite();
    request2.setName(name);
    request2.setDescription("Duplicate test suite");

    assertThrows(
        Exception.class, () -> createEntity(request2), "Creating duplicate test suite should fail");
  }

  @Test
  void test_testSuiteVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_version"));
    request.setDescription("Initial description");

    TestSuite testSuite = createEntity(request);
    Double initialVersion = testSuite.getVersion();

    // Update to create new version
    testSuite.setDescription("Updated description");
    TestSuite updated = patchEntity(testSuite.getId().toString(), testSuite);
    assertTrue(updated.getVersion() >= initialVersion);

    // Get version history
    EntityHistory history = getVersionHistory(testSuite.getId());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 1);
  }

  @Test
  void test_testSuiteSoftDeleteAndRestore(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_delete"));
    request.setDescription("Test suite for delete test");

    TestSuite testSuite = createEntity(request);
    assertNotNull(testSuite.getId());

    // Soft delete
    deleteEntity(testSuite.getId().toString());

    // Should be able to get with include deleted
    TestSuite deleted = getEntityIncludeDeleted(testSuite.getId().toString());
    assertNotNull(deleted);
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(testSuite.getId().toString());
    TestSuite restored = getEntity(testSuite.getId().toString());
    assertNotNull(restored);
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_restoreLogicalTestSuiteKeepsDeletedTestCasesDeleted(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = createTableForBasicTestSuite(ns, "logical_restore_table");
    final TestCase liveTest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("live_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    final TestCase deletedTest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("deleted_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    final TestSuite suite = createEntity(createMinimalRequest(ns));
    addTestCasesToLogicalTestSuite(suite.getId(), List.of(liveTest.getId(), deletedTest.getId()));

    client.testCases().delete(deletedTest.getId().toString());
    deleteEntity(suite.getId().toString());
    restoreEntity(suite.getId().toString());

    final TestSuite restoredSuite = client.testSuites().get(suite.getId().toString(), "tests");
    assertFalse(restoredSuite.getDeleted());
    assertTrue(
        client
            .testCases()
            .get(deletedTest.getId().toString(), null, Include.ALL.value())
            .getDeleted(),
        "Logical suites group tests without owning their deletion state");
    assertFalse(client.testCases().get(liveTest.getId().toString()).getDeleted());
    assertEquals(
        List.of(liveTest.getId()),
        restoredSuite.getTests().stream().map(EntityReference::getId).toList());
  }

  @Test
  void test_testSuiteHardDelete(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_hard_delete"));
    request.setDescription("Test suite for hard delete test");

    TestSuite testSuite = createEntity(request);
    assertNotNull(testSuite.getId());

    // Hard delete
    hardDeleteEntity(testSuite.getId().toString());

    // Should not be retrievable
    assertThrows(Exception.class, () -> getEntity(testSuite.getId().toString()));
    assertThrows(Exception.class, () -> getEntityIncludeDeleted(testSuite.getId().toString()));
  }

  @Test
  void test_testSuiteGetByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_by_name"));
    request.setDescription("Test suite for getByName test");

    TestSuite testSuite = createEntity(request);

    // Get by FQN
    TestSuite fetched = getEntityByName(testSuite.getFullyQualifiedName());
    assertNotNull(fetched);
    assertEquals(testSuite.getId(), fetched.getId());
    assertEquals(testSuite.getName(), fetched.getName());
  }

  @Test
  void test_testSuiteDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_display"));
    request.setDisplayName("My Display Test Suite");
    request.setDescription("Test suite with display name");

    TestSuite testSuite = createEntity(request);
    assertEquals("My Display Test Suite", testSuite.getDisplayName());

    // Update display name
    testSuite.setDisplayName("Updated Display Name");
    TestSuite updated = patchEntity(testSuite.getId().toString(), testSuite);
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  @Test
  void test_listTestSuitesPagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create multiple test suites
    for (int i = 0; i < 5; i++) {
      CreateTestSuite request = new CreateTestSuite();
      request.setName(ns.prefix("pagination_suite_" + i));
      request.setDescription("Pagination test suite " + i);
      createEntity(request);
    }

    // List with limit
    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<TestSuite> response = listEntities(params);
    assertNotNull(response);
    assertTrue(response.getData().size() <= 2);
  }

  @Test
  void test_testSuiteWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_with_owner"));
    request.setDescription("Test suite with owner");
    request.setOwners(java.util.List.of(testUser1().getEntityReference()));

    TestSuite testSuite = createEntity(request);
    assertNotNull(testSuite);

    // Verify owner
    TestSuite fetched = client.testSuites().get(testSuite.getId().toString(), "owners");
    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());
  }

  @Test
  void get_byName_honorsIncludeRelations_hidesSoftDeletedOwner(TestNamespace ns) {
    // The Test Suite detail page fetches getByName with includeRelations=owners:non-deleted so a
    // soft-deleted owner is hidden and the owner-edit diff stays aligned with the server's
    // NON_DELETED PATCH base - otherwise a positional patch throws "array item index out of range".
    // getByName previously ignored includeRelations (unlike getById); this guards that wiring.
    // See issue #30117.
    OpenMetadataClient client = SdkClients.adminClient();
    User active = UserTestFactory.createUser(ns, "aaa_active");
    User doomed = UserTestFactory.createUser(ns, "zzz_doomed");
    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_getbyname_includerel"));
    request.setOwners(List.of(active.getEntityReference(), doomed.getEntityReference()));
    String fqn = createEntity(request).getFullyQualifiedName();
    client.users().delete(doomed.getId().toString());

    // include=all with no includeRelations still surfaces the soft-deleted owner...
    assertTrue(
        ownerIdsByName(fqn, "").contains(doomed.getId()),
        "include=all should surface the soft-deleted owner");

    // ...but getByName must honor includeRelations=owners:non-deleted and filter it out.
    List<UUID> filtered = ownerIdsByName(fqn, "&includeRelations=owners:non-deleted");
    assertFalse(
        filtered.contains(doomed.getId()),
        "getByName must hide the soft-deleted owner when includeRelations=owners:non-deleted");
    assertTrue(filtered.contains(active.getId()), "the active owner must remain");
  }

  /**
   * Regression: Lucene reserved characters in {@code q} produced a query_shard_exception. The
   * display name deliberately carries reserved characters so the test proves the term still
   * <em>matches</em>, not merely that the request stopped throwing.
   */
  @Test
  void test_searchListWithLuceneReservedCharactersInQuery(TestNamespace ns) {
    // A single lowercase alphanumeric token plus reserved characters. Because the reserved
    // characters are the only thing separating the token from "v2", a parser that dropped them
    // instead of matching them literally would search for `<token>v2` and stop matching this
    // entity.
    String reservedDisplayName = "dq" + ns.uniqueShortId() + "(v2)";
    String reservedSuite = ns.prefix("reserved_hit");

    createTestSuiteWithDisplayName(reservedSuite, reservedDisplayName);

    QueuedSearchWrites.await();
    Awaitility.await("search matches a display name containing reserved characters")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () ->
                assertTrue(
                    searchTestSuiteNames(reservedDisplayName).contains(reservedSuite),
                    "A reserved-character term must still match, not just avoid a 500"));

    for (String reservedQuery : RESERVED_CHARACTER_QUERIES) {
      assertDoesNotThrow(
          () -> searchTestSuiteNames(reservedQuery),
          "search/list must not fail for the query " + reservedQuery);
    }
  }

  private void createTestSuiteWithDisplayName(String name, String displayName) {
    CreateTestSuite request = new CreateTestSuite();
    request.setName(name);
    request.setDisplayName(displayName);
    request.setDescription("Test suite for Lucene reserved character search");
    createEntity(request);
  }

  private List<String> searchTestSuiteNames(String query) {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testSuites/search/list",
                null,
                RequestOptions.builder().queryParam("q", query).queryParam("limit", "50").build());
    List<String> names = new ArrayList<>();
    for (JsonNode suite : JsonUtils.readTree(response).path("data")) {
      names.add(suite.path("name").asText());
    }
    return names;
  }

  private List<UUID> ownerIdsByName(String fqn, String extraQuery) {
    String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testSuites/name/"
                    + fqn
                    + "?fields=owners&include=all"
                    + extraQuery,
                null);
    List<UUID> ids = new ArrayList<>();
    for (JsonNode owner : JsonUtils.readTree(body).path("owners")) {
      ids.add(UUID.fromString(owner.path("id").asText()));
    }
    return ids;
  }

  @Test
  void test_testSuiteFQNFormat(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    String suiteName = ns.prefix("testsuite_fqn");
    request.setName(suiteName);
    request.setDescription("Test suite for FQN format test");

    TestSuite testSuite = createEntity(request);

    // Logical test suite FQN is just the name
    assertEquals(suiteName, testSuite.getFullyQualifiedName());
  }

  @Test
  void test_updateTestSuiteDescription(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTestSuite request = new CreateTestSuite();
    request.setName(ns.prefix("testsuite_patch_desc"));
    request.setDescription("Original description");

    TestSuite testSuite = createEntity(request);
    assertEquals("Original description", testSuite.getDescription());

    // Patch description
    testSuite.setDescription("Patched description");
    TestSuite patched = patchEntity(testSuite.getId().toString(), testSuite);
    assertEquals("Patched description", patched.getDescription());
  }

  // ===================================================================
  // BASIC TEST SUITE TESTS (Executable Test Suites linked to tables)
  // ===================================================================

  @Test
  void test_createBasicTestSuiteForTable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table
    Table table = createTableForBasicTestSuite(ns, "table_basic_suite");

    // Create a basic (executable) test suite for the table
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(table.getFullyQualifiedName());
    createTestSuite.setBasicEntityReference(table.getFullyQualifiedName());
    createTestSuite.setDescription("Basic test suite for table");

    TestSuite testSuite = createBasicTestSuite(createTestSuite);
    assertNotNull(testSuite);
    assertNotNull(testSuite.getId());
    assertTrue(testSuite.getBasic());
    // Test suite FQN is table FQN + ".testSuite"
    assertTrue(
        testSuite.getFullyQualifiedName().startsWith(table.getFullyQualifiedName()),
        "Test suite FQN should start with table FQN");

    // Verify we can get it back
    TestSuite fetched = getEntity(testSuite.getId().toString());
    assertEquals(testSuite.getId(), fetched.getId());
    assertTrue(fetched.getBasic());
  }

  @Test
  void test_createBasicTestSuiteWithoutRef_400(TestNamespace ns) {
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(ns.prefix("invalid_basic_suite"));
    createTestSuite.setDescription("Basic test suite without entity reference");

    // Should fail because basicEntityReference is required for basic test suites
    assertThrows(
        Exception.class,
        () -> createBasicTestSuite(createTestSuite),
        "Creating basic test suite without entity reference should fail");
  }

  @Test
  void test_createBasicTestSuiteForNonExistentTable_404(TestNamespace ns) {
    CreateTestSuite createTestSuite = new CreateTestSuite();
    String nonExistentTableFqn = ns.prefix("non_existent_table");
    createTestSuite.setName(nonExistentTableFqn);
    createTestSuite.setBasicEntityReference(nonExistentTableFqn);
    createTestSuite.setDescription("Basic test suite for non-existent table");

    // Should fail because the table doesn't exist
    assertThrows(
        Exception.class,
        () -> createBasicTestSuite(createTestSuite),
        "Creating basic test suite for non-existent table should fail");
  }

  @Test
  void test_inheritOwnerFromTable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table with an owner
    Table table = createTableForBasicTestSuite(ns, "table_with_owner");
    table.setOwners(List.of(testUser1Ref()));
    Table updatedTable = client.tables().update(table.getId().toString(), table);

    // Create a basic test suite for the table
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(updatedTable.getFullyQualifiedName());
    createTestSuite.setBasicEntityReference(updatedTable.getFullyQualifiedName());

    TestSuite testSuite = createBasicTestSuite(createTestSuite);

    // Get test suite with owners field
    TestSuite fetchedSuite = client.testSuites().get(testSuite.getId().toString(), "owners");

    // Verify the test suite inherited the owner from the table
    assertNotNull(fetchedSuite.getOwners());
    assertFalse(fetchedSuite.getOwners().isEmpty());
    assertEquals(testUser1().getId(), fetchedSuite.getOwners().get(0).getId());
  }

  @Test
  void list_basicSuiteInheritsTableOwner(TestNamespace ns) {
    TestSuite testSuite = createBasicTestSuiteForOwnedTable(ns, "list_owner_table");

    assertInheritedTableOwner(findInBasicSuiteList(testSuite));
  }

  @Test
  void searchList_basicSuiteInheritsTableOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    TestSuite testSuite = createBasicTestSuiteForOwnedTable(ns, "search_list_owner_table");
    QueuedSearchWrites.await();

    Awaitility.await("search list returns the basic suite with its table's owner")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> assertInheritedTableOwner(searchBasicTestSuiteWithOwners(client, testSuite)));
  }

  @Test
  void test_inheritDomainFromTable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table with a domain
    Table table = createTableForBasicTestSuite(ns, "table_with_domain");
    table.setDomains(List.of(testDomain().getEntityReference()));
    Table updatedTable = client.tables().update(table.getId().toString(), table);

    // Create a basic test suite for the table
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(updatedTable.getFullyQualifiedName());
    createTestSuite.setBasicEntityReference(updatedTable.getFullyQualifiedName());

    TestSuite testSuite = createBasicTestSuite(createTestSuite);

    // Get test suite with domain field
    TestSuite fetchedSuite = client.testSuites().get(testSuite.getId().toString(), "domains");

    // Verify the test suite inherited the domain from the table
    assertNotNull(fetchedSuite.getDomains());
    assertFalse(fetchedSuite.getDomains().isEmpty());
    assertEquals(testDomain().getId(), fetchedSuite.getDomains().get(0).getId());
  }

  @Test
  void test_getBasicTestSuiteFromTable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table
    Table table = createTableForBasicTestSuite(ns, "table_get_suite");

    // Create a basic test suite for the table
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(table.getFullyQualifiedName());
    createTestSuite.setBasicEntityReference(table.getFullyQualifiedName());

    TestSuite testSuite = createBasicTestSuite(createTestSuite);

    // Get the table with testSuite field
    Table fetchedTable = client.tables().get(table.getId().toString(), "testSuite");

    // Verify the table has a reference to the test suite
    assertNotNull(fetchedTable.getTestSuite());
    assertEquals(testSuite.getId(), fetchedTable.getTestSuite().getId());
  }

  @Test
  void test_basicTestSuiteDeletedOnTableDeletion(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table
    Table table = createTableForBasicTestSuite(ns, "table_delete_suite");

    // Create a basic test suite for the table
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(table.getFullyQualifiedName());
    createTestSuite.setBasicEntityReference(table.getFullyQualifiedName());

    TestSuite testSuite = createBasicTestSuite(createTestSuite);

    // Soft delete the table (recursive=true to delete children)
    Map<String, String> softDeleteParams = new HashMap<>();
    softDeleteParams.put("recursive", "true");
    client.tables().delete(table.getId().toString(), softDeleteParams);

    // Verify the test suite is also soft deleted
    TestSuite deletedSuite = getEntityIncludeDeleted(testSuite.getId().toString());
    assertTrue(deletedSuite.getDeleted());

    // Hard delete the table
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(table.getId().toString(), params);

    // Verify the test suite is hard deleted too
    assertThrows(Exception.class, () -> getEntity(testSuite.getId().toString()));
  }

  @Test
  void test_deleteBasicTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table
    Table table = createTableForBasicTestSuite(ns, "table_basic_delete");

    // Create a basic test suite for the table
    CreateTestSuite createTestSuite = new CreateTestSuite();
    createTestSuite.setName(table.getFullyQualifiedName());
    createTestSuite.setBasicEntityReference(table.getFullyQualifiedName());

    TestSuite testSuite = createBasicTestSuite(createTestSuite);

    final TestCase testCase =
        TestCaseBuilder.create(client)
            .name(ns.prefix("basic_restore_test"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Delete the basic test suite
    deleteBasicTestSuite(testSuite.getId());

    // Verify it's soft deleted
    TestSuite deletedSuite = getEntityIncludeDeleted(testSuite.getId().toString());
    assertTrue(deletedSuite.getDeleted());
    assertTrue(
        client
            .testCases()
            .get(testCase.getId().toString(), null, Include.ALL.value())
            .getDeleted());

    // Restore it
    restoreEntity(testSuite.getId().toString());
    TestSuite restoredSuite = getEntity(testSuite.getId().toString());
    assertFalse(restoredSuite.getDeleted());
    assertFalse(client.testCases().get(testCase.getId().toString()).getDeleted());

    // Hard delete
    hardDeleteBasicTestSuite(testSuite.getId());
    assertThrows(Exception.class, () -> getEntity(testSuite.getId().toString()));
  }

  // ===================================================================
  // LOGICAL TEST SUITE TESTS (Test suites with manual test case associations)
  // ===================================================================

  @Test
  void test_createLogicalTestSuiteAndAddTestCases(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table for test cases
    Table table = createTableForBasicTestSuite(ns, "table_logical");

    // Create basic test suite for the table
    CreateTestSuite basicSuiteReq = new CreateTestSuite();
    basicSuiteReq.setName(table.getFullyQualifiedName());
    basicSuiteReq.setBasicEntityReference(table.getFullyQualifiedName());
    TestSuite basicTestSuite = createBasicTestSuite(basicSuiteReq);

    // Create test cases for the table
    List<UUID> testCaseIds = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      CreateTestCase testCaseReq =
          TestCaseBuilder.create(client)
              .name(ns.prefix("test_case_logical_" + i))
              .description("Test case " + i)
              .forTable(table)
              .testDefinition("tableRowCountToEqual")
              .parameter("value", "100")
              .build();
      TestCase testCase = client.testCases().create(testCaseReq);
      testCaseIds.add(testCase.getId());
    }

    // Create a logical test suite
    CreateTestSuite logicalSuiteReq = new CreateTestSuite();
    logicalSuiteReq.setName(ns.prefix("logical_suite"));
    logicalSuiteReq.setDescription("Logical test suite");
    TestSuite logicalSuite = createEntity(logicalSuiteReq);
    assertFalse(logicalSuite.getBasic());

    // Add test cases to logical test suite
    addTestCasesToLogicalTestSuite(logicalSuite.getId(), testCaseIds);

    // Verify test cases are associated
    TestSuite fetchedLogical = client.testSuites().get(logicalSuite.getId().toString(), "tests");
    assertNotNull(fetchedLogical.getTests());
    assertEquals(3, fetchedLogical.getTests().size());

    // Verify the test case IDs match
    List<UUID> fetchedTestCaseIds =
        fetchedLogical.getTests().stream().map(EntityReference::getId).collect(Collectors.toList());
    assertTrue(fetchedTestCaseIds.containsAll(testCaseIds));
  }

  @Test
  void test_summaryTotalIncludesUnexecutedAndExcludesDeletedTests(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTableForBasicTestSuite(ns, "table_partial_results");
    List<TestCase> testCases = createTestCases(client, ns, table, 3);

    TestSuite logicalSuite =
        createEntity(
            new CreateTestSuite()
                .withName(ns.prefix("logical_suite_partial_results"))
                .withDescription("Logical suite with partially executed tests"));
    addTestCasesToLogicalTestSuite(
        logicalSuite.getId(), testCases.stream().map(TestCase::getId).toList());
    recordTestCaseResults(client, testCases, 1, 0);

    TestSuite fetched = client.testSuites().get(logicalSuite.getId().toString(), "summary");
    assertSummaryCounts(fetched, 3, 1);

    QueuedSearchWrites.await();
    Awaitility.await("search list summary includes unexecuted tests")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertSummaryCounts(searchTestSuite(client, logicalSuite), 3, 1));

    client.testCases().delete(testCases.get(2).getId().toString());

    TestSuite afterDelete = client.testSuites().get(logicalSuite.getId().toString(), "summary");
    assertSummaryCounts(afterDelete, 2, 1);

    QueuedSearchWrites.await();
    Awaitility.await("search list summary excludes soft-deleted tests")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertSummaryCounts(searchTestSuite(client, logicalSuite), 2, 1));

    TestSuite emptySuite =
        createEntity(
            new CreateTestSuite()
                .withName(ns.prefix("logical_suite_without_tests"))
                .withDescription("Empty logical suite"));
    QueuedSearchWrites.await();
    Awaitility.await("search list returns a zero summary for an empty suite")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertSummaryCounts(searchTestSuite(client, emptySuite), 0, 0));
  }

  @Test
  void softDeletedFailedTestIsExcludedFromSuiteDetailAndSearchList(TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final SoftDeletedResultFixture fixture = createSoftDeletedResultFixture(client, ns);
    final TestSuite before = client.testSuites().get(fixture.suite().getId().toString(), "summary");
    assertEquals(1, before.getSummary().getFailed());
    assertLatestResultTimestamp(fixture.suite(), fixture.failedAt());

    client.testCases().delete(fixture.failedCase().getId().toString(), Map.of("recursive", "true"));

    assertLatestResultTimestamp(fixture.suite(), fixture.passedAt());
    assertOnlyActiveSuccessfulResults(
        client.testSuites().get(fixture.suite().getId().toString(), "summary"));
    Awaitility.await("deleted failing case is absent from suite list summary")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> assertOnlyActiveSuccessfulResults(searchTestSuite(client, fixture.suite())));
  }

  private SoftDeletedResultFixture createSoftDeletedResultFixture(
      OpenMetadataClient client, TestNamespace ns) throws Exception {
    final Table table = createTableForBasicTestSuite(ns, "soft_deleted_failure");
    final List<TestCase> testCases = createTestCases(client, ns, table, 2);
    final TestSuite suite =
        createEntity(
            new CreateTestSuite()
                .withName(ns.prefix("suite_soft_deleted_failure"))
                .withDescription("Soft-delete result isolation regression"));
    addTestCasesToLogicalTestSuite(suite.getId(), testCases.stream().map(TestCase::getId).toList());
    final long failedAt = System.currentTimeMillis();
    final long passedAt = failedAt - 1000;
    final String passedCase = testCases.get(0).getFullyQualifiedName();
    client.testCaseResults().forTestCase(passedCase).timestamp(passedAt).passed().create();
    client
        .testCaseResults()
        .forTestCase(testCases.get(1).getFullyQualifiedName())
        .timestamp(failedAt)
        .failed()
        .create();
    return new SoftDeletedResultFixture(suite, testCases.get(1), passedCase, passedAt, failedAt);
  }

  private static void assertOnlyActiveSuccessfulResults(final TestSuite suite) {
    assertEquals(0, suite.getSummary().getFailed());
    assertEquals(1, suite.getSummary().getSuccess());
    assertEquals(1, suite.getSummary().getTotal());
    assertEquals(1, suite.getTestCaseResultSummary().size());
  }

  private static void assertLatestResultTimestamp(final TestSuite suite, final long expected) {
    final var rows =
        Entity.getCollectionDAO()
            .testCaseResultTimeSeriesDao()
            .getMaxTimestampForTestSuites(List.of(suite.getId().toString()));
    assertEquals(1, rows.size());
    assertEquals(expected, rows.getFirst().maxTimestamp());
  }

  @Test
  void suiteCompletionEmitsOnlyTheSurvivingResult(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final SoftDeletedResultFixture fixture = createSoftDeletedResultFixture(client, ns);
    client.testCases().delete(fixture.failedCase().getId().toString(), Map.of("recursive", "true"));
    final IngestionPipeline pipeline = createTestSuitePipeline(client, ns, fixture.suite());
    final long offset = Entity.getCollectionDAO().changeEventDAO().getLatestOffset();
    putPipelineStatus(client, pipeline, PipelineStatusType.SUCCESS);

    Awaitility.await("completion event includes only the live success")
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertCompletionResults(fixture, offset));
  }

  private static void assertCompletionResults(
      final SoftDeletedResultFixture fixture, final long offset) {
    final var events =
        Entity.getChangeEventRepository()
            .list(
                0,
                Long.MAX_VALUE,
                List.of(),
                List.of(Entity.TEST_SUITE),
                List.of(),
                List.of(),
                offset,
                1000);
    final JsonNode results =
        events.getData().stream()
            .filter(event -> fixture.suite().getId().equals(event.getEntityId()))
            .filter(event -> event.getChangeDescription() != null)
            .flatMap(event -> event.getChangeDescription().getFieldsUpdated().stream())
            .filter(field -> TEST_CASE_RESULT_SUMMARY_FIELD.equals(field.getName()))
            .map(field -> JsonUtils.valueToTree(field.getNewValue()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No suite completion event"));
    assertEquals(1, results.size());
    assertEquals(fixture.passedCase(), results.get(0).path("testCaseName").asText());
    assertEquals("Success", results.get(0).path("status").asText());
  }

  private record SoftDeletedResultFixture(
      TestSuite suite, TestCase failedCase, String passedCase, long passedAt, long failedAt) {}

  @Test
  void test_addTestCasesToBasicTestSuite_400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table and basic test suite
    Table table = createTableForBasicTestSuite(ns, "table_basic_error");
    CreateTestSuite basicSuiteReq = new CreateTestSuite();
    basicSuiteReq.setName(table.getFullyQualifiedName());
    basicSuiteReq.setBasicEntityReference(table.getFullyQualifiedName());
    TestSuite basicTestSuite = createBasicTestSuite(basicSuiteReq);

    // Create a test case
    CreateTestCase testCaseReq =
        TestCaseBuilder.create(client)
            .name(ns.prefix("test_case_basic_error"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .build();
    TestCase testCase = client.testCases().create(testCaseReq);

    // Try to add test case to basic test suite via logical endpoint - should fail
    assertThrows(
        Exception.class,
        () -> addTestCasesToLogicalTestSuite(basicTestSuite.getId(), List.of(testCase.getId())),
        "Adding test cases to basic test suite via logical endpoint should fail");
  }

  @Test
  void test_deleteLogicalTestSuiteKeepsTestCases(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a table and test cases
    Table table = createTableForBasicTestSuite(ns, "table_logical_delete");

    CreateTestSuite basicSuiteReq = new CreateTestSuite();
    basicSuiteReq.setName(table.getFullyQualifiedName());
    basicSuiteReq.setBasicEntityReference(table.getFullyQualifiedName());
    TestSuite basicTestSuite = createBasicTestSuite(basicSuiteReq);

    List<UUID> testCaseIds = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      CreateTestCase testCaseReq =
          TestCaseBuilder.create(client)
              .name(ns.prefix("test_case_delete_" + i))
              .forTable(table)
              .testDefinition("tableRowCountToEqual")
              .parameter("value", "100")
              .build();
      TestCase testCase = client.testCases().create(testCaseReq);
      testCaseIds.add(testCase.getId());
    }

    // Create a logical test suite
    CreateTestSuite logicalSuiteReq = new CreateTestSuite();
    logicalSuiteReq.setName(ns.prefix("logical_suite_delete"));
    TestSuite logicalSuite = createEntity(logicalSuiteReq);

    // Add test cases to logical suite
    addTestCasesToLogicalTestSuite(logicalSuite.getId(), testCaseIds);

    // Delete the logical test suite
    deleteEntity(logicalSuite.getId().toString());
    hardDeleteEntity(logicalSuite.getId().toString());

    // Verify test cases still exist in the basic test suite
    TestSuite basicSuite = client.testSuites().get(basicTestSuite.getId().toString(), "tests");
    assertNotNull(basicSuite.getTests());
    assertEquals(3, basicSuite.getTests().size());

    // Verify test cases are still accessible
    for (UUID testCaseId : testCaseIds) {
      TestCase testCase = client.testCases().get(testCaseId.toString());
      assertNotNull(testCase);
      assertFalse(testCase.getDeleted());
    }
  }

  @Test
  void test_deleteLogicalTestSuiteWithPipeline(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a logical test suite
    CreateTestSuite logicalSuiteReq = new CreateTestSuite();
    logicalSuiteReq.setName(ns.prefix("logical_suite_pipeline"));
    logicalSuiteReq.setDescription("Logical test suite with pipeline");
    TestSuite logicalSuite = createEntity(logicalSuiteReq);

    // Create an ingestion pipeline for the test suite
    CreateIngestionPipeline pipelineReq = new CreateIngestionPipeline();
    pipelineReq.setName(ns.prefix("test_suite_pipeline"));
    pipelineReq.setService(logicalSuite.getEntityReference());
    pipelineReq.setPipelineType(PipelineType.TEST_SUITE);

    TestSuitePipeline testSuitePipeline = new TestSuitePipeline();
    SourceConfig sourceConfig = new SourceConfig().withConfig(testSuitePipeline);
    pipelineReq.setSourceConfig(sourceConfig);
    pipelineReq.setAirflowConfig(new AirflowConfig().withStartDate(new java.util.Date()));

    IngestionPipeline pipeline = client.ingestionPipelines().create(pipelineReq);
    assertNotNull(pipeline);

    // Delete the test suite
    hardDeleteEntity(logicalSuite.getId().toString());

    // Verify the pipeline is also deleted
    assertThrows(
        Exception.class, () -> client.ingestionPipelines().get(pipeline.getId().toString()));
  }

  // ===================================================================
  // PIPELINE COMPLETION AND SEARCH INDEX TESTS
  // ===================================================================

  @Test
  void test_pipelineCompletionUpdatesSearchIndex(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Table table = createTableForBasicTestSuite(ns, "pipeline_es");
    TestSuite testSuite = createBasicTestSuiteForTable(table);
    List<TestCase> testCases = createTestCases(client, ns, table, 4);
    recordTestCaseResults(client, testCases, 2, 2);

    Double versionBefore = getEntity(testSuite.getId().toString()).getVersion();

    IngestionPipeline pipeline = createTestSuitePipeline(client, ns, testSuite);
    putPipelineStatus(client, pipeline, PipelineStatusType.SUCCESS);

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      QueuedSearchWrites.await();
      Awaitility.await("pipeline completion updates test suite and search index")
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                TestSuite updated = getEntityWithFields(testSuite.getId().toString(), "summary");

                assertTrue(updated.getVersion() > versionBefore);

                TestSummary summary = updated.getSummary();
                assertNotNull(summary);
                assertAll(
                    () -> assertEquals(4, summary.getTotal()),
                    () -> assertEquals(2, summary.getSuccess()),
                    () -> assertEquals(2, summary.getFailed()));

                assertEquals(4, updated.getTestCaseResultSummary().size());

                String esBody = queryTestSuiteSearchIndex(searchClient, testSuite.getId());
                assertTrue(esBody.contains(testSuite.getId().toString()));
                assertTrue(esBody.contains("lastResultTimestamp"));
              });
    }
  }

  /**
   * An update to a logical suite whose search doc is missing (e.g. dropped by an earlier reindex)
   * creates the doc from the update's upsert. That upsert used to serialize every field as {@code
   * {}}, and the relationship-preserving script kept {@code tests: {}}, so search/list failed with
   * a 400 deserializing {@code TestSuite["tests"]} (#33492).
   */
  @Test
  void test_updateLogicalSuiteWithMissingSearchDocKeepsTestsList(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTableForBasicTestSuite(ns, "missing_doc");
    UUID testCaseId = createTestCases(client, ns, table, 1).getFirst().getId();
    TestSuite logicalSuite =
        createEntity(new CreateTestSuite().withName(ns.prefix("logical_missing_doc")));
    addTestCasesToLogicalTestSuite(logicalSuite.getId(), List.of(testCaseId));

    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await("logical suite indexed with its test case")
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () ->
                  assertTrue(
                      queryTestSuiteSearchIndex(searchClient, logicalSuite.getId())
                          .contains(testCaseId.toString())));
      deleteTestSuiteSearchDoc(searchClient, logicalSuite.getId());

      TestSuite toPatch = getEntity(logicalSuite.getId().toString());
      toPatch.setDescription("edited while its search doc is missing");
      patchEntity(logicalSuite.getId().toString(), toPatch);

      Awaitility.await("search doc recreated with tests as a list")
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                JsonNode tests =
                    testSuiteSearchSource(searchClient, logicalSuite.getId()).path("tests");
                assertTrue(tests.isArray(), "tests must be indexed as a list, was: " + tests);
                assertEquals(testCaseId.toString(), tests.path(0).path("id").asText());
              });
    }
    assertTrue(searchTestSuiteNames(logicalSuite.getName()).contains(logicalSuite.getName()));
  }

  // ===================================================================
  // TEST SUITE FILTERING AND LISTING TESTS
  // ===================================================================

  @Test
  void test_listTestSuitesByType(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a logical test suite
    CreateTestSuite logicalReq = new CreateTestSuite();
    logicalReq.setName(ns.prefix("logical_filter"));
    TestSuite logicalSuite = createEntity(logicalReq);

    // Create a basic test suite
    Table table = createTableForBasicTestSuite(ns, "table_filter");
    CreateTestSuite basicReq = new CreateTestSuite();
    basicReq.setName(table.getFullyQualifiedName());
    basicReq.setBasicEntityReference(table.getFullyQualifiedName());
    TestSuite basicSuite = createBasicTestSuite(basicReq);

    // List all test suites
    ListParams allParams = new ListParams();
    allParams.setLimit(100);
    ListResponse<TestSuite> allSuites = listEntities(allParams);
    assertTrue(allSuites.getData().size() >= 2);

    // List only basic test suites
    Map<String, String> basicParams = new HashMap<>();
    basicParams.put("testSuiteType", "basic");
    basicParams.put("limit", "100");
    ListResponse<TestSuite> basicSuites = listTestSuites(basicParams);
    assertTrue(basicSuites.getData().stream().allMatch(TestSuite::getBasic));

    // List only logical test suites
    Map<String, String> logicalParams = new HashMap<>();
    logicalParams.put("testSuiteType", "logical");
    logicalParams.put("limit", "100");
    ListResponse<TestSuite> logicalSuites = listTestSuites(logicalParams);
    assertTrue(logicalSuites.getData().stream().noneMatch(TestSuite::getBasic));
  }

  @Test
  void test_listTestSuitesIncludeEmpty(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a test suite with test cases (non-empty)
    Table table1 = createTableForBasicTestSuite(ns, "table_non_empty");
    CreateTestSuite nonEmptySuiteReq = new CreateTestSuite();
    nonEmptySuiteReq.setName(table1.getFullyQualifiedName());
    nonEmptySuiteReq.setBasicEntityReference(table1.getFullyQualifiedName());
    TestSuite nonEmptySuite = createBasicTestSuite(nonEmptySuiteReq);

    // Add a test case
    CreateTestCase testCaseReq =
        TestCaseBuilder.create(client)
            .name(ns.prefix("test_case_non_empty"))
            .forTable(table1)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .build();
    client.testCases().create(testCaseReq);

    // Create an empty test suite
    Table table2 = createTableForBasicTestSuite(ns, "table_empty");
    CreateTestSuite emptySuiteReq = new CreateTestSuite();
    emptySuiteReq.setName(table2.getFullyQualifiedName());
    emptySuiteReq.setBasicEntityReference(table2.getFullyQualifiedName());
    TestSuite emptySuite = createBasicTestSuite(emptySuiteReq);

    // List all test suites (including empty)
    Map<String, String> allParams = new HashMap<>();
    allParams.put("limit", "1000000");
    ListResponse<TestSuite> allSuites = listTestSuites(allParams);
    List<UUID> allSuiteIds = allSuites.getData().stream().map(TestSuite::getId).toList();
    assertTrue(allSuiteIds.contains(nonEmptySuite.getId()));
    assertTrue(allSuiteIds.contains(emptySuite.getId()));

    // List non-empty test suites only and verify the two suites created in this test.
    // Avoid asserting global list contents since other tests mutate suites concurrently in CI.
    Map<String, String> nonEmptyParams = new HashMap<>();
    nonEmptyParams.put("includeEmptyTestSuites", "false");
    nonEmptyParams.put("limit", "1000000");
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              ListResponse<TestSuite> nonEmptySuites = listTestSuites(nonEmptyParams);
              List<UUID> nonEmptySuiteIds =
                  nonEmptySuites.getData().stream().map(TestSuite::getId).toList();
              assertTrue(nonEmptySuiteIds.contains(nonEmptySuite.getId()));
              assertFalse(nonEmptySuiteIds.contains(emptySuite.getId()));
            });
  }

  // ===================================================================
  // DATA QUALITY REPORT BATCH TESTS
  // ===================================================================

  @Test
  void test_dataQualityReportCountsWideTableAndUnexecutedTests(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    List<Column> columns =
        IntStream.range(0, 12)
            .mapToObj(i -> new Column().withName("col_" + i).withDataType(ColumnDataType.INT))
            .toList();
    Table table = createTableForBasicTestSuite(ns, "dq_summary_wide", columns);
    TestSuite suite = createBasicTestSuiteForTable(table);

    List<TestCase> executedTests = new ArrayList<>();
    for (Column column : columns) {
      CreateTestCase request =
          new CreateTestCase()
              .withName(ns.prefix("dq_summary_" + column.getName()))
              .withEntityLink(
                  "<#E::table::%s::columns::%s>"
                      .formatted(table.getFullyQualifiedName(), column.getName()))
              .withTestDefinition("columnValuesToBeNotNull");
      executedTests.add(client.testCases().create(request));
    }
    TestCaseBuilder.create(client)
        .name(ns.prefix("dq_summary_unexecuted"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
    recordTestCaseResults(client, executedTests, 8, 4);

    // Match fetchTestCaseResultByTestSuiteId in dataQualityDashboardAPI.ts.
    String query =
        """
        {"query":{"bool":{"must":[
          {"bool":{"should":[
            {"nested":{"path":"testSuites","query":{"term":{"testSuites.id":"%s"}}}},
            {"term":{"testSuite.id":"%s"}}
          ]}},
          {"term":{"deleted":false}}
        ]}}}
        """
            .formatted(suite.getId(), suite.getId());
    String aggregationQuery =
        "bucketName=entityLinks:aggType=terms:field=entityFQN&size=10000,"
            + "bucketName=status_counts:aggType=terms:field=testCaseResult.testCaseStatus&missing=notrun";

    Awaitility.await("wide table summary includes all executed and unexecuted tests")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              DataQualityReport report = getDataQualityReport(query, "testCase", aggregationQuery);
              JsonNode rows = JsonUtils.valueToTree(report.getData());
              assertTrue(rows.isArray(), "Expected flattened aggregation rows");
              Map<String, Integer> counts = new HashMap<>();
              for (JsonNode row : rows) {
                JsonNode count = row.path("document_count");
                assertFalse(count.isMissingNode(), "Missing document_count in " + row);
                counts.merge(
                    row.path("testCaseResult.testCaseStatus").asText(),
                    Integer.parseInt(count.asText()),
                    Integer::sum);
              }
              int total = counts.values().stream().mapToInt(Integer::intValue).sum();
              assertAll(
                  () -> assertEquals(executedTests.size() + 1, total),
                  () -> assertEquals(8, counts.getOrDefault("success", 0).intValue()),
                  () -> assertEquals(4, counts.getOrDefault("failed", 0).intValue()),
                  () -> assertEquals(1, counts.getOrDefault("notrun", 0).intValue()));
            });
  }

  /**
   * The dashboard's owner, tier and certification filters, in the shapes DataQualityPureUtils sends.
   * Each table carries one of the three before its test cases exist, so their documents inherit it.
   * Every report is also scoped to the three tables, so other tests' test cases never count.
   */
  @Test
  void test_dataQualityReport_scopesCountsByOwnerTierAndCertification(TestNamespace ns)
      throws Exception {
    EntityReference owner = SharedEntities.get().USER1_REF;
    Table owned = dashboardTable(ns, "dq_owner", table -> table.setOwners(List.of(owner)));
    Table tiered =
        dashboardTable(ns, "dq_tier", table -> table.setTags(List.of(classificationTag(TIER))));
    Table certified =
        dashboardTable(
            ns,
            "dq_cert",
            table ->
                table.setCertification(
                    new AssetCertification().withTagLabel(classificationTag(CERTIFICATION))));
    List<String> tableFqns =
        List.of(
            owned.getFullyQualifiedName(),
            tiered.getFullyQualifiedName(),
            certified.getFullyQualifiedName());
    String ownerFilter =
        """
        {"nested":{"path":"owners","query":{"term":{"owners.name":"%s"}}}}"""
            .formatted(owner.getName());
    String tierFilter =
        """
        {"bool":{"should":[{"term":{"tier.tagFQN":"%s"}}],"minimum_should_match":1}}"""
            .formatted(TIER);
    String certificationFilter =
        """
        {"bool":{"should":[{"term":{"certification.tagLabel.tagFQN":"%s"}}]}}"""
            .formatted(CERTIFICATION);

    Awaitility.await("dashboard filters scope the data quality report")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              assertEquals(
                  Map.of(
                      lowerCase(owned.getFullyQualifiedName()), 2,
                      lowerCase(tiered.getFullyQualifiedName()), 2,
                      lowerCase(certified.getFullyQualifiedName()), 2),
                  reportCounts(dashboardQuery(tableFqns, null), ORIGIN_ENTITY_FIELD));
              assertEquals(
                  Map.of(lowerCase(owned.getFullyQualifiedName()), 2),
                  reportCounts(dashboardQuery(tableFqns, ownerFilter), ORIGIN_ENTITY_FIELD));
              assertEquals(
                  Map.of(lowerCase(tiered.getFullyQualifiedName()), 2),
                  reportCounts(dashboardQuery(tableFqns, tierFilter), ORIGIN_ENTITY_FIELD));
              assertEquals(
                  Map.of(lowerCase(certified.getFullyQualifiedName()), 2),
                  reportCounts(
                      dashboardQuery(tableFqns, certificationFilter), ORIGIN_ENTITY_FIELD));
              assertEquals(
                  Map.of("failed", 1, "success", 1),
                  reportCounts(dashboardQuery(tableFqns, certificationFilter), STATUS_FIELD));
              assertEquals(
                  1,
                  reportCounts(
                          dashboardQuery(tableFqns, certificationFilter),
                          "dataQualityDimensionName",
                          STATUS_FIELD)
                      .get("uniqueness/failed"));
            });
  }

  @Test
  void test_dataQualityReportBatch_matchesSingleEndpoint(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Table table = createTableForBasicTestSuite(ns, "dq_batch_parity");
    TestSuite testSuite = createBasicTestSuiteForTable(table);
    List<TestCase> testCases = createTestCases(client, ns, table, 4);
    recordTestCaseResults(client, testCases, 2, 2);
    QueuedSearchWrites.await();

    String scopedQuery = scopedTestCaseQuery(testSuite.getId());
    String statusAgg = "bucketName=status:aggType=terms:field=testCaseResult.testCaseStatus";
    String coverageAgg = "bucketName=entityWithTests:aggType=cardinality:field=originEntityFQN";

    Awaitility.await("test case results indexed for data quality report")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertFalse(
                    getDataQualityReport(scopedQuery, "testCase", statusAgg).getData().isEmpty(),
                    "Expected status aggregation to return data"));

    DataQualityReportBatchRequest request =
        new DataQualityReportBatchRequest()
            .withRequests(
                List.of(
                    reportRequest("status", scopedQuery, "testCase", statusAgg),
                    reportRequest("coverage", scopedQuery, "testCase", coverageAgg)));

    DataQualityReportBatchResponse response = getDataQualityReportBatch(request);
    Map<String, DataQualityReportResult> byKey = resultsByKey(response);

    assertEquals(2, byKey.size());
    assertEquals(
        JsonUtils.pojoToJson(getDataQualityReport(scopedQuery, "testCase", statusAgg)),
        JsonUtils.pojoToJson(byKey.get("status").getReport()),
        "Batch status report should match the single endpoint result");
    assertEquals(
        JsonUtils.pojoToJson(getDataQualityReport(scopedQuery, "testCase", coverageAgg)),
        JsonUtils.pojoToJson(byKey.get("coverage").getReport()),
        "Batch coverage report should match the single endpoint result");
  }

  /**
   * The Data Quality overview groups a table's test cases by dimension. A test case whose
   * definition has no dimension lands in the NoDimension bucket instead of dropping out.
   */
  @Test
  void test_dataQualityReport_groupsDimensionsWithNoDimensionBucket(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTableForBasicTestSuite(ns, "dq_dimensions");
    String columnLink =
        "<#E::table::%s::columns::%s>"
            .formatted(table.getFullyQualifiedName(), table.getColumns().getFirst().getName());
    org.openmetadata.schema.tests.TestDefinition noDimension =
        client
            .testDefinitions()
            .create(
                new org.openmetadata.schema.api.tests.CreateTestDefinition()
                    .withName(ns.prefix("no_dimension"))
                    .withDescription("A definition without a data quality dimension")
                    .withEntityType(org.openmetadata.schema.type.TestDefinitionEntityType.TABLE)
                    .withTestPlatforms(
                        List.of(org.openmetadata.schema.tests.TestPlatform.OPEN_METADATA)));
    List<TestCase> testCases =
        List.of(
            client
                .testCases()
                .create(
                    new CreateTestCase()
                        .withName(ns.prefix("dq_dim_accuracy"))
                        .withEntityLink(columnLink)
                        .withTestDefinition("columnValuesToBeBetween")),
            dimensionTestCase(client, ns, table, "dq_dim_integrity_a", "tableRowCountToEqual"),
            dimensionTestCase(client, ns, table, "dq_dim_integrity_b", "tableRowCountToEqual"),
            dimensionTestCase(
                client, ns, table, "dq_dim_none", noDimension.getFullyQualifiedName()));
    recordTestCaseResults(client, testCases, testCases.size(), 0);

    String query =
        """
        {"query":{"bool":{"must":[{"term":{"originEntityFQN":"%s"}}]}}}
        """
            .formatted(table.getFullyQualifiedName());
    String aggregationQuery =
        "bucketName=dimension:aggType=terms:field=dataQualityDimensionName&missing=NoDimension,"
            + "bucketName=status:aggType=terms:field=testCaseResult.testCaseStatus";

    Awaitility.await("the dimension report counts every test case, NoDimension included")
        .atMost(SEARCH_CONVERGENCE_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              Map<String, Integer> counts = new HashMap<>();
              for (JsonNode row :
                  JsonUtils.valueToTree(
                      getDataQualityReport(query, "testCase", aggregationQuery).getData())) {
                counts.merge(
                    row.path("dataQualityDimensionName").asText(),
                    Integer.parseInt(row.path("document_count").asText()),
                    Integer::sum);
              }
              assertEquals(Map.of("Accuracy", 1, "Integrity", 2, "NoDimension", 1), counts);
            });
  }

  private static TestCase dimensionTestCase(
      OpenMetadataClient client, TestNamespace ns, Table table, String name, String definition) {
    TestCaseBuilder builder =
        TestCaseBuilder.create(client)
            .name(ns.prefix(name))
            .forTable(table)
            .testDefinition(definition);
    if ("tableRowCountToEqual".equals(definition)) {
      builder.parameter("value", "100");
    }
    return builder.create();
  }

  @Test
  void test_dataQualityReportBatch_isolatesPerItemFailures(TestNamespace ns) {
    Table table = createTableForBasicTestSuite(ns, "dq_batch_isolation");
    TestSuite testSuite = createBasicTestSuiteForTable(table);
    String scopedQuery = scopedTestCaseQuery(testSuite.getId());
    String statusAgg = "bucketName=status:aggType=terms:field=testCaseResult.testCaseStatus";

    DataQualityReportBatchRequest request =
        new DataQualityReportBatchRequest()
            .withRequests(
                List.of(
                    reportRequest("ok", scopedQuery, "testCase", statusAgg),
                    reportRequest("bad", scopedQuery, "index_that_does_not_exist", statusAgg)));

    DataQualityReportBatchResponse response = getDataQualityReportBatch(request);
    Map<String, DataQualityReportResult> byKey = resultsByKey(response);

    assertNotNull(byKey.get("ok").getReport(), "Valid item should return a report");
    assertNull(byKey.get("bad").getReport(), "Failed item should not return a report");
    assertNotNull(byKey.get("bad").getError(), "Failed item should carry an error message");
  }

  @Test
  void test_dataQualityReportBatch_validation_400(TestNamespace ns) {
    assertThrows(
        Exception.class,
        () ->
            getDataQualityReportBatch(new DataQualityReportBatchRequest().withRequests(List.of())),
        "Empty batch should be rejected");

    DataQualityReportBatchRequest missingAggregation =
        new DataQualityReportBatchRequest()
            .withRequests(
                List.of(new DataQualityReportRequest().withKey("k").withIndex("testCase")));
    assertThrows(
        Exception.class,
        () -> getDataQualityReportBatch(missingAggregation),
        "Batch item without aggregationQuery should be rejected");
  }

  // ===================================================================
  // HELPER METHODS
  // ===================================================================

  /** A table labelled by {@code label}, with a passing row count test and a failing unique test. */
  private Table dashboardTable(TestNamespace ns, String suffix, Consumer<Table> label)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTableForBasicTestSuite(ns, suffix);
    label.accept(table);
    client.tables().update(table.getId().toString(), table);
    TestCase rowCount =
        TestCaseBuilder.create(client)
            .name(ns.prefix(suffix + "_row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    TestCase unique =
        TestCaseBuilder.create(client)
            .name(ns.prefix(suffix + "_unique"))
            .forColumn(table, "id")
            .testDefinition("columnValuesToBeUnique")
            .create();
    recordTestCaseResults(client, List.of(rowCount, unique), 1, 1);
    return table;
  }

  private static TagLabel classificationTag(String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL);
  }

  private static String dashboardQuery(List<String> tableFqns, String filter) {
    String filterClause = filter == null ? "" : filter + ",";
    return """
        {"query":{"bool":{"must":[{"terms":{"originEntityFQN":%s}},%s{"term":{"deleted":false}}]}}}"""
        .formatted(JsonUtils.pojoToJson(tableFqns), filterClause);
  }

  /** Document counts keyed by the lower-cased bucket values of {@code fields}, joined by "/". */
  private Map<String, Integer> reportCounts(String q, String... fields) {
    String aggregationQuery =
        IntStream.range(0, fields.length)
            .mapToObj(i -> "bucketName=b" + i + ":aggType=terms:field=" + fields[i])
            .collect(Collectors.joining(","));
    Map<String, Integer> counts = new HashMap<>();
    for (JsonNode row :
        JsonUtils.valueToTree(getDataQualityReport(q, "testCase", aggregationQuery).getData())) {
      String key =
          Arrays.stream(fields)
              .map(field -> lowerCase(row.path(field).asText()))
              .collect(Collectors.joining("/"));
      counts.merge(key, Integer.parseInt(row.path("document_count").asText()), Integer::sum);
    }
    return counts;
  }

  private static String lowerCase(String value) {
    return value.toLowerCase(Locale.ROOT);
  }

  private String scopedTestCaseQuery(UUID testSuiteId) {
    return """
        {"query":{"bool":{"must":[{"term":{"testSuite.id":"%s"}},{"term":{"deleted":false}}]}}}"""
        .formatted(testSuiteId);
  }

  private DataQualityReportRequest reportRequest(
      String key, String q, String index, String aggregationQuery) {
    return new DataQualityReportRequest()
        .withKey(key)
        .withQ(q)
        .withIndex(index)
        .withAggregationQuery(aggregationQuery);
  }

  private Map<String, DataQualityReportResult> resultsByKey(
      DataQualityReportBatchResponse response) {
    return response.getResults().stream()
        .collect(Collectors.toMap(DataQualityReportResult::getKey, result -> result));
  }

  private DataQualityReport getDataQualityReport(String q, String index, String aggregationQuery) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("q", q)
            .queryParam("index", index)
            .queryParam("aggregationQuery", aggregationQuery)
            .build();
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataQuality/testSuites/dataQualityReport",
            null,
            DataQualityReport.class,
            options);
  }

  private DataQualityReportBatchResponse getDataQualityReportBatch(
      DataQualityReportBatchRequest request) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/dataQuality/testSuites/dataQualityReport/batch",
            request,
            DataQualityReportBatchResponse.class);
  }

  private Table createTableForBasicTestSuite(TestNamespace ns, String suffix) {
    return createTableForBasicTestSuite(
        ns,
        suffix,
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
  }

  private Table createTableForBasicTestSuite(
      TestNamespace ns, String suffix, List<Column> columns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String shortId = ns.shortPrefix();

    // Create service
    org.openmetadata.schema.services.connections.database.PostgresConnection conn =
        org.openmetadata.sdk.fluent.DatabaseServices.postgresConnection()
            .hostPort("localhost:5432")
            .username("test")
            .build();

    DatabaseService service =
        org.openmetadata.sdk.fluent.DatabaseServices.builder()
            .name("pg_" + shortId + "_" + suffix)
            .connection(conn)
            .description("Test Postgres service for test suite")
            .create();

    // Create database
    org.openmetadata.schema.api.data.CreateDatabase dbReq =
        new org.openmetadata.schema.api.data.CreateDatabase();
    dbReq.setName("db_" + shortId + "_" + suffix);
    dbReq.setService(service.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.Database database = client.databases().create(dbReq);

    // Create schema
    org.openmetadata.schema.api.data.CreateDatabaseSchema schemaReq =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema();
    schemaReq.setName("s_" + shortId + "_" + suffix);
    schemaReq.setDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(schemaReq);

    // Create table
    CreateTable tableRequest = new CreateTable();
    tableRequest.setName("t_" + shortId + "_" + suffix);
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(columns);

    return client.tables().create(tableRequest);
  }

  private TestSuite createBasicTestSuite(CreateTestSuite request) {
    OpenMetadataClient client = SdkClients.adminClient();

    try {
      // Use the SDK's HTTP client directly to call the basic test suite endpoint
      org.openmetadata.sdk.network.RequestOptions options =
          org.openmetadata.sdk.network.RequestOptions.builder()
              .queryParam("name", request.getName())
              .build();

      return client
          .getHttpClient()
          .execute(
              org.openmetadata.sdk.network.HttpMethod.POST,
              "/v1/dataQuality/testSuites/basic",
              request,
              TestSuite.class,
              options);
    } catch (Exception e) {
      throw new RuntimeException("Failed to create basic test suite", e);
    }
  }

  private void deleteBasicTestSuite(UUID id) {
    OpenMetadataClient client = SdkClients.adminClient();

    try {
      org.openmetadata.sdk.network.RequestOptions options =
          org.openmetadata.sdk.network.RequestOptions.builder()
              .queryParam("recursive", "true")
              .build();

      client
          .getHttpClient()
          .execute(
              org.openmetadata.sdk.network.HttpMethod.DELETE,
              "/v1/dataQuality/testSuites/basic/" + id.toString(),
              null,
              TestSuite.class,
              options);
    } catch (Exception e) {
      throw new RuntimeException("Failed to delete basic test suite", e);
    }
  }

  private void hardDeleteBasicTestSuite(UUID id) {
    OpenMetadataClient client = SdkClients.adminClient();

    try {
      org.openmetadata.sdk.network.RequestOptions options =
          org.openmetadata.sdk.network.RequestOptions.builder()
              .queryParam("recursive", "true")
              .queryParam("hardDelete", "true")
              .build();

      client
          .getHttpClient()
          .execute(
              org.openmetadata.sdk.network.HttpMethod.DELETE,
              "/v1/dataQuality/testSuites/basic/" + id.toString(),
              null,
              TestSuite.class,
              options);
    } catch (Exception e) {
      throw new RuntimeException("Failed to hard delete basic test suite", e);
    }
  }

  private void addTestCasesToLogicalTestSuite(UUID testSuiteId, List<UUID> testCaseIds) {
    OpenMetadataClient client = SdkClients.adminClient();

    try {
      // Create the request body
      Map<String, Object> requestBody = new HashMap<>();
      requestBody.put("testSuiteId", testSuiteId);
      requestBody.put("testCaseIds", testCaseIds);

      client
          .getHttpClient()
          .execute(
              org.openmetadata.sdk.network.HttpMethod.PUT,
              "/v1/dataQuality/testCases/logicalTestCases",
              requestBody,
              Void.class);
    } catch (Exception e) {
      throw new RuntimeException("Failed to add test cases to logical test suite", e);
    }
  }

  private ListResponse<TestSuite> listTestSuites(Map<String, String> params) {
    OpenMetadataClient client = SdkClients.adminClient();

    try {
      org.openmetadata.sdk.models.ListParams listParams =
          new org.openmetadata.sdk.models.ListParams();
      for (Map.Entry<String, String> entry : params.entrySet()) {
        listParams.addFilter(entry.getKey(), entry.getValue());
      }

      return client.testSuites().list(listParams);
    } catch (Exception e) {
      throw new RuntimeException("Failed to list test suites", e);
    }
  }

  private TestSuite createBasicTestSuiteForOwnedTable(TestNamespace ns, String tableName) {
    Table table = createTableForBasicTestSuite(ns, tableName);
    table.setOwners(List.of(testUser1Ref()));
    Table ownedTable = SdkClients.adminClient().tables().update(table.getId().toString(), table);
    return createBasicTestSuiteForTable(ownedTable);
  }

  /** The DB list has no name filter, so page through basic suites until this one shows up. */
  private TestSuite findInBasicSuiteList(TestSuite testSuite) {
    ListParams params =
        new ListParams()
            .setFields("owners")
            .setLimit(100)
            .addFilter("testSuiteType", "basic")
            .addFilter("includeEmptyTestSuites", "true");
    while (true) {
      ListResponse<TestSuite> page = SdkClients.adminClient().testSuites().list(params);
      for (TestSuite suite : page.getData()) {
        if (suite.getId().equals(testSuite.getId())) {
          return suite;
        }
      }
      String after = page.getPaging() == null ? null : page.getPaging().getAfter();
      if (after == null) {
        throw new AssertionError("Basic suite missing from list: " + testSuite.getId());
      }
      params.setAfter(after);
    }
  }

  private TestSuite searchBasicTestSuiteWithOwners(OpenMetadataClient client, TestSuite testSuite)
      throws Exception {
    String encodedFqn =
        java.net.URLEncoder.encode(testSuite.getFullyQualifiedName(), StandardCharsets.UTF_8);
    TestSuiteResource.TestSuiteList result =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/dataQuality/testSuites/search/list"
                    + "?fields=owners&limit=10&offset=0&includeEmptyTestSuites=true"
                    + "&testSuiteType=basic&fullyQualifiedName="
                    + encodedFqn,
                null,
                TestSuiteResource.TestSuiteList.class,
                RequestOptions.builder().build());
    return result.getData().stream()
        .filter(suite -> suite.getId().equals(testSuite.getId()))
        .findFirst()
        .orElseThrow();
  }

  private void assertInheritedTableOwner(TestSuite listedSuite) {
    List<EntityReference> owners = listedSuite.getOwners();
    assertNotNull(owners, "basic suite should carry its table's owners");
    assertAll(
        () ->
            assertTrue(
                owners.stream().anyMatch(owner -> testUser1().getId().equals(owner.getId())),
                "table owner missing from " + owners),
        () ->
            assertTrue(
                owners.stream().allMatch(owner -> Boolean.TRUE.equals(owner.getInherited())),
                "owners should be marked inherited: " + owners));
  }

  private TestSuite createBasicTestSuiteForTable(Table table) {
    CreateTestSuite request = new CreateTestSuite();
    request.setName(table.getFullyQualifiedName());
    request.setBasicEntityReference(table.getFullyQualifiedName());
    return createBasicTestSuite(request);
  }

  private List<TestCase> createTestCases(
      OpenMetadataClient client, TestNamespace ns, Table table, int count) {
    return IntStream.range(0, count)
        .mapToObj(
            i ->
                TestCaseBuilder.create(client)
                    .name(ns.prefix("tc_pipeline_es_" + i))
                    .forTable(table)
                    .testDefinition("tableRowCountToEqual")
                    .parameter("value", "100")
                    .create())
        .toList();
  }

  private TestSuite searchTestSuite(OpenMetadataClient client, TestSuite testSuite)
      throws Exception {
    String encodedFqn =
        java.net.URLEncoder.encode(testSuite.getFullyQualifiedName(), StandardCharsets.UTF_8);
    TestSuiteResource.TestSuiteList result =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/dataQuality/testSuites/search/list"
                    + "?fields=summary&limit=10&offset=0&q="
                    + encodedFqn
                    + "&includeEmptyTestSuites=true&testSuiteType=logical",
                null,
                TestSuiteResource.TestSuiteList.class,
                RequestOptions.builder().build());
    return result.getData().stream()
        .filter(suite -> suite.getId().equals(testSuite.getId()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("test suite not in the search list yet"));
  }

  private void assertSummaryCounts(TestSuite testSuite, int total, int success) {
    assertNotNull(testSuite.getSummary());
    assertAll(
        () -> assertEquals(total, testSuite.getSummary().getTotal()),
        () -> assertEquals(success, testSuite.getSummary().getSuccess()));
  }

  private void recordTestCaseResults(
      OpenMetadataClient client, List<TestCase> testCases, int passCount, int failCount)
      throws Exception {
    for (int i = 0; i < passCount; i++) {
      client
          .testCaseResults()
          .forTestCase(testCases.get(i).getFullyQualifiedName())
          .passed()
          .create();
    }
    for (int i = passCount; i < passCount + failCount; i++) {
      client
          .testCaseResults()
          .forTestCase(testCases.get(i).getFullyQualifiedName())
          .failed()
          .create();
    }
  }

  private IngestionPipeline createTestSuitePipeline(
      OpenMetadataClient client, TestNamespace ns, TestSuite testSuite) {
    CreateIngestionPipeline request = new CreateIngestionPipeline();
    request.setName(ns.prefix("pipeline_es_run"));
    request.setService(testSuite.getEntityReference());
    request.setPipelineType(PipelineType.TEST_SUITE);
    request.setSourceConfig(new SourceConfig().withConfig(new TestSuitePipeline()));
    request.setAirflowConfig(new AirflowConfig().withStartDate(new java.util.Date()));
    return client.ingestionPipelines().create(request);
  }

  private void putPipelineStatus(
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

  private String getTestSuiteSearchIndexName() {
    return "openmetadata_test_suite_search_index";
  }

  private void refreshTestSuiteSearchIndex(Rest5Client searchClient) throws Exception {
    Request request = new Request("POST", "/" + getTestSuiteSearchIndexName() + "/_refresh");
    searchClient.performRequest(request);
  }

  private void deleteTestSuiteSearchDoc(Rest5Client searchClient, UUID testSuiteId)
      throws Exception {
    Request request =
        new Request("DELETE", "/" + getTestSuiteSearchIndexName() + "/_doc/" + testSuiteId);
    request.addParameter("refresh", "true");
    searchClient.performRequest(request);
  }

  private JsonNode testSuiteSearchSource(Rest5Client searchClient, UUID testSuiteId)
      throws Exception {
    JsonNode hits =
        JsonUtils.readTree(queryTestSuiteSearchIndex(searchClient, testSuiteId))
            .path("hits")
            .path("hits");
    assertEquals(1, hits.size(), "expected the test suite doc to be indexed");
    return hits.path(0).path("_source");
  }

  private String queryTestSuiteSearchIndex(Rest5Client searchClient, UUID testSuiteId)
      throws Exception {
    refreshTestSuiteSearchIndex(searchClient);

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
            .formatted(testSuiteId);

    Request request = new Request("POST", "/" + getTestSuiteSearchIndexName() + "/_search");
    request.setJsonEntity(query);
    Response response = searchClient.performRequest(request);

    assertEquals(200, response.getStatusCode());
    return new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void pipelineCreateRequiresSuiteTable(boolean basic, TestNamespace ns) {
    final Table table = createTableForBasicTestSuite(ns, "pipeline_config");
    final TestSuite suite =
        basic ? createBasicTestSuiteForTable(table) : createEntity(createMinimalRequest(ns));
    final CreateIngestionPipeline request = suitePipelineRequest(ns, suite);
    request.setSourceConfig(
        new SourceConfig()
            .withConfig(
                new TestSuitePipeline().withEntityFullyQualifiedName("other.db.schema.table")));

    final OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().ingestionPipelines().create(request));
    assertEquals(400, exception.getStatusCode());
    request.setSourceConfig(new SourceConfig().withConfig(new TestSuitePipeline()));
    assertNotNull(SdkClients.adminClient().ingestionPipelines().create(request).getId());
  }

  @ParameterizedTest
  @ValueSource(strings = {"PUT", "PATCH", "PATCH_BY_NAME"})
  void pipelineUpdatesKeepSuiteTable(String operation, TestNamespace ns) {
    final Table table = createTableForBasicTestSuite(ns, "pipeline_update");
    final TestSuite suite = createBasicTestSuiteForTable(table);
    final CreateIngestionPipeline request = suitePipelineRequest(ns, suite);
    final IngestionPipeline pipeline =
        SdkClients.adminClient().ingestionPipelines().create(request);
    final String replacement = "other.db.schema.table";
    final OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () -> updatePipelineTable(operation, pipeline, request, replacement));

    assertEquals(400, exception.getStatusCode());
    final IngestionPipeline stored =
        SdkClients.adminClient().ingestionPipelines().get(pipeline.getId().toString());
    assertEquals(suite.getId(), stored.getService().getId());
    assertEquals(
        table.getFullyQualifiedName(),
        JsonUtils.convertValue(stored.getSourceConfig().getConfig(), TestSuitePipeline.class)
            .getEntityFullyQualifiedName());
  }

  @ParameterizedTest
  @ValueSource(strings = {"basic", "logical", "clear"})
  void suitePatchKeepsTableAssociation(String mode, TestNamespace ns) {
    final boolean basic = !mode.equals("logical");
    final Table table = createTableForBasicTestSuite(ns, "suite_attributes");
    final Table replacement = createTableForBasicTestSuite(ns, "suite_replacement");
    final TestSuite suite =
        basic ? createBasicTestSuiteForTable(table) : createEntity(createMinimalRequest(ns));
    final var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/basic")
        .put("value", mode.equals("clear") ? null : !basic);
    patch
        .addObject()
        .put("op", "add")
        .put("path", "/basicEntityReference")
        .set(
            "value",
            JsonUtils.getObjectMapper()
                .valueToTree(mode.equals("clear") ? null : replacement.getEntityReference()));
    patch.addObject().put("op", "add").put("path", "/description").put("value", "Updated suite");
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PATCH, getResourcePath() + suite.getId(), patch, TestSuite.class);

    final TestSuite stored = getEntity(suite.getId().toString());
    assertEquals(suite.getBasic(), stored.getBasic());
    assertEquals(suite.getBasicEntityReference(), stored.getBasicEntityReference());
    assertEquals("Updated suite", stored.getDescription());
  }

  @Test
  void suitePutKeepsTableAssociation(TestNamespace ns) {
    final Table table = createTableForBasicTestSuite(ns, "suite_put");
    final TestSuite basicSuite = createBasicTestSuiteForTable(table);
    final CreateTestSuite basicUpdate =
        new CreateTestSuite()
            .withName(table.getFullyQualifiedName())
            .withBasicEntityReference(table.getFullyQualifiedName())
            .withDescription("Updated basic suite");
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, getResourcePath() + "basic", basicUpdate, TestSuite.class);

    final TestSuite storedBasic = getEntity(basicSuite.getId().toString());
    assertEquals(Boolean.TRUE, storedBasic.getBasic());
    assertEquals(basicSuite.getBasicEntityReference(), storedBasic.getBasicEntityReference());
    assertEquals("Updated basic suite", storedBasic.getDescription());

    final TestSuite logicalSuite = createEntity(createMinimalRequest(ns));
    final CreateTestSuite logicalUpdate =
        new CreateTestSuite()
            .withName(logicalSuite.getName())
            .withBasicEntityReference(table.getFullyQualifiedName())
            .withDescription("Updated logical suite");
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, getResourcePath(), logicalUpdate, TestSuite.class);

    final TestSuite storedLogical = getEntity(logicalSuite.getId().toString());
    assertEquals(Boolean.FALSE, storedLogical.getBasic());
    assertEquals(null, storedLogical.getBasicEntityReference());
    assertEquals("Updated logical suite", storedLogical.getDescription());
  }

  @Test
  void pipelinePatchValidatesRestoredSuite(TestNamespace ns) {
    final TestSuite suite =
        createBasicTestSuiteForTable(createTableForBasicTestSuite(ns, "original_suite"));
    final TestSuite other =
        createBasicTestSuiteForTable(createTableForBasicTestSuite(ns, "other_suite"));
    final IngestionPipeline pipeline =
        SdkClients.adminClient().ingestionPipelines().create(suitePipelineRequest(ns, suite));
    final var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/service")
        .set("value", JsonUtils.getObjectMapper().valueToTree(other.getEntityReference()));
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/sourceConfig/config/entityFullyQualifiedName")
        .put("value", other.getBasicEntityReference().getFullyQualifiedName());

    final OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(
                        HttpMethod.PATCH,
                        IngestionPipelineResource.COLLECTION_PATH + pipeline.getId(),
                        patch,
                        IngestionPipeline.class));
    assertEquals(400, exception.getStatusCode());
    final IngestionPipeline stored =
        SdkClients.adminClient().ingestionPipelines().get(pipeline.getId().toString());
    assertEquals(suite.getId(), stored.getService().getId());
    assertEquals(
        suite.getBasicEntityReference().getFullyQualifiedName(),
        JsonUtils.convertValue(stored.getSourceConfig().getConfig(), TestSuitePipeline.class)
            .getEntityFullyQualifiedName());
  }

  private CreateIngestionPipeline suitePipelineRequest(TestNamespace ns, TestSuite suite) {
    final String tableFqn =
        suite.getBasicEntityReference() == null
            ? null
            : suite.getBasicEntityReference().getFullyQualifiedName();
    return new CreateIngestionPipeline()
        .withName(ns.uniqueShortId())
        .withPipelineType(PipelineType.TEST_SUITE)
        .withService(suite.getEntityReference())
        .withSourceConfig(
            new SourceConfig()
                .withConfig(new TestSuitePipeline().withEntityFullyQualifiedName(tableFqn)))
        .withAirflowConfig(new AirflowConfig());
  }

  private void updatePipelineTable(
      String operation,
      IngestionPipeline pipeline,
      CreateIngestionPipeline request,
      String tableFqn) {
    final var client = SdkClients.adminClient().getHttpClient();
    if (operation.equals("PUT")) {
      request.setSourceConfig(
          new SourceConfig()
              .withConfig(new TestSuitePipeline().withEntityFullyQualifiedName(tableFqn)));
      client.execute(
          HttpMethod.PUT,
          IngestionPipelineResource.COLLECTION_PATH,
          request,
          IngestionPipeline.class);
    } else {
      final String target =
          operation.equals("PATCH_BY_NAME")
              ? "name/" + pipeline.getFullyQualifiedName()
              : pipeline.getId().toString();
      client.execute(
          HttpMethod.PATCH,
          IngestionPipelineResource.COLLECTION_PATH + target,
          JsonUtils.getObjectMapper()
              .valueToTree(
                  List.of(
                      Map.of(
                          "op",
                          "replace",
                          "path",
                          "/sourceConfig/config/entityFullyQualifiedName",
                          "value",
                          tableFqn))),
          IngestionPipeline.class);
    }
  }
}
