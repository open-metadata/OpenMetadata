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

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.search.security.ContextMemorySearchEvidence;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Single read gateway enforcing {@link AccessScope} policy compilation, exactness checks for counts
 * and aggregations, read-time system-scope metrics, and disabled-index short-circuiting before
 * delegating to {@link SearchEngine}.
 */
@Slf4j
public final class SearchGateway {
  public static final String SYSTEM_READ_METRIC = "search.access_scope.system";
  private static final String REASON_TAG = "reason";
  private static final String OPERATION_TAG = "operation";

  private final SearchEngine engine;
  private final ReadPolicyFactory policies;
  private final DisabledIndexGuard disabledIndexes;
  private final ContextMemorySearchEvidence memoryEvidence;
  private final MeterRegistry meterRegistry;

  SearchGateway(
      SearchEngine engine,
      ReadPolicyFactory policies,
      DisabledIndexGuard disabledIndexes,
      ContextMemorySearchEvidence memoryEvidence) {
    this(engine, policies, disabledIndexes, memoryEvidence, Metrics.globalRegistry);
  }

  SearchGateway(
      SearchEngine engine,
      ReadPolicyFactory policies,
      DisabledIndexGuard disabledIndexes,
      ContextMemorySearchEvidence memoryEvidence,
      MeterRegistry meterRegistry) {
    this.engine = Objects.requireNonNull(engine, "engine");
    this.policies = Objects.requireNonNull(policies, "policies");
    this.disabledIndexes = Objects.requireNonNull(disabledIndexes, "disabledIndexes");
    this.memoryEvidence = Objects.requireNonNull(memoryEvidence, "memoryEvidence");
    this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry");
  }

  /** Single execution funnel for every scoped search read operation. */
  public <R> R execute(ReadOperation<R> operation, AccessScope scope) throws IOException {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(scope, "scope");
    ReadPolicy policy = readablePolicy(operation, scope);
    recordRead(scope, operation);
    return disabledIndexes.isDisabled(operation.index())
        ? engine.empty(operation)
        : engine.execute(operation, policy);
  }

  /**
   * Refuses, as {@link #execute} would, a read this caller may not run, without running it. For a
   * caller that accepts the request now and runs it later, as an export job does.
   */
  public void requireReadable(ReadOperation<?> operation, AccessScope scope) {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(scope, "scope");
    readablePolicy(operation, scope);
  }

  private ReadPolicy readablePolicy(ReadOperation<?> operation, AccessScope scope) {
    ReadPolicy policy = policies.forRead(scope, operation);
    requireExactWhenNeeded(operation, policy);
    refuseHiddenValueReads(operation, policy);
    return policy;
  }

  public Response search(SearchRequest request, AccessScope scope) throws IOException {
    return execute(new ReadOperation.Search(request), scope);
  }

  public Response search(
      SearchRequest request, AccessScope scope, SearchAccessDecision searchAccessDecision)
      throws IOException {
    return execute(new ReadOperation.Search(request, searchAccessDecision), scope);
  }

  public SearchResultListMapper searchForExport(SearchRequest request, AccessScope scope)
      throws IOException {
    return execute(new ReadOperation.SearchForExport(request), scope);
  }

  public Response previewSearch(
      SearchRequest request, SearchSettings searchSettings, AccessScope scope) throws IOException {
    return executeForHits(new ReadOperation.PreviewSearch(request, searchSettings), scope);
  }

  public Response searchBySourceUrl(String sourceUrl, AccessScope scope) throws IOException {
    return executeForHits(new ReadOperation.SourceUrlLookup(sourceUrl), scope);
  }

  public Response searchByField(ReadOperation.FieldLookup lookup, AccessScope scope)
      throws IOException {
    return executeForHits(lookup, scope);
  }

  public Response searchByField(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      AccessScope scope)
      throws IOException {
    return searchByField(
        new ReadOperation.FieldLookup(
            fieldName,
            fieldValue,
            index,
            new ReadOperation.Page(from, size),
            ReadOperation.FieldOptions.simple(deleted)),
        scope);
  }

  public Response searchByTerms(ReadOperation.TermsLookup lookup, AccessScope scope)
      throws IOException {
    return executeForHits(lookup, scope);
  }

  public SearchResultListMapper listWithOffset(ReadOperation.OffsetPage page, AccessScope scope)
      throws IOException {
    return execute(page, scope);
  }

  public SearchResultListMapper listWithDeepPagination(
      ReadOperation.DeepPage page, AccessScope scope) throws IOException {
    return execute(page, scope);
  }

  public Response aggregate(AggregationRequest request, AccessScope scope) throws IOException {
    return executeForHits(new ReadOperation.Aggregate(request), scope);
  }

  private Response executeForHits(ReadOperation<Response> operation, AccessScope scope)
      throws IOException {
    return memoryEvidence.redact(execute(operation, scope), scope.subjectOrNull());
  }

  public JsonObject aggregate(
      String query, String index, SearchAggregation aggregation, String filter, AccessScope scope)
      throws IOException {
    return execute(new ReadOperation.RawAggregate(query, index, aggregation, filter), scope);
  }

  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregation, AccessScope scope)
      throws IOException {
    return execute(new ReadOperation.GenericAggregate(query, index, aggregation), scope);
  }

  public Response countByType(SearchRequest request, String index, AccessScope scope)
      throws IOException {
    return execute(new ReadOperation.CountByType(request, index), scope);
  }

  public DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart chart, long start, long end, boolean live, AccessScope scope)
      throws IOException {
    return execute(
        new ReadOperation.DataInsightChart(DataInsightChartQuery.of(chart, start, end, live)),
        scope);
  }

  /** Whether a read in {@code scope} is filtered by the caller's search policy. */
  public boolean filtersRows(AccessScope scope) {
    return policies.filtersRows(scope);
  }

  private void requireExactWhenNeeded(ReadOperation<?> operation, ReadPolicy policy) {
    if (operation.needsExactRows() && !policy.exact()) {
      throw SearchException.withStatus(
          Response.Status.FORBIDDEN,
          "Cannot compute exact results for "
              + operation.getClass().getSimpleName()
              + " on index '"
              + operation.index()
              + "' because the caller's access policy is approximated");
    }
  }

  private static void refuseHiddenValueReads(ReadOperation<?> operation, ReadPolicy policy) {
    if (operation.valueReads().reveals(policy.hiddenFields())) {
      throw SearchException.withStatus(
          Response.Status.FORBIDDEN,
          "Fields "
              + policy.hiddenFields()
              + " of index '"
              + operation.index()
              + "' can be searched but not sorted, aggregated or scripted on by this caller");
    }
  }

  private void recordRead(AccessScope scope, ReadOperation<?> operation) {
    if (scope instanceof AccessScope.System system) {
      String reason = system.reason().name();
      String opName = operation.getClass().getSimpleName();
      meterRegistry
          .counter(SYSTEM_READ_METRIC, REASON_TAG, reason, OPERATION_TAG, opName)
          .increment();
      LOG.debug(
          "Executing AccessScope.System read reason={} operation={} index={}",
          reason,
          opName,
          operation.index());
    }
  }
}
