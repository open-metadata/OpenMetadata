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

import java.io.IOException;
import java.util.Objects;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchEngine;

/** Elasticsearch adapter for the {@link SearchEngine} port with exhaustive operation dispatch. */
final class ElasticSearchEngine implements SearchEngine {
  private final ElasticSearchSearchManager searchManager;
  private final ElasticSearchAggregationManager aggregationManager;
  private final ElasticSearchDataInsightAggregatorManager dataInsightManager;

  ElasticSearchEngine(
      ElasticSearchSearchManager searchManager,
      ElasticSearchAggregationManager aggregationManager,
      ElasticSearchDataInsightAggregatorManager dataInsightManager) {
    this.searchManager = Objects.requireNonNull(searchManager, "searchManager");
    this.aggregationManager = Objects.requireNonNull(aggregationManager, "aggregationManager");
    this.dataInsightManager = Objects.requireNonNull(dataInsightManager, "dataInsightManager");
  }

  @Override
  @SuppressWarnings("unchecked")
  public <R> R execute(ReadOperation<R> operation, ReadPolicy policy) throws IOException {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(policy, "policy");
    Object result =
        switch (operation) {
          case ReadOperation.Search op -> searchManager.executeSearch(op, policy);
          case ReadOperation.SearchForExport op -> searchManager.executeSearchForExport(op, policy);
          case ReadOperation.PreviewSearch op -> searchManager.executePreviewSearch(op, policy);
          case ReadOperation.SourceUrlLookup op -> searchManager.executeSearchBySourceUrl(
              op, policy);
          case ReadOperation.FieldLookup op -> searchManager.executeSearchByField(op, policy);
          case ReadOperation.TermsLookup op -> searchManager.executeSearchByTerms(op, policy);
          case ReadOperation.OffsetPage op -> searchManager.executeListWithOffset(op, policy);
          case ReadOperation.DeepPage op -> searchManager.executeListWithDeepPagination(op, policy);
          case ReadOperation.Aggregate op -> aggregationManager.executeAggregate(op, policy);
          case ReadOperation.RawAggregate op -> aggregationManager.executeRawAggregate(op, policy);
          case ReadOperation.GenericAggregate op -> aggregationManager.executeGenericAggregate(
              op, policy);
          case ReadOperation.CountByType op -> aggregationManager.executeCountByType(op, policy);
          case ReadOperation.DataInsightChart op -> dataInsightManager.executeBuildDIChart(
              op, policy);
        };
    return (R) result;
  }
}
