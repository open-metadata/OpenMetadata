/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration.SearchType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsRetentionPlanner.Plan;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsStreamLifecycle;
import org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchInterface;
import org.openmetadata.service.apps.bundles.insights.search.elasticsearch.ElasticSearchDataInsightsClient;
import org.openmetadata.service.apps.bundles.insights.search.opensearch.OpenSearchDataInsightsClient;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;

/**
 * A Data Insights stream drops a backing index once everything in it is past retention, on both
 * engines, using the real dashboard templates. Only core data stream APIs are used.
 * ADR:2026-12-16-data-insights-streams-roll-over-and-drop-expired-backing-indexes
 */
@ExtendWith(TestNamespaceExtension.class)
public class DataInsightsStreamLifecycleIT {

  private static final long DAY = TimeUnit.DAYS.toMillis(1);

  @Test
  void aBackingIndexPastRetentionIsDroppedAndTheWriteIndexKept(TestNamespace ns)
      throws IOException {
    SearchRepository repository = Entity.getSearchRepository();
    SearchClient client = repository.getSearchClient();
    DataInsightsSearchInterface searchInterface = searchInterface(repository);
    String stream = "it-" + ns.shortPrefix() + "-di-data-assets-lifecycle";
    long now = System.currentTimeMillis();
    try {
      searchInterface.createDataAssetsDataStream(
          stream, Entity.DASHBOARD, repository.getIndexMapping(Entity.DASHBOARD), "en", 7);
      write(client, stream, now - 100 * DAY);
      searchInterface.rolloverDataStream(stream);
      write(client, stream, now);

      Plan plan = new DataAssetsStreamLifecycle(client, searchInterface).reconcile(stream, 30, now);

      assertEquals(1, plan.delete().size(), "plan: " + plan);
      assertEquals(1, backingIndexCount(client, stream), "only the write index is left");
      assertEquals(1, documentCount(client, stream), "the recent document is kept");
      assertTrue(
          new DataAssetsStreamLifecycle(client, searchInterface)
              .reconcile(stream, 30, now)
              .isEmpty(),
          "a second run has nothing left to do");
    } finally {
      client.rawSearchRequest("DELETE", "/_data_stream/" + stream, null);
      client.rawSearchRequest("DELETE", "/_index_template/" + stream, null);
      client.rawSearchRequest("DELETE", "/_component_template/" + stream + "-mapping", null);
    }
  }

  private static void write(SearchClient client, String stream, long timestamp) throws IOException {
    SearchClient.RawSearchResponse response =
        client.rawSearchRequest(
            "POST",
            "/" + stream + "/_doc?refresh=true",
            JsonUtils.pojoToJson(Map.of("@timestamp", timestamp)));
    assertTrue(response.statusCode() < 300, () -> "write failed: " + response.body());
  }

  private static int backingIndexCount(SearchClient client, String stream) throws IOException {
    return JsonUtils.readTree(
            client.rawSearchRequest("GET", "/_data_stream/" + stream, null).body())
        .path("data_streams")
        .path(0)
        .path("indices")
        .size();
  }

  private static long documentCount(SearchClient client, String stream) throws IOException {
    return JsonUtils.readTree(client.rawSearchRequest("GET", "/" + stream + "/_count", null).body())
        .path("count")
        .asLong();
  }

  private static DataInsightsSearchInterface searchInterface(SearchRepository repository) {
    return repository.getSearchType() == SearchType.OPENSEARCH
        ? new OpenSearchDataInsightsClient(
            repository.getSearchClient().getHighLevelClient(), repository.getClusterAlias())
        : new ElasticSearchDataInsightsClient(
            (Rest5Client) repository.getSearchClient().getLowLevelClient(),
            repository.getClusterAlias());
  }
}
