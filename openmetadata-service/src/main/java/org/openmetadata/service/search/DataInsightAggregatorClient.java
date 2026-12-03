package org.openmetadata.service.search;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.dataInsight.DataInsightChartResult;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.entity.data.QueryCostSearchResult;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.security.listaccess.AccessScope;

/** Interface for Data Insight chart aggregations with explicit {@link AccessScope}. */
public interface DataInsightAggregatorClient {

  DataInsightCustomChartResultList buildDIChart(DataInsightChartQuery chartQuery, AccessScope scope)
      throws IOException;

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
