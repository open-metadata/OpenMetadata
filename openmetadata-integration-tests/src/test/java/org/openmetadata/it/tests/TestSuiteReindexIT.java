package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.search.ReindexHelpers;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * A logical test suite without test cases must survive a Search Indexing run. The test suite DAO
 * drops empty suites unless {@code includeEmptyTestSuites=true}, so the reindex left them out of
 * the rebuilt index; the next update to such a suite recreated its doc from an upsert (#33492).
 */
@Execution(ExecutionMode.SAME_THREAD)
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class TestSuiteReindexIT {

  private static final String TEST_SUITE_INDEX = "openmetadata_test_suite_search_index";
  private static final String TABLE_INDEX = "openmetadata_table_search_index";
  private static final long NO_SEQ_NO = -1L;
  private static final Duration ABSENCE_WINDOW = Duration.ofSeconds(15);
  private static final Duration ABSENCE_POLL = Duration.ofSeconds(2);
  private static final Set<String> SUCCESS_STATUSES = Set.of("success", "completed");

  private static ServerHandle server;

  @BeforeAll
  static void setup() {
    server = OssTestServer.defaultHandle();
  }

  @Test
  void reindexKeepsLogicalTestSuiteWithoutTestCases(TestNamespace ns) throws Exception {
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger not compatible with K8s pipeline backend");
    assumeFalse(
        OssTestServer.isExternalMode(),
        "Reads the test suite index through the embedded search container, unsupported in external mode");
    TestSuite emptySuite =
        SdkClients.adminClient()
            .testSuites()
            .create(new CreateTestSuite().withName(ns.prefix("empty_logical_suite")));

    reindex(Map.of("entities", List.of(Entity.TEST_SUITE)));

    awaitIndexed(TEST_SUITE_INDEX, emptySuite.getId());
  }

  /**
   * A run scoped to tables with its own batch size (what the Search Indexing app's "Run now" sends
   * after the configuration is narrowed to Table) completes and writes the table back to the table
   * index. Creating the table indexes it live, so the test removes its doc until it stays gone
   * through a window with no reindex running: after that, only the run can bring it back.
   */
  @Test
  void reindexScopedToTablesWithBatchSizeSucceeds(TestNamespace ns) throws Exception {
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger not compatible with K8s pipeline backend");
    assumeFalse(
        OssTestServer.isExternalMode(),
        "Reads the table index through the embedded search container, unsupported in external mode");
    Table table =
        TableTestFactory.createSimple(
            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
    removeUntilItStaysGone(TABLE_INDEX, table.getId());

    // Not the seeded default (100), so the run must take the batch size it is given.
    AppRunRecord run = reindex(Map.of("entities", List.of(Entity.TABLE), "batchSize", 200));

    assertNotNull(run.getConfig(), () -> "no config on the run: " + run);
    assertEquals(200, ((Number) run.getConfig().get("batchSize")).intValue());
    awaitIndexed(TABLE_INDEX, table.getId());
    // The doc's return alone could be a late live write; the run must report writing tables.
    assertTrue(tableSuccessRecords(run) > 0, () -> "the run indexed no tables: " + run);
  }

  private static int tableSuccessRecords(AppRunRecord run) {
    assertNotNull(run.getSuccessContext(), () -> "no success context: " + run);
    StepStats tables =
        run.getSuccessContext()
            .getStats()
            .getEntityStats()
            .getAdditionalProperties()
            .get(Entity.TABLE);
    return tables == null ? 0 : tables.getSuccessRecords();
  }

  /**
   * Waits until the doc exists and its sequence number holds across a poll interval, so no live
   * indexing write for the new table is still in flight when the doc is removed.
   */
  private static void awaitLiveIndexingSettled(String index, UUID id) throws Exception {
    AtomicLong previousSeqNo = new AtomicLong(NO_SEQ_NO);
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await(id + " live indexing settled in " + index)
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(5))
          .ignoreExceptions()
          .until(
              () -> {
                long seqNo = docSeqNo(searchClient, index, id);
                return seqNo != NO_SEQ_NO && seqNo == previousSeqNo.getAndSet(seqNo);
              });
    }
  }

  private static long docSeqNo(Rest5Client searchClient, String index, UUID id) throws Exception {
    searchClient.performRequest(new Request("POST", "/" + index + "/_refresh"));
    Request request = new Request("POST", "/" + index + "/_search");
    request.setJsonEntity(
        "{\"seq_no_primary_term\": true, \"query\": {\"term\": {\"_id\": \"%s\"}}}".formatted(id));
    String body =
        new String(
            searchClient.performRequest(request).getEntity().getContent().readAllBytes(),
            StandardCharsets.UTF_8);
    return JsonUtils.readTree(body)
        .path("hits")
        .path("hits")
        .path(0)
        .path("_seq_no")
        .asLong(NO_SEQ_NO);
  }

  private static void removeDoc(String index, UUID id) throws Exception {
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Request request = new Request("POST", "/" + index + "/_delete_by_query");
      request.addParameter("refresh", "true");
      request.setJsonEntity("{\"query\": {\"term\": {\"_id\": \"%s\"}}}".formatted(id));
      searchClient.performRequest(request);
      assertEquals(0, countDocsWithId(searchClient, index, id));
    }
  }

  /**
   * Removes the doc once live indexing has settled, and again whenever a late live-indexing write
   * puts it back, until it stays gone for a whole {@link #ABSENCE_WINDOW}.
   */
  private static void removeUntilItStaysGone(String index, UUID id) throws Exception {
    // Live indexing must have written the doc first, or a doc not yet written would pass as gone.
    awaitLiveIndexingSettled(index, id);
    Awaitility.await(id + " stays removed from " + index + " before the reindex")
        .atMost(Duration.ofMinutes(3))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              removeOnceSettledIfPresent(index, id);
              return staysAbsent(index, id);
            });
  }

  /**
   * Settles and removes the doc only while it is there: a retry after an error that struck once
   * the doc was gone must not wait for it to come back.
   */
  private static void removeOnceSettledIfPresent(String index, UUID id) throws Exception {
    boolean present;
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      present = docSeqNo(searchClient, index, id) != NO_SEQ_NO;
    }
    if (present) {
      awaitLiveIndexingSettled(index, id);
      removeDoc(index, id);
    }
  }

  /** Whether the doc is still absent at every poll through the window; false once a write lands. */
  private static boolean staysAbsent(String index, UUID id) throws Exception {
    boolean absent = true;
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await(id + " stays absent from " + index)
          .during(ABSENCE_WINDOW)
          .atMost(ABSENCE_WINDOW.plusSeconds(5))
          .pollInterval(ABSENCE_POLL)
          .until(() -> countDocsWithId(searchClient, index, id) == 0);
    } catch (ConditionTimeoutException restored) {
      absent = false;
    }
    return absent;
  }

  private static void awaitIndexed(String index, UUID id) throws Exception {
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Awaitility.await(id + " present in the promoted " + index)
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(() -> assertEquals(1, countDocsWithId(searchClient, index, id)));
    }
  }

  private static AppRunRecord reindex(Map<String, Object> config) {
    long triggeredAt = System.currentTimeMillis();
    ReindexHelpers.triggerSearchIndexWithConfigWhenIdle(server, config, Duration.ofMinutes(2));
    Awaitility.await(config + " reindex completion")
        .atMost(ReindexHelpers.reindexTimeout())
        .pollInterval(Duration.ofSeconds(5))
        .until(
            () ->
                ReindexHelpers.freshRunIsTerminal(
                    server, ReindexHelpers.SEARCH_INDEX_APP, triggeredAt));
    AppRunRecord run = ReindexHelpers.fetchLatestRun(server, ReindexHelpers.SEARCH_INDEX_APP);
    String status = ReindexHelpers.statusOf(run);
    assertTrue(SUCCESS_STATUSES.contains(status), config + " reindex ended with " + status);
    return run;
  }

  private static int countDocsWithId(Rest5Client searchClient, String index, UUID id)
      throws Exception {
    searchClient.performRequest(new Request("POST", "/" + index + "/_refresh"));
    Request request = new Request("POST", "/" + index + "/_count");
    request.setJsonEntity("{\"query\": {\"term\": {\"_id\": \"%s\"}}}".formatted(id));
    String body =
        new String(
            searchClient.performRequest(request).getEntity().getContent().readAllBytes(),
            StandardCharsets.UTF_8);
    return JsonUtils.readTree(body).path("count").asInt();
  }
}
