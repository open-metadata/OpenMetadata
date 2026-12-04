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
  private final MeterRegistry meterRegistry;

  SearchGateway(
      SearchEngine engine, ReadPolicyFactory policies, DisabledIndexGuard disabledIndexes) {
    this(engine, policies, disabledIndexes, Metrics.globalRegistry);
  }

  SearchGateway(
      SearchEngine engine,
      ReadPolicyFactory policies,
      DisabledIndexGuard disabledIndexes,
      MeterRegistry meterRegistry) {
    this.engine = Objects.requireNonNull(engine, "engine");
    this.policies = Objects.requireNonNull(policies, "policies");
    this.disabledIndexes = Objects.requireNonNull(disabledIndexes, "disabledIndexes");
    this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry");
  }

  /** Single execution funnel for every scoped search read operation. */
  public <R> R execute(ReadOperation<R> operation, AccessScope scope) throws IOException {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(scope, "scope");
    ReadPolicy policy =
        policies.forRead(
            scope, operation.index(), operation.memoryStatuses(), operation.pinnedMemoryAnchors());
    requireExactWhenNeeded(operation, policy);
    refuseHiddenValueReads(operation, policy);
    recordRead(scope, operation);
    return disabledIndexes.isDisabled(operation.index())
        ? engine.empty(operation)
        : engine.execute(operation, policy);
  }

  public Response search(SearchRequest request, AccessScope scope) throws IOException {
    return execute(new ReadOperation.Search(request), scope);
  }

  public SearchResultListMapper searchForExport(SearchRequest request, AccessScope scope)
      throws IOException {
    return execute(new ReadOperation.SearchForExport(request), scope);
  }

  public Response previewSearch(
      SearchRequest request, SearchSettings searchSettings, AccessScope scope) throws IOException {
    return execute(new ReadOperation.PreviewSearch(request, searchSettings), scope);
  }

  public Response searchBySourceUrl(String sourceUrl, AccessScope scope) throws IOException {
    return execute(new ReadOperation.SourceUrlLookup(sourceUrl), scope);
  }

  public Response searchByField(ReadOperation.FieldLookup lookup, AccessScope scope)
      throws IOException {
    return execute(lookup, scope);
  }

  public Response searchByTerms(ReadOperation.TermsLookup lookup, AccessScope scope)
      throws IOException {
    return execute(lookup, scope);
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
    return execute(new ReadOperation.Aggregate(request), scope);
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

  private void requireExactWhenNeeded(ReadOperation<?> operation, ReadPolicy policy) {
    if (operation.needsExactRows() && !policy.exact()) {
      throw new SearchException(
          "Cannot compute exact results for "
              + operation.getClass().getSimpleName()
              + " on index '"
              + operation.index()
              + "' because the caller's access policy is approximated",
          Response.Status.FORBIDDEN);
    }
  }

  private static void refuseHiddenValueReads(ReadOperation<?> operation, ReadPolicy policy) {
    if (operation.valueReads().reveals(policy.hiddenFields())) {
      throw new SearchException(
          "Fields "
              + policy.hiddenFields()
              + " of index '"
              + operation.index()
              + "' can be searched but not sorted, aggregated or scripted on by this caller",
          Response.Status.FORBIDDEN);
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
