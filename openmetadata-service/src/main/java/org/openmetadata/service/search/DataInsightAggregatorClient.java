package org.openmetadata.service.search;

import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.openmetadata.schema.dataInsight.DataInsightChartResult;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.entity.data.QueryCostSearchResult;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

public interface DataInsightAggregatorClient {

  /** @deprecated Prefer {@link SearchClient#forScope}. */
  @Deprecated
  default DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart diChart, long start, long end, boolean live) throws IOException {
    return null;
  }

  /** @deprecated Prefer {@link SearchClient#forScope}. */
  @Deprecated
  default DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart diChart, long start, long end) throws IOException {
    return buildDIChart(diChart, start, end, false);
  }

  /**
   * The chart as {@code caller} may see it: a live chart aggregates the search documents the
   * caller's search access policies allow (ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads).
   * Defaults to failing closed with HTTP 503 unless {@code caller} is a verified admin so neither a
   * non-admin nor an accidental null variable can slip through unfiltered on a custom backend.
   */
  default DataInsightCustomChartResultList buildDIChart(
      DataInsightCustomChart diChart, long start, long end, boolean live, SubjectContext caller)
      throws IOException {
    if (caller == null || !caller.isAdmin()) {
      throw new ServiceUnavailableException(
          getClass().getSimpleName() + " does not support scoped buildDIChart; refuse fail-closed");
    }
    return buildDIChart(diChart, start, end, live);
  }

  /** Scope-bearing overload of {@link #buildDIChart(DataInsightCustomChart, long, long, boolean)}. */
  default DataInsightCustomChartResultList buildDIChartScoped(
      DataInsightCustomChart diChart, long start, long end, boolean live, AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    return scope.isSystem()
        ? buildDIChart(diChart, start, end, live)
        : buildDIChart(diChart, start, end, live, scope.subjectOrNull());
  }

  default List<Map<String, String>> fetchDIChartFields() {
    return null;
  }

  Response listDataInsightChartResult(
      Long startTs,
      Long endTs,
      String tier,
      String team,
      DataInsightChartResult.DataInsightChartType dataInsightChartName,
      Integer size,
      Integer from,
      String queryFilter,
      String dataReportIndex)
      throws IOException;

  QueryCostSearchResult getQueryCostRecords(String serviceName) throws IOException;
}
