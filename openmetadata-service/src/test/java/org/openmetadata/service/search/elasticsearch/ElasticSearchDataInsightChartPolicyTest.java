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
package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.ShardStatistics;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.json.JsonData;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.SummaryCard;
import org.openmetadata.schema.dataInsight.custom.SummaryChartMetric;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.InResources;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;

/** A Data Insights chart on Elasticsearch reads the snapshot copy under the caller's policy. */
class ElasticSearchDataInsightChartPolicyTest {
  private static final RowPredicate DENY_UNOWNED_TABLES =
      RowPredicate.not(
          RowPredicate.and(
              new InResources(Set.of(Entity.TABLE)),
              RowPredicate.not(new OwnedBy(Set.of(UUID.randomUUID())))));

  private SearchRepository previousSearchRepository;

  @BeforeEach
  void setUp() {
    previousSearchRepository = Entity.getSearchRepository();
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getClusterAlias()).thenReturn("");
    when(searchRepository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    Entity.setSearchRepository(searchRepository);
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
  }

  @Test
  void aSnapshotChartCarriesTheCallersPolicyAsAFilter() {
    SearchRequest unrestricted = request();

    SearchRequest restricted =
        ElasticSearchDataInsightAggregatorManager.applyChartPolicy(
            unrestricted, restrictedPolicy());

    String query = restricted.query().toString();
    assertTrue(query.contains("filter"), query);
    assertTrue(query.contains("entityType.keyword"), query);
    assertTrue(query.contains("owners.id"), query);
    assertEquals(unrestricted.index(), restricted.index());
    assertEquals(unrestricted.size(), restricted.size());
    assertEquals(unrestricted.aggregations().keySet(), restricted.aggregations().keySet());
  }

  @Test
  void aSystemReadAddsNoFilter() {
    SearchRequest unrestricted = request();

    assertSame(
        unrestricted,
        ElasticSearchDataInsightAggregatorManager.applyChartPolicy(unrestricted, systemPolicy()));
  }

  @Test
  void aFilteredChartWithFailedShardsIsTemporarilyUnavailable() throws IOException {
    ElasticsearchClient client = mock(ElasticsearchClient.class);
    SearchResponse<JsonData> response = responseWithFailedShards(1);
    when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(response);
    ElasticSearchDataInsightAggregatorManager manager =
        new ElasticSearchDataInsightAggregatorManager(client);

    SearchException error =
        assertThrows(
            SearchException.class,
            () -> manager.executeBuildDIChart(snapshotChart(), restrictedPolicy()));

    assertEquals(503, error.getResponse().getStatus());
  }

  @Test
  void aFilteredChartThatTimedOutIsTemporarilyUnavailable() throws IOException {
    ElasticsearchClient client = mock(ElasticsearchClient.class);
    SearchResponse<JsonData> response = responseWithFailedShards(0);
    when(response.timedOut()).thenReturn(true);
    when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(response);
    ElasticSearchDataInsightAggregatorManager manager =
        new ElasticSearchDataInsightAggregatorManager(client);

    SearchException error =
        assertThrows(
            SearchException.class,
            () -> manager.executeBuildDIChart(snapshotChart(), restrictedPolicy()));

    assertEquals(503, error.getResponse().getStatus());
  }

  @Test
  void aSnapshotChartLeavesOutTheIndexesItsPolicyExcludes() {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES)
            .excluding(Set.of(".ds-di-data-assets-table-old"));
    ReadPolicy policy = new ReadPolicy(DENY_UNOWNED_TABLES, Set.of(), rewrite.exact(), rewrite);

    String query =
        ElasticSearchDataInsightAggregatorManager.applyChartPolicy(request(), policy)
            .query()
            .toString();

    assertTrue(query.contains("must_not"), query);
    assertTrue(query.contains(".ds-di-data-assets-table-old"), query);
  }

  @Test
  void anUnfilteredChartIsServedDespiteFailedShards() throws IOException {
    ElasticsearchClient client = mock(ElasticsearchClient.class);
    SearchResponse<JsonData> response = responseWithFailedShards(1);
    when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(response);
    ElasticSearchDataInsightAggregatorManager manager =
        new ElasticSearchDataInsightAggregatorManager(client);

    assertNotNull(manager.executeBuildDIChart(snapshotChart(), systemPolicy()));
  }

  @SuppressWarnings("unchecked")
  private static SearchResponse<JsonData> responseWithFailedShards(int failed) {
    SearchResponse<JsonData> response = mock(SearchResponse.class);
    when(response.shards())
        .thenReturn(ShardStatistics.of(s -> s.failed(failed).successful(0).total(failed)));
    return response;
  }

  private static ReadPolicy restrictedPolicy() {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES);
    return new ReadPolicy(DENY_UNOWNED_TABLES, Set.of(), rewrite.exact(), rewrite);
  }

  private static ReadPolicy systemPolicy() {
    return new ReadPolicy(
        RowPredicate.TRUE, Set.of(), true, DataInsightSnapshotPolicy.Rewrite.UNRESTRICTED);
  }

  private static ReadOperation.DataInsightChart snapshotChart() {
    DataInsightCustomChart chart =
        new DataInsightCustomChart()
            .withName("total_data_assets_summary_card")
            .withChartDetails(
                JsonUtils.getMap(
                    new SummaryCard()
                        .withMetrics(
                            List.of(
                                new SummaryChartMetric().withFormula("count(k='id.keyword')")))));
    return new ReadOperation.DataInsightChart(DataInsightChartQuery.of(chart, 0, 1, false));
  }

  private static SearchRequest request() {
    return SearchRequest.of(
        b ->
            b.index("di-data-assets-*")
                .size(0)
                .query(Query.of(q -> q.matchAll(m -> m)))
                .aggregations("count", a -> a.valueCount(v -> v.field("id.keyword"))));
  }
}
