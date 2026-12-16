package org.openmetadata.service.apps.bundles.insights.search;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsRetentionPlanner.BackingIndex;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsRetentionPlanner.Plan;
import org.openmetadata.service.search.SearchClient;

/**
 * Applies {@link DataAssetsRetentionPlanner} to a Data Insights data stream with core APIs only
 * (data stream info, index stats, rollover, index delete, force merge), which managed clusters
 * allow where ISM/ILM policies need privileges they often withhold. A retention change therefore
 * applies on the next run. A stream it cannot read or change is left to the retention deletes, as
 * before. ADR:2026-12-16-data-insights-streams-roll-over-and-drop-expired-backing-indexes
 */
@Slf4j
public final class DataAssetsStreamLifecycle {
  private static final Plan NOTHING = new Plan(List.of(), false, List.of());
  private static final String NEWEST_BY_INDEX =
      "{\"size\":0,\"aggs\":{\"by_index\":{\"terms\":{\"field\":\"_index\",\"size\":1000},"
          + "\"aggs\":{\"newest\":{\"max\":{\"field\":\"@timestamp\"}}}}}}";

  private final SearchClient client;
  private final DataInsightsSearchInterface searchInterface;

  public DataAssetsStreamLifecycle(
      SearchClient client, DataInsightsSearchInterface searchInterface) {
    this.client = client;
    this.searchInterface = searchInterface;
  }

  /** Brings {@code stream} in line with {@code retentionDays}; returns what it did. */
  public Plan reconcile(String stream, int retentionDays, long now) {
    Plan plan = NOTHING;
    try {
      final Optional<String> writeIndex = writeIndexOf(stream);
      if (writeIndex.isPresent()) {
        plan =
            DataAssetsRetentionPlanner.plan(
                backingIndexesOf(stream), writeIndex.get(), now, retentionDays);
        apply(stream, plan);
      }
    } catch (IOException | RuntimeException e) {
      // Best effort by design: the run goes on with the retention deletes, as before.
      LOG.warn(
          "Could not manage data stream {}; its retention relies on deletes alone this run: {}",
          stream,
          e.getMessage());
      plan = NOTHING;
    }
    return plan;
  }

  /** The stream's write index, or empty when the stream does not exist. */
  private Optional<String> writeIndexOf(String stream) throws IOException {
    final SearchClient.RawSearchResponse info =
        client.rawSearchRequest("GET", "/_data_stream/" + stream, null);
    return info.statusCode() < 300 ? writeIndex(JsonUtils.readTree(info.body())) : Optional.empty();
  }

  private List<BackingIndex> backingIndexesOf(String stream) throws IOException {
    return backingIndexes(
        read(
            "GET",
            "/_cat/indices/"
                + stream
                + "?format=json&bytes=b&expand_wildcards=all"
                + "&h=index,docs.count,docs.deleted,pri.store.size,creation.date",
            null),
        newestTimestamps(
            requireComplete(read("POST", "/" + stream + "/_search", NEWEST_BY_INDEX))));
  }

  private void apply(String stream, Plan plan) throws IOException {
    for (String index : plan.delete()) {
      read("DELETE", "/" + index, null);
      LOG.info("Deleted expired backing index {} of data stream {}", index, stream);
    }
    if (plan.rollover()) {
      searchInterface.rolloverDataStream(stream);
      LOG.info("Rolled over data stream {}", stream);
    }
    for (String index : plan.expunge()) {
      read("POST", "/" + index + "/_forcemerge?only_expunge_deletes=true", null);
      LOG.info("Expunged deleted documents of backing index {} of data stream {}", index, stream);
    }
  }

  private JsonNode read(String method, String endpoint, String body) throws IOException {
    SearchClient.RawSearchResponse response = client.rawSearchRequest(method, endpoint, body);
    if (response.statusCode() >= 300) {
      throw new IOException(
          method + " " + endpoint + " returned " + response.statusCode() + ": " + response.body());
    }
    return JsonUtils.readTree(response.body());
  }

  /**
   * The newest timestamps decide which backing indexes are deleted, so a search that timed out or
   * missed shards, and may have missed newer documents, is not trusted.
   */
  static JsonNode requireComplete(JsonNode searchResponse) throws IOException {
    final boolean incomplete =
        searchResponse.path("timed_out").asBoolean(false)
            || searchResponse.path("_shards").path("failed").asInt(0) > 0;
    if (incomplete) {
      throw new IOException("the search for each backing index's newest document was incomplete");
    }
    return searchResponse;
  }

  /** The last backing index listed for the stream, which is its write index. */
  static Optional<String> writeIndex(JsonNode dataStreamInfo) {
    final JsonNode indices = dataStreamInfo.path("data_streams").path(0).path("indices");
    return indices.isArray() && !indices.isEmpty()
        ? Optional.of(indices.get(indices.size() - 1).path("index_name").asText())
        : Optional.empty();
  }

  static Map<String, Long> newestTimestamps(JsonNode searchResponse) {
    Map<String, Long> newest = new HashMap<>();
    for (JsonNode bucket : searchResponse.path("aggregations").path("by_index").path("buckets")) {
      JsonNode value = bucket.path("newest").path("value");
      if (value.isNumber()) {
        newest.put(bucket.path("key").asText(), value.asLong());
      }
    }
    return newest;
  }

  static List<BackingIndex> backingIndexes(JsonNode catIndices, Map<String, Long> newest) {
    List<BackingIndex> indexes = new ArrayList<>();
    for (JsonNode row : catIndices) {
      String name = row.path("index").asText();
      if (number(row, "docs.count") < 0) {
        // A closed or unreadable index reports no count; it is not judged, so never deleted.
        continue;
      }
      indexes.add(
          new BackingIndex(
              name,
              number(row, "docs.count"),
              Math.max(0, number(row, "docs.deleted")),
              Math.max(0, number(row, "pri.store.size")),
              Math.max(0, number(row, "creation.date")),
              newest.get(name)));
    }
    return indexes;
  }

  private static long number(JsonNode row, String field) {
    String text = row.path(field).asText("");
    return text.matches("\\d+") ? Long.parseLong(text) : -1;
  }
}
