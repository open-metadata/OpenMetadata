package org.openmetadata.service.migration.utils.v212;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.utils.JsonUtils;

class DashboardChartLineageBackfillTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"source\":\"DashboardLineage\"}",
        "{\"source\":\"DashboardLineage\",\"createdAt\":1,\"updatedBy\":\"ingestion-bot\"}",
        "{\"source\":\"DashboardLineage\",\"sqlQuery\":null,\"columnsLineage\":[]}"
      })
  void anEdgeWithOnlyTheStageSourceIsAdopted(String json) {
    assertTrue(DashboardChartLineageBackfill.isStageEdge(JsonUtils.readTree(json)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"source\":\"DashboardLineage\",\"sqlQuery\":\"select 1\"}",
        "{\"source\":\"DashboardLineage\",\"pipeline\":{\"id\":\"p\",\"type\":\"pipeline\"}}",
        "{\"source\":\"DashboardLineage\",\"columnsLineage\":[{\"toColumn\":\"c\"}]}",
        "{\"source\":\"Manual\"}",
        "{\"source\":\"DashboardChartLineage\"}",
        "null"
      })
  void anEdgeAnotherWriterDrewIsKept(String json) {
    assertFalse(DashboardChartLineageBackfill.isStageEdge(JsonUtils.readTree(json)));
  }
}
