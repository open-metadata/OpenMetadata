package org.openmetadata.service.apps.bundles.insights.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsRetentionPlanner.Plan;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchClient.RawSearchResponse;

class DataAssetsStreamLifecycleTest {

  private static final String STREAM = "di-data-assets-table";
  private static final String OLD = ".ds-di-data-assets-table-2026.01.01-000001";
  private static final String WRITE = ".ds-di-data-assets-table-2026.06.01-000002";
  private static final long NOW = 1_800_000_000_000L;
  private static final long DAY = TimeUnit.DAYS.toMillis(1);

  private final SearchClient client = mock(SearchClient.class);
  private final DataInsightsSearchInterface searchInterface =
      mock(DataInsightsSearchInterface.class);

  @Test
  void anExpiredBackingIndexIsDeletedAndTheWriteIndexKept() throws IOException {
    answer("GET", "/_data_stream/" + STREAM, dataStream(OLD, WRITE));
    answer(
        "GET",
        catIndicesEndpoint(),
        "[{\"index\":\"%s\",\"docs.count\":\"100\",\"docs.deleted\":\"0\",\"pri.store.size\":\"1000\",\"creation.date\":\"%d\"},"
                .formatted(OLD, NOW - 200 * DAY)
            + "{\"index\":\"%s\",\"docs.count\":\"10\",\"docs.deleted\":\"0\",\"pri.store.size\":\"100\",\"creation.date\":\"%d\"}]"
                .formatted(WRITE, NOW - 5 * DAY));
    answerNewest(Map.of(OLD, NOW - 100 * DAY, WRITE, NOW));
    when(client.rawSearchRequest("DELETE", "/" + OLD, null))
        .thenReturn(new RawSearchResponse(200, "{\"acknowledged\":true}"));

    Plan plan = new DataAssetsStreamLifecycle(client, searchInterface).reconcile(STREAM, 90, NOW);

    assertEquals(List.of(OLD), plan.delete());
    verify(client).rawSearchRequest("DELETE", "/" + OLD, null);
    verify(client, never()).rawSearchRequest("DELETE", "/" + WRITE, null);
    verify(searchInterface, never()).rolloverDataStream(anyString());
  }

  /**
   * The newest timestamps decide what is deleted. A search that timed out or missed shards may
   * have missed newer documents, so nothing is deleted on its word.
   */
  @Test
  void anIncompleteSearchForNewestDocumentsDeletesNothing() throws IOException {
    answer("GET", "/_data_stream/" + STREAM, dataStream(OLD, WRITE));
    answer(
        "GET",
        catIndicesEndpoint(),
        "[{\"index\":\"%s\",\"docs.count\":\"100\",\"creation.date\":\"%d\"}]"
            .formatted(OLD, NOW - 200 * DAY));
    when(client.rawSearchRequest(eq("POST"), eq("/" + STREAM + "/_search"), anyString()))
        .thenReturn(
            new RawSearchResponse(
                200,
                "{\"timed_out\":false,\"_shards\":{\"total\":2,\"failed\":1},"
                    + "\"aggregations\":{\"by_index\":{\"buckets\":[{\"key\":\""
                    + OLD
                    + "\",\"newest\":{\"value\":"
                    + (NOW - 100 * DAY)
                    + "}}]}}}"));

    Plan plan = new DataAssetsStreamLifecycle(client, searchInterface).reconcile(STREAM, 90, NOW);

    assertTrue(plan.isEmpty());
    verify(client, never()).rawSearchRequest(eq("DELETE"), anyString(), any());
  }

  @Test
  void aStreamThatDoesNotExistIsLeftAlone() throws IOException {
    when(client.rawSearchRequest("GET", "/_data_stream/" + STREAM, null))
        .thenReturn(new RawSearchResponse(404, "{}"));

    Plan plan = new DataAssetsStreamLifecycle(client, searchInterface).reconcile(STREAM, 90, NOW);

    assertTrue(plan.isEmpty());
    verify(client, never()).rawSearchRequest(eq("DELETE"), anyString(), any());
  }

  @Test
  void aClusterThatRefusesTheCallsLeavesRetentionToTheDeletesAndDoesNotFailTheRun()
      throws IOException {
    when(client.rawSearchRequest(anyString(), anyString(), any()))
        .thenThrow(new IOException("403 security_exception"));

    Plan plan = new DataAssetsStreamLifecycle(client, searchInterface).reconcile(STREAM, 90, NOW);

    assertTrue(plan.isEmpty());
  }

  @Test
  void anIndexThatReportsNoDocumentCountIsNeverJudgedEmpty() {
    List<DataAssetsRetentionPlanner.BackingIndex> indexes =
        DataAssetsStreamLifecycle.backingIndexes(
            JsonUtils.readTree(
                "[{\"index\":\"%s\",\"docs.count\":null,\"docs.deleted\":null}]".formatted(OLD)),
            Map.of());

    assertTrue(indexes.isEmpty());
  }

  @Test
  void theLastBackingIndexIsTheWriteIndex() {
    assertEquals(
        WRITE,
        DataAssetsStreamLifecycle.writeIndex(JsonUtils.readTree(dataStream(OLD, WRITE)))
            .orElseThrow());
    assertFalse(
        DataAssetsStreamLifecycle.writeIndex(JsonUtils.readTree("{\"data_streams\":[]}"))
            .isPresent());
  }

  private void answer(String method, String endpoint, String body) throws IOException {
    when(client.rawSearchRequest(eq(method), eq(endpoint), isNull()))
        .thenReturn(new RawSearchResponse(200, body));
  }

  private void answerNewest(Map<String, Long> newest) throws IOException {
    StringBuilder buckets = new StringBuilder();
    newest.forEach(
        (index, ts) -> {
          if (!buckets.isEmpty()) {
            buckets.append(',');
          }
          buckets.append("{\"key\":\"%s\",\"newest\":{\"value\":%d}}".formatted(index, ts));
        });
    when(client.rawSearchRequest(eq("POST"), eq("/" + STREAM + "/_search"), anyString()))
        .thenReturn(
            new RawSearchResponse(
                200, "{\"aggregations\":{\"by_index\":{\"buckets\":[" + buckets + "]}}}"));
  }

  private static String catIndicesEndpoint() {
    return "/_cat/indices/"
        + STREAM
        + "?format=json&bytes=b&expand_wildcards=all"
        + "&h=index,docs.count,docs.deleted,pri.store.size,creation.date";
  }

  private static String dataStream(String... indexes) {
    StringBuilder list = new StringBuilder();
    for (String index : indexes) {
      if (!list.isEmpty()) {
        list.append(',');
      }
      list.append("{\"index_name\":\"").append(index).append("\"}");
    }
    return "{\"data_streams\":[{\"name\":\"" + STREAM + "\",\"indices\":[" + list + "]}]}";
  }
}
