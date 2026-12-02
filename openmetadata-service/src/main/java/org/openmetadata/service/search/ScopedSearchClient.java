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

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Scope-bound read view over {@link SearchClient} that enforces a single non-null {@link
 * AccessScope}, canonical {@link PrivateSearchFields} reference validation, and the disabled
 * column-index guard uniformly across every search, aggregation, pagination, field/terms lookup,
 * and Data Insight read.
 */
public final class ScopedSearchClient {
  private final SearchClient delegate;
  private final AccessScope scope;
  private final Predicate<String> disabledIndexCheck;
  private final Supplier<Response> emptyResponseSupplier;

  public ScopedSearchClient(SearchClient delegate, AccessScope scope) {
    this(
        delegate,
        scope,
        ScopedSearchClient::defaultDisabledIndexCheck,
        SearchRepository::emptySearchResponse);
  }

  ScopedSearchClient(
      SearchClient delegate,
      AccessScope scope,
      Predicate<String> disabledIndexCheck,
      Supplier<Response> emptyResponseSupplier) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.scope = Objects.requireNonNull(scope, "scope");
    this.disabledIndexCheck = Objects.requireNonNull(disabledIndexCheck, "disabledIndexCheck");
    this.emptyResponseSupplier =
        Objects.requireNonNull(emptyResponseSupplier, "emptyResponseSupplier");
  }

  private static boolean defaultDisabledIndexCheck(String index) {
    SearchRepository repository = Entity.getSearchRepository();
    return repository != null && repository.targetsDisabledColumnIndex(index);
  }

  public AccessScope scope() {
    return scope;
  }

  public Response search(SearchRequest request) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, request);
    Response response;
    if (disabledIndexCheck.test(request.getIndex())) {
      response = emptyResponseSupplier.get();
    } else {
      response = delegate.search(request, subject);
    }
    return response;
  }

  public SearchResultListMapper searchForExport(SearchRequest request) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, request);
    SearchResultListMapper result;
    if (disabledIndexCheck.test(request.getIndex())) {
      result = new SearchResultListMapper(List.of(), 0L);
    } else {
      result = delegate.searchForExport(request, subject);
    }
    return result;
  }

  public Response previewSearch(SearchRequest request, SearchSettings searchSettings)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, request);
    Response response;
    if (disabledIndexCheck.test(request.getIndex())) {
      response = emptyResponseSupplier.get();
    } else {
      response = delegate.previewSearch(request, subject, searchSettings);
    }
    return response;
  }

  public Response searchBySourceUrl(String sourceUrl) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, "all", "sourceUrl");
    return delegate.searchBySourceUrl(sourceUrl, subject);
  }

  public Response searchByField(
      String fieldName, String fieldValue, String index, Boolean deleted, int from, int size)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, index, fieldName);
    Response response;
    if (disabledIndexCheck.test(index)) {
      response = emptyResponseSupplier.get();
    } else {
      response = delegate.searchByField(fieldName, fieldValue, index, deleted, from, size, subject);
    }
    return response;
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
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, index, fieldName);
    if (requiredExistsField != null) {
      PrivateSearchFields.refuseFieldReference(subject, index, requiredExistsField);
    }
    Response response;
    if (disabledIndexCheck.test(index)) {
      response = emptyResponseSupplier.get();
    } else {
      response =
          delegate.searchByFieldWithOptions(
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
    return response;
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
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, index, fieldName);
    Response response;
    if (disabledIndexCheck.test(index)) {
      response = emptyResponseSupplier.get();
    } else {
      response =
          delegate.searchByTerms(
              fieldName,
              fieldValues,
              index,
              deleted,
              from,
              size,
              sourceIncludes,
              trackTotalHits,
              scope);
    }
    return response;
  }

  public SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString)
      throws IOException {
    return listWithOffset(
        filter,
        limit,
        offset,
        index,
        searchSortFilter,
        q,
        queryString,
        ContextMemorySearchVisibility.SEARCHABLE_STATUSES);
  }

  public SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      List<ContextMemoryStatus> memoryStatuses)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseQueryReference(subject, index, q);
    PrivateSearchFields.refuseQueryReference(subject, index, queryString);
    PrivateSearchFields.refuseQueryReference(subject, index, filter);
    if (searchSortFilter != null) {
      PrivateSearchFields.refuseFieldReference(subject, index, searchSortFilter.getSortField());
      PrivateSearchFields.refuseFieldReference(subject, index, searchSortFilter.getThenSortField());
    }
    SearchResultListMapper result;
    if (disabledIndexCheck.test(index)) {
      result = new SearchResultListMapper(List.of(), 0L);
    } else {
      result =
          delegate.listWithOffset(
              filter,
              limit,
              offset,
              index,
              searchSortFilter,
              q,
              queryString,
              subject,
              memoryStatuses);
    }
    return result;
  }

  public SearchResultListMapper listWithDeepPagination(
      String index,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseQueryReference(subject, index, query);
    PrivateSearchFields.refuseQueryReference(subject, index, filter);
    if (fields != null) {
      for (String field : fields) {
        PrivateSearchFields.refuseFieldReference(subject, index, field);
      }
    }
    if (searchSortFilter != null) {
      PrivateSearchFields.refuseFieldReference(subject, index, searchSortFilter.getSortField());
      PrivateSearchFields.refuseFieldReference(subject, index, searchSortFilter.getThenSortField());
    }
    SearchResultListMapper result;
    if (disabledIndexCheck.test(index)) {
      result = new SearchResultListMapper(List.of(), 0L);
    } else {
      result =
          delegate.listWithDeepPagination(
              index, query, filter, fields, searchSortFilter, size, searchAfter, scope);
    }
    return result;
  }

  public Response aggregate(AggregationRequest request) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, request);
    Response response;
    if (disabledIndexCheck.test(request.getIndex())) {
      response = emptyResponseSupplier.get();
    } else {
      response = delegate.aggregateScoped(request, scope);
    }
    return response;
  }

  public JsonObject aggregate(
      String query, String index, SearchAggregation searchAggregation, String filter)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseQueryReference(subject, index, query);
    PrivateSearchFields.refuseQueryReference(subject, index, filter);
    PrivateSearchFields.refuseReferences(subject, index, searchAggregation);
    JsonObject result;
    if (disabledIndexCheck.test(index)) {
      result = Json.createObjectBuilder().build();
    } else {
      SearchAggregation safeAggregation =
          PrivateSearchFields.withTopHitsSourceExcludes(subject, index, searchAggregation);
      result = delegate.aggregateScoped(query, index, safeAggregation, filter, scope);
    }
    return result;
  }

  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseQueryReference(subject, index, query);
    PrivateSearchFields.refuseReferences(subject, index, aggregationMetadata);
    DataQualityReport result;
    if (disabledIndexCheck.test(index)) {
      result = new DataQualityReport().withData(List.of());
    } else {
      SearchAggregation safeAggregation =
          PrivateSearchFields.withTopHitsSourceExcludes(subject, index, aggregationMetadata);
      result = delegate.genericAggregation(query, index, safeAggregation, subject);
    }
    return result;
  }

  public Response getEntityTypeCounts(SearchRequest request, String index) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, index, request);
    Response response;
    if (disabledIndexCheck.test(index)) {
      response = emptyResponseSupplier.get();
    } else {
      response = delegate.getEntityTypeCountsScoped(request, index, scope);
    }
    return response;
  }

  public DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart diChart, long start, long end, boolean live) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, diChart, live);
    DataInsightCustomChartResultList result;
    if (disabledIndexCheck.test(PrivateSearchFields.resolveChartIndex(diChart, live))) {
      result = new DataInsightCustomChartResultList().withResults(List.of());
    } else {
      result = delegate.buildDIChartScoped(diChart, start, end, live, scope);
    }
    return result;
  }
}
