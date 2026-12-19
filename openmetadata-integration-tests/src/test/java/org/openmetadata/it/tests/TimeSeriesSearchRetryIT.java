package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.search.SearchRepository;

/**
 * A test case result whose search write failed is retried from its own table. It was once looked up
 * as an entity, not found, and its document deleted.
 */
@ExtendWith(TestNamespaceExtension.class)
@Isolated("Blocks writes to the shared test case result index")
@Execution(ExecutionMode.SAME_THREAD)
class TimeSeriesSearchRetryIT {
  private static final Duration WORKER_WAIT = Duration.ofMinutes(3);
  private final OpenMetadataClient client = SdkClients.adminClient();

  @AfterEach
  void unblock() throws Exception {
    blockWrites(false);
  }

  @Test
  void aFailedResultCreateIsIndexedByTheRetryWorker(final TestNamespace ns) throws Exception {
    final TestCase testCase = testCase(ns, "create");
    final long now = System.currentTimeMillis();

    blockWrites(true);
    final TestCaseResult blocked = post(testCase, now, TestCaseStatus.Failed);
    QueuedSearchWrites.await();
    assertFalse(rows(blocked).isEmpty(), "the refused write is recorded for retry");
    blockWrites(false);

    awaitRowGone(blocked);
    QueuedSearchWrites.await();
    assertTrue(indexed(blocked).path("found").asBoolean(), "the result is indexed by the retry");
  }

  @Test
  void aFailedResultUpdateKeepsTheExistingDocument(final TestNamespace ns) throws Exception {
    final TestCase testCase = testCase(ns, "update");
    final long ts = System.currentTimeMillis();
    final TestCaseResult result = post(testCase, ts, TestCaseStatus.Failed);
    QueuedSearchWrites.await();

    blockWrites(true);
    client
        .testCaseResults()
        .patch(
            testCase.getFullyQualifiedName(),
            ts,
            JsonUtils.readTree(
                "[{\"op\":\"replace\",\"path\":\"/result\",\"value\":\"edited while search was"
                    + " read-only\"}]"));
    QueuedSearchWrites.await();
    blockWrites(false);

    awaitRowGone(result);
    QueuedSearchWrites.await();
    final JsonNode doc = indexed(result);
    assertTrue(doc.path("found").asBoolean(), "the existing result document was deleted");
    assertEquals("edited while search was read-only", doc.path("_source").path("result").asText());
  }

  private TestCase testCase(final TestNamespace ns, final String name) {
    final Table table = ShortStackFactory.table(ns);
    return TestCaseBuilder.create(client)
        .name(ns.prefix(name))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private TestCaseResult post(final TestCase testCase, final long ts, final TestCaseStatus status) {
    return client
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(ts)
                .withTestCaseStatus(status)
                .withResult(status.value()));
  }

  private static String index() {
    final SearchRepository search = Entity.getSearchRepository();
    return search.getIndexMapping(Entity.TEST_CASE_RESULT).getIndexName(search.getClusterAlias());
  }

  private static JsonNode indexed(final TestCaseResult result) throws Exception {
    final var response =
        Entity.getSearchRepository()
            .getSearchClient()
            .rawSearchRequest(
                "GET", "/" + index() + "/_doc/" + result.getId() + "?realtime=true", null);
    return JsonUtils.readTree(response.body());
  }

  private static void blockWrites(final boolean blocked) throws Exception {
    final var response =
        Entity.getSearchRepository()
            .getSearchClient()
            .rawSearchRequest(
                "PUT", "/" + index() + "/_settings", "{\"index.blocks.write\":" + blocked + "}");
    assertTrue(response.statusCode() < 300, response.body());
  }

  private static List<SearchIndexRetryRecord> rows(final TestCaseResult result) {
    return Entity.getCollectionDAO().searchIndexRetryQueueDAO().listAll(1000, 0).stream()
        .filter(row -> row.getEntityId().equals(result.getId().toString()))
        .toList();
  }

  private static void awaitRowGone(final TestCaseResult result) {
    Awaitility.await("the retry worker processes the row of " + result.getId())
        .atMost(WORKER_WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> rows(result).isEmpty());
  }
}
