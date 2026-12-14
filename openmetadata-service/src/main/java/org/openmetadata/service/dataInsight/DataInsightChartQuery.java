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

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.LineChart;
import org.openmetadata.schema.dataInsight.custom.SummaryCard;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.DataInsightSystemChartRepository;

/**
 * Typed boundary representation of a Data Insight chart read: converts {@code chartDetails} once
 * and resolves the target search index inside Data Insights code rather than in search security.
 */
public record DataInsightChartQuery(
    DataInsightCustomChart chart, ChartSpec spec, String index, TimeRange range, boolean live) {

  private static final String TYPE_FIELD = "type";

  /** Inclusive start/end timestamp window for a Data Insight chart query. */
  public record TimeRange(long start, long end) {}

  /** Typed chart specification decoded once at the Data Insights boundary. */
  public sealed interface ChartSpec permits LineChartSpec, SummaryCardSpec, OtherSpec {}

  public record LineChartSpec(LineChart chart) implements ChartSpec {}

  public record SummaryCardSpec(SummaryCard card) implements ChartSpec {}

  public record OtherSpec(Object rawDetails) implements ChartSpec {}

  public DataInsightChartQuery {
    Objects.requireNonNull(chart, "chart");
    Objects.requireNonNull(spec, "spec");
    Objects.requireNonNull(index, "index");
    Objects.requireNonNull(range, "range");
  }

  public long start() {
    return range.start();
  }

  public long end() {
    return range.end();
  }

  /**
   * Refuses a request to any index but {@link #index()}: the caller's policy is chosen from that
   * index, so a request sent elsewhere would be filtered with the wrong rendering.
   */
  public void requireRequestIndex(List<String> requestIndexes) {
    if (!List.of(index).equals(requestIndexes)) {
      throw new IllegalStateException(
          "Chart '"
              + chart.getName()
              + "' was authorized for index '"
              + index
              + "' but its request reads "
              + requestIndexes);
    }
  }

  /** Builds a typed {@link DataInsightChartQuery} using the configured search index resolution. */
  public static DataInsightChartQuery of(
      DataInsightCustomChart chart, long start, long end, boolean live) {
    Objects.requireNonNull(chart, "chart");
    ChartSpec spec = decodeSpec(chart.getChartDetails());
    String index = resolveIndex(spec, live);
    return new DataInsightChartQuery(chart, spec, index, new TimeRange(start, end), live);
  }

  private static ChartSpec decodeSpec(Object details) {
    ChartSpec spec;
    if (details instanceof LineChart lineChart) {
      spec = new LineChartSpec(lineChart);
    } else if (details instanceof SummaryCard summaryCard) {
      spec = new SummaryCardSpec(summaryCard);
    } else if (details instanceof Map<?, ?> map && map.get(TYPE_FIELD) instanceof String type) {
      spec = decodeTypedMap(type, details);
    } else {
      spec = new OtherSpec(details);
    }
    return spec;
  }

  private static ChartSpec decodeTypedMap(String type, Object details) {
    ChartSpec spec;
    if (LineChart.Type.LINE_CHART.value().equals(type)) {
      spec = new LineChartSpec(JsonUtils.convertValue(details, LineChart.class));
    } else if (SummaryCard.Type.SUMMARY_CARD.value().equals(type)) {
      spec = new SummaryCardSpec(JsonUtils.convertValue(details, SummaryCard.class));
    } else {
      spec = new OtherSpec(details);
    }
    return spec;
  }

  private static String resolveIndex(ChartSpec spec, boolean live) {
    String configured =
        switch (spec) {
          case LineChartSpec line -> line.chart().getSearchIndex();
          case SummaryCardSpec ignored -> null;
          case OtherSpec ignored -> null;
        };
    return live
        ? DataInsightSystemChartRepository.getLiveSearchIndex(configured)
        : DataInsightSystemChartRepository.getDataInsightsSearchIndex();
  }
}
