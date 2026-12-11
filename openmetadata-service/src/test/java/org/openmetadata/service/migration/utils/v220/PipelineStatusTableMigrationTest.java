package org.openmetadata.service.migration.utils.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class PipelineStatusTableMigrationTest {

  @Test
  void aMovedRunGetsItsEarliestTaskStart() {
    JsonNode moved =
        moved(
            """
            {"timestamp":1000,"executionStatus":"Failed","taskStatus":[
              {"name":"load","startTime":9000},{"name":"extract","startTime":5000},
              {"name":"queued"},{"name":"bad","startTime":-1}]}
            """);

    assertEquals(5000L, moved.get("startTime").asLong());
    assertEquals(1000L, moved.get("timestamp").asLong());
  }

  @Test
  void aSentStartTimeIsKept() {
    assertEquals(
        4500L,
        moved("{\"timestamp\":1000,\"startTime\":4500,\"taskStatus\":[{\"startTime\":5000}]}")
            .get("startTime")
            .asLong());
  }

  @Test
  void aRunNoTaskOfWhichStartedMovesWithoutAStartTime() {
    assertFalse(moved("{\"timestamp\":1000,\"startTime\":0,\"taskStatus\":[{}]}").has("startTime"));
    assertFalse(moved("{\"timestamp\":1000,\"startTime\":null}").has("startTime"));
  }

  private static JsonNode moved(String stored) {
    return JsonUtils.readTree(PipelineStatusTableMigration.withStartTime(stored));
  }
}
