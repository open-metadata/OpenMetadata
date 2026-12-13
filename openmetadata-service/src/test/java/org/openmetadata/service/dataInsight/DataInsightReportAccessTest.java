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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.dataInsight.DataInsightChartResult.DataInsightChartType;
import org.openmetadata.schema.type.DataReportIndex;
import org.openmetadata.sdk.exception.SearchException;

/** Which Data Insights report charts a caller may read, and from which indexes. */
class DataInsightReportAccessTest {
  private static final String ENTITY_VIEWS =
      DataReportIndex.WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA_INDEX.value();

  @Test
  void aFilteredCallerIsRefusedEveryChartThatListsEntities() {
    for (DataInsightChartType chart :
        new DataInsightChartType[] {
          DataInsightChartType.MOST_VIEWED_ENTITIES,
          DataInsightChartType.MOST_ACTIVE_USERS,
          DataInsightChartType.UNUSED_ASSETS
        }) {
      SearchException refused =
          assertThrows(
              SearchException.class,
              () -> DataInsightReportAccess.requireReadable(chart, ENTITY_VIEWS, true));
      assertEquals(403, refused.getResponse().getStatus(), chart.value());
    }
  }

  @Test
  void aFilteredCallerReadsTheChartsThatCount() {
    assertDoesNotThrow(
        () ->
            DataInsightReportAccess.requireReadable(
                DataInsightChartType.PAGE_VIEWS_BY_ENTITIES, ENTITY_VIEWS, true));
    assertDoesNotThrow(
        () ->
            DataInsightReportAccess.requireReadable(
                DataInsightChartType.DAILY_ACTIVE_USERS,
                DataReportIndex.WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA_INDEX.value(),
                true));
  }

  @Test
  void anUnfilteredCallerReadsEveryChart() {
    for (DataInsightChartType chart : DataInsightChartType.values()) {
      assertDoesNotThrow(
          () -> DataInsightReportAccess.requireReadable(chart, ENTITY_VIEWS, false), chart.value());
    }
  }

  @Test
  void anIndexOutsideTheReportIndexesIsABadRequest() {
    for (String index : new String[] {"table_search_index", "*", "di-data-assets-*", ""}) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              DataInsightReportAccess.requireReadable(
                  DataInsightChartType.DAILY_ACTIVE_USERS, index, false),
          index);
    }
  }
}
