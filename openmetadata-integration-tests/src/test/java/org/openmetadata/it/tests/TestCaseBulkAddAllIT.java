package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * The bulk "all" mode adds every test case in the database to a logical suite, rewriting each one's
 * search document, so these tests run alone: they cannot race another test's updates to its own
 * test cases.
 */
// Bulk-adds every test case in the shared database to a suite
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class TestCaseBulkAddAllIT {

  @Test
  void test_bulkAddAllTestCasesToLogicalTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase testCase1 = createTestCase(client, table, ns.prefix("bulk_all_1"));
    TestCase testCase2 = createTestCase(client, table, ns.prefix("bulk_all_2"));
    TestSuite logicalSuite = createLogicalSuite(client, ns, ns.shortPrefix("logical_bulk_all"));

    addAllToSuite(client, logicalSuite, Map.of());

    Awaitility.await("all test cases added to logical suite")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              List<UUID> testIdsInSuite = testIdsInSuite(client, logicalSuite);
              assertTrue(
                  testIdsInSuite.size() >= 2,
                  "Suite should contain at least the 2 created test cases, got "
                      + testIdsInSuite.size());
              assertTrue(
                  testIdsInSuite.contains(testCase1.getId()), "testCase1 should be in the suite");
              assertTrue(
                  testIdsInSuite.contains(testCase2.getId()), "testCase2 should be in the suite");
              assertTrue(
                  referencesSuite(client, testCase1, logicalSuite),
                  "testCase1.testSuites should reference the logical suite");
            });
  }

  @Test
  void test_bulkAddAllTestCasesWithExcludeIds(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase included = createTestCase(client, table, ns.prefix("bulk_exclude_inc"));
    TestCase excluded = createTestCase(client, table, ns.prefix("bulk_exclude_exc"));
    TestSuite logicalSuite = createLogicalSuite(client, ns, ns.shortPrefix("logical_bulk_exclude"));

    addAllToSuite(
        client,
        logicalSuite,
        Map.of("filter", Map.of("excludeIds", List.of(excluded.getId().toString()))));

    Awaitility.await("test cases added with exclusion applied")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              List<UUID> testIdsInSuite = testIdsInSuite(client, logicalSuite);
              assertTrue(
                  testIdsInSuite.contains(included.getId()),
                  "Included test case should be in the suite");
              assertFalse(
                  testIdsInSuite.contains(excluded.getId()),
                  "Excluded test case should NOT be in the suite");
              assertTrue(referencesSuite(client, included, logicalSuite));
              assertFalse(
                  referencesSuite(client, excluded, logicalSuite),
                  "Excluded test case's testSuites should not reference the suite");
            });
  }

  // Short names: the table's FQN names its basic test suite, whose name column is bounded.
  private static Table createTable(TestNamespace ns) {
    String shortId = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName("pg_" + shortId, ns);
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName("s_" + shortId, ns, service);
    return TableTestFactory.createSimpleWithName(
        "t_" + shortId, ns, schema.getFullyQualifiedName());
  }

  private static TestCase createTestCase(OpenMetadataClient client, Table table, String name) {
    return TestCaseBuilder.create(client)
        .name(name)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private static TestSuite createLogicalSuite(
      OpenMetadataClient client, TestNamespace ns, String name) {
    CreateTestSuite suiteReq = new CreateTestSuite();
    suiteReq.setName(name);
    // Deleting the table does not delete a logical suite, so the namespace must.
    return ns.trackRoot(Entity.TEST_SUITE, client.testSuites().create(suiteReq));
  }

  private static void addAllToSuite(
      OpenMetadataClient client, TestSuite logicalSuite, Map<String, Object> selection) {
    Map<String, Object> request = new HashMap<>();
    request.put("testSuiteId", logicalSuite.getId().toString());
    request.put("mode", "all");
    request.put("selection", selection);
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/logicalTestCases/bulk",
            request,
            RequestOptions.builder().build());
  }

  private static List<UUID> testIdsInSuite(OpenMetadataClient client, TestSuite logicalSuite) {
    TestSuite suiteWithTests = client.testSuites().get(logicalSuite.getId().toString(), "tests");
    assertNotNull(suiteWithTests.getTests());
    return suiteWithTests.getTests().stream().map(EntityReference::getId).toList();
  }

  private static boolean referencesSuite(
      OpenMetadataClient client, TestCase testCase, TestSuite logicalSuite) {
    TestCase fetched = client.testCases().get(testCase.getId().toString(), "testSuites");
    return fetched.getTestSuites() != null
        && fetched.getTestSuites().stream()
            .anyMatch(suite -> suite.getId().equals(logicalSuite.getId()));
  }
}
