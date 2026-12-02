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
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Scope-bound read view over {@link SearchClient} that enforces a single non-null {@link
 * AccessScope}, canonical {@link PrivateSearchFields} reference validation, and optional
 * disabled-index guards across every search, aggregation, field/terms lookup, and Data Insight
 * read.
 */
public final class ScopedSearchClient {
  private final SearchClient delegate;
  private final AccessScope scope;
  private final Predicate<String> disabledIndexCheck;
  private final Supplier<Response> emptyResponseSupplier;

  public ScopedSearchClient(SearchClient delegate, AccessScope scope) {
    this(delegate, scope, index -> false, () -> Response.ok().build());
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
    return delegate.searchForExport(request, subject);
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
    return delegate.searchBySourceUrl(sourceUrl, scope.subjectOrNull());
  }

  public Response searchByField(
      String fieldName, String fieldValue, String index, Boolean deleted, int from, int size)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, index, fieldName);
    return delegate.searchByField(fieldName, fieldValue, index, deleted, from, size, subject);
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
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, index, fieldName);
    return delegate.searchByTerms(
        fieldName, fieldValues, index, deleted, from, size, sourceIncludes, trackTotalHits, scope);
  }

  public Response aggregate(AggregationRequest request) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, request);
    Response response;
    if (disabledIndexCheck.test(request.getIndex())) {
      response = emptyResponseSupplier.get();
    } else {
      response = delegate.aggregate(request, subject);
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
    SearchAggregation safeAggregation =
        PrivateSearchFields.withTopHitsSourceExcludes(subject, index, searchAggregation);
    return delegate.aggregate(query, index, safeAggregation, filter, subject);
  }

  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseQueryReference(subject, index, query);
    PrivateSearchFields.refuseReferences(subject, index, aggregationMetadata);
    SearchAggregation safeAggregation =
        PrivateSearchFields.withTopHitsSourceExcludes(subject, index, aggregationMetadata);
    return delegate.genericAggregation(query, index, safeAggregation, subject);
  }

  public Response getEntityTypeCounts(SearchRequest request, String index) throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseReferences(subject, index, request);
    return delegate.getEntityTypeCounts(request, index, subject);
  }

  public DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart diChart, long start, long end, boolean live) throws IOException {
    return delegate.buildDIChart(diChart, start, end, live, scope.subjectOrNull());
  }
}
