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
package org.openmetadata.service.search;

import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Scope-bound read view over {@link SearchClient} that enforces a single non-null {@link
 * AccessScope} across every search, aggregation, field/terms lookup, and Data Insight read without
 * requiring callers to thread {@code SubjectContext} per method or risk passing {@code null}.
 */
public final class ScopedSearchClient {
  private final SearchClient delegate;
  private final AccessScope scope;

  public ScopedSearchClient(SearchClient delegate, AccessScope scope) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.scope = Objects.requireNonNull(scope, "scope");
  }

  public AccessScope scope() {
    return scope;
  }

  public Response search(SearchRequest request) throws IOException {
    return delegate.search(request, scope.subjectOrNull());
  }

  public SearchResultListMapper searchForExport(SearchRequest request) throws IOException {
    return delegate.searchForExport(request, scope.subjectOrNull());
  }

  public Response previewSearch(SearchRequest request, SearchSettings searchSettings)
      throws IOException {
    return delegate.previewSearch(request, scope.subjectOrNull(), searchSettings);
  }

  public Response searchBySourceUrl(String sourceUrl) throws IOException {
    return delegate.searchBySourceUrl(sourceUrl, scope.subjectOrNull());
  }

  public Response searchByField(
      String fieldName, String fieldValue, String index, Boolean deleted, int from, int size)
      throws IOException {
    return delegate.searchByField(
        fieldName, fieldValue, index, deleted, from, size, scope.subjectOrNull());
  }

  public Response searchByFieldWithOptions(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      String requiredExistsField,
      boolean trackTotalHits)
      throws IOException {
    return delegate.searchByFieldWithOptions(
        fieldName,
        fieldValue,
        index,
        deleted,
        from,
        size,
        sourceIncludes,
        requiredExistsField,
        trackTotalHits,
        scope);
  }

  public Response searchByTerms(
      String fieldName,
      List<String> fieldValues,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits)
      throws IOException {
    return delegate.searchByTerms(
        fieldName, fieldValues, index, deleted, from, size, sourceIncludes, trackTotalHits, scope);
  }

  public Response aggregate(AggregationRequest request) throws IOException {
    return delegate.aggregate(request, scope.subjectOrNull());
  }

  public JsonObject aggregate(
      String query, String index, SearchAggregation searchAggregation, String filter)
      throws IOException {
    return delegate.aggregate(query, index, searchAggregation, filter, scope.subjectOrNull());
  }

  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata) throws IOException {
    return delegate.genericAggregation(query, index, aggregationMetadata, scope.subjectOrNull());
  }

  public Response getEntityTypeCounts(SearchRequest request, String index) throws IOException {
    return delegate.getEntityTypeCounts(request, index, scope.subjectOrNull());
  }

  public DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart diChart, long start, long end, boolean live) throws IOException {
    return delegate.buildDIChart(diChart, start, end, live, scope.subjectOrNull());
  }
}
