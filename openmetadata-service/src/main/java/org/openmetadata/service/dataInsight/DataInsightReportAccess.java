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
package org.openmetadata.service.dataInsight;

import jakarta.ws.rs.core.Response;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import org.openmetadata.schema.dataInsight.DataInsightChartResult.DataInsightChartType;
import org.openmetadata.schema.type.DataReportIndex;
import org.openmetadata.sdk.exception.SearchException;

/**
 * Which reads of the Data Insights report indexes ({@code GET
 * /v1/analytics/dataInsights/charts/aggregate}) a caller may make. These reports are not filtered
 * by the caller's search policy, so a caller whose search reads are filtered gets only the charts
 * that count; the charts that list individual assets or users are refused
 * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 */
public final class DataInsightReportAccess {
  /** Charts whose rows name individual entities: assets with their owners, or users. */
  private static final Set<DataInsightChartType> ENTITY_LEVEL_CHARTS =
      EnumSet.of(
          DataInsightChartType.MOST_VIEWED_ENTITIES,
          DataInsightChartType.MOST_ACTIVE_USERS,
          DataInsightChartType.UNUSED_ASSETS);

  private DataInsightReportAccess() {}

  /**
   * Refuses a report index outside {@link DataReportIndex} (400) and, for a caller whose search
   * reads are filtered, a chart that lists entities (403).
   */
  public static void requireReadable(
      DataInsightChartType chart, String dataReportIndex, boolean filtered) {
    if (!isReportIndex(dataReportIndex)) {
      throw new IllegalArgumentException(
          "dataReportIndex must be one of "
              + Arrays.stream(DataReportIndex.values()).map(DataReportIndex::value).toList());
    }
    if (filtered && ENTITY_LEVEL_CHARTS.contains(chart)) {
      throw SearchException.withStatus(
          Response.Status.FORBIDDEN,
          "Chart '"
              + chart.value()
              + "' lists individual entities and is not filtered by search access control");
    }
  }

  private static boolean isReportIndex(String dataReportIndex) {
    return Arrays.stream(DataReportIndex.values())
        .anyMatch(index -> index.value().equals(dataReportIndex));
  }
}
