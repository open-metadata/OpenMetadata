package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * MCP finds stale assets with a range on lifeCycle.updated.timestamp. An index that leaves it
 * unmapped matches nothing, and one that maps it dynamically as a long fails that shard while the
 * search still answers 200, so every index gets the timestamps as dates.
 * ADR:2026-12-01-mcp-returns-and-filters-source-lifecycle-times
 */
class LifeCycleIndexMappingTest {
  private static final List<String> STAGES = List.of("created", "updated", "accessed");

  private static JsonNode lifeCycleOf(String mapping) {
    return JsonUtils.readTree(LifeCycleIndexMapping.withDateTimestamps(mapping))
        .at("/mappings/properties/lifeCycle");
  }

  private static void assertDateTimestamps(JsonNode lifeCycle) {
    STAGES.forEach(
        stage ->
            assertEquals(
                "date",
                lifeCycle.at("/properties/" + stage + "/properties/timestamp/type").asText(),
                stage));
  }

  @Test
  void anIndexWithoutLifeCycleGetsItUnindexedExceptTheTimestamps() {
    JsonNode lifeCycle =
        lifeCycleOf("{\"mappings\":{\"properties\":{\"name\":{\"type\":\"keyword\"}}}}");

    assertDateTimestamps(lifeCycle);
    assertEquals(
        "false",
        lifeCycle.path("dynamic").asText(),
        "accessedBy and accessedByAProcess stay out of the index");
  }

  @Test
  void aDeclaredLifeCycleKeepsItsSettingsAndGainsTheTimestamps() {
    JsonNode lifeCycle =
        lifeCycleOf(
            "{\"mappings\":{\"properties\":{\"lifeCycle\":{\"type\":\"object\","
                + "\"properties\":{\"created\":{\"properties\":{\"timestamp\":"
                + "{\"type\":\"date\",\"format\":\"epoch_millis\"}}}}}}}}");

    assertDateTimestamps(lifeCycle);
    assertTrue(lifeCycle.path("dynamic").isMissingNode(), "a file's own settings are kept");
    assertEquals(
        "epoch_millis",
        lifeCycle.at("/properties/created/properties/timestamp/format").asText(),
        "a declared timestamp is not overwritten");
  }
}
