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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.FieldValue;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.json.JsonData;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchSortFilter;

class ElasticSearchSearchAfterFieldValueTest {

  @Test
  void toFieldValuePreservesNullAndPrimitiveTypes() {
    assertTrue(ElasticSearchSearchManager.toFieldValue(null).isNull());
    assertSame(FieldValue.NULL, ElasticSearchSearchManager.toFieldValue(FieldValue.NULL));

    FieldValue boolValue = ElasticSearchSearchManager.toFieldValue(true);
    assertTrue(boolValue.isBoolean());
    assertTrue(boolValue.booleanValue());

    FieldValue intValue = ElasticSearchSearchManager.toFieldValue(42);
    assertTrue(intValue.isLong());
    assertEquals(42L, intValue.longValue());

    FieldValue longValue = ElasticSearchSearchManager.toFieldValue(9_000_000_000L);
    assertTrue(longValue.isLong());
    assertEquals(9_000_000_000L, longValue.longValue());

    FieldValue doubleValue = ElasticSearchSearchManager.toFieldValue(3.5);
    assertTrue(doubleValue.isDouble());
    assertEquals(3.5, doubleValue.doubleValue());

    FieldValue stringValue = ElasticSearchSearchManager.toFieldValue("entity-id");
    assertTrue(stringValue.isString());
    assertEquals("entity-id", stringValue.stringValue());
  }

  @Test
  void requestBuilderStringSearchAfterRoundTripsNullAsFieldValueNull() {
    ElasticSearchRequestBuilder builder =
        new ElasticSearchRequestBuilder()
            .contextMemoryVisibilityResolved()
            .auditReportVisibilityResolved()
            .searchAfter(Arrays.asList("id-1", null, "name-1"));

    assertEquals(Arrays.asList("id-1", null, "name-1"), builder.searchAfter());

    SearchRequest built = builder.build("dataAsset");
    assertEquals(3, built.searchAfter().size());
    assertEquals("id-1", built.searchAfter().get(0).stringValue());
    assertTrue(built.searchAfter().get(1).isNull());
    assertEquals("name-1", built.searchAfter().get(2).stringValue());
  }

  @Test
  void applySearchAfterWiresFieldValueNullAndTypedEntriesIntoRequestBuilder() {
    ElasticSearchRequestBuilder builder =
        new ElasticSearchRequestBuilder()
            .contextMemoryVisibilityResolved()
            .auditReportVisibilityResolved();

    ElasticSearchSearchManager.applySearchAfter(builder, Arrays.asList("id-1", null, 7L));

    SearchRequest built = builder.build("dataAsset");
    assertEquals(3, built.searchAfter().size());
    assertEquals("id-1", built.searchAfter().get(0).stringValue());
    assertTrue(built.searchAfter().get(1).isNull());
    assertEquals(7L, built.searchAfter().get(2).longValue());
  }

  @Test
  void executeListWithDeepPaginationPreservesNullAndTypedSearchAfterCursor() throws Exception {
    ElasticsearchClient client = mock(ElasticsearchClient.class);
    AtomicReference<SearchRequest> captured = new AtomicReference<>();
    SearchResponse<JsonData> emptyResponse =
        SearchResponse.of(
            response ->
                response
                    .took(1L)
                    .timedOut(false)
                    .shards(shards -> shards.total(1).successful(1).skipped(0).failed(0))
                    .hits(hits -> hits.hits(List.of())));
    when(client.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            call -> {
              captured.set(call.getArgument(0));
              return emptyResponse;
            });
    ElasticSearchSearchManager manager = new ElasticSearchSearchManager(client, null, "", null);
    ReadOperation.DeepPage page =
        new ReadOperation.DeepPage(
            "dataAsset",
            null,
            null,
            null,
            new ReadOperation.DeepSpec(
                new SearchSortFilter("id.keyword", "asc", null, null),
                new ReadOperation.Cursor(25, new Object[] {"id-1", null, 42L})));

    manager.executeListWithDeepPagination(page, ReadPolicy.UNRESTRICTED);

    List<FieldValue> searchAfter = captured.get().searchAfter();
    assertEquals(3, searchAfter.size());
    assertEquals("id-1", searchAfter.get(0).stringValue());
    assertTrue(searchAfter.get(1).isNull());
    assertEquals(42L, searchAfter.get(2).longValue());
  }
}
