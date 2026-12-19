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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Isolated tests for {@code PUT /v1/dataQuality/testCases/logicalTestCases/bulk} with {@code
 * mode="all"}. Split out of {@link TestCaseResourceIT} because {@code mode="all"} rewrites every
 * test case in the shared database; keeping these two methods on {@link TestCaseResourceIT} with
 * {@code Resources.GLOBAL} forced all 400+ tests in that class into the serial tail.
 */
@Isolated("mode=all adds every test case in the shared database to a logical suite")
@ExtendWith(TestNamespaceExtension.class)
public class TestCaseBulkAddAllIT {

  @Test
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
    TestSuite logicalSuite = ns.trackRoot(Entity.TEST_SUITE, client.testSuites().create(suiteReq));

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
        .pollInterval(Duration.ofMillis(250))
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

              List<UUID> testIdsInSuite =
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
    TestSuite logicalSuite = ns.trackRoot(Entity.TEST_SUITE, client.testSuites().create(suiteReq));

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
        .pollInterval(Duration.ofMillis(250))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () -> {
              TestSuite suiteWithTests =
                  client.testSuites().get(logicalSuite.getId().toString(), "tests");
              assertNotNull(suiteWithTests.getTests());

              List<UUID> testIdsInSuite =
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

  // Short names keep the auto-generated basic test suite FQN within MySQL's 256-char name column.
  private static Table createTable(TestNamespace ns) {
    String shortId = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName("svc_" + shortId, ns);
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName("s_" + shortId, ns, service);
    return TableTestFactory.createSimpleWithName(
        "t_" + shortId, ns, schema.getFullyQualifiedName());
  }
}
