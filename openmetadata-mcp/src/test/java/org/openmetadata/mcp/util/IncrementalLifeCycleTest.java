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

package org.openmetadata.mcp.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.SourceConfig;

class IncrementalLifeCycleTest {

  @Test
  void onlyAnActiveIncrementalMetadataRunCounts() {
    assertTrue(IncrementalLifeCycle.isIncrementalMetadataRun(pipeline(true, true)));
    assertFalse(IncrementalLifeCycle.isIncrementalMetadataRun(pipeline(true, false)));
    assertFalse(IncrementalLifeCycle.isIncrementalMetadataRun(pipeline(false, true)));
    assertFalse(
        IncrementalLifeCycle.isIncrementalMetadataRun(
            pipeline(true, true).withPipelineType(PipelineType.USAGE)));
    assertFalse(
        IncrementalLifeCycle.isIncrementalMetadataRun(
            pipeline(true, true)
                .withSourceConfig(
                    new SourceConfig()
                        .withConfig(
                            Map.of("type", "NotAType", "incremental", Map.of("enabled", true))))));
  }

  @Test
  void searchWithholdsTheTimeOnlyFromTablesOfIncrementalServices() {
    Map<String, Object> bq = hit("table", "bq", true);
    Map<String, Object> snow = hit("table", "snow", true);
    Map<String, Object> looker = hit("dashboard", "looker", true);
    Map<String, Object> response = new HashMap<>(Map.of("results", List.of(bq, snow, looker)));

    IncrementalLifeCycle.withholdFromSearch(response, service -> !service.equals("snow"));

    assertThat(lifeCycle(bq)).doesNotContainKey("updated").containsKey("created");
    assertThat(lifeCycle(snow)).containsKey("updated");
    assertThat(lifeCycle(looker)).containsKey("updated");
    assertThat((String) response.get(IncrementalLifeCycle.NOTE_KEY))
        .contains("services: bq.")
        .doesNotContain("snow", "looker");

    Map<String, Object> fullRunsOnly =
        new HashMap<>(Map.of("results", List.of(hit("table", "bq", true))));
    IncrementalLifeCycle.withholdFromSearch(fullRunsOnly, service -> false);
    assertFalse(fullRunsOnly.containsKey(IncrementalLifeCycle.NOTE_KEY));
  }

  @Test
  void tableDetailsLoseTheUpdatedTimeAndAnEmptyLifeCycle() {
    Map<String, Object> details =
        new HashMap<>(
            Map.of("lifeCycle", new HashMap<>(Map.of("updated", Map.of("timestamp", 2L)))));

    IncrementalLifeCycle.withholdFromTable(details, "bq", service -> true);

    assertFalse(details.containsKey("lifeCycle"));
    assertThat((String) details.get(IncrementalLifeCycle.NOTE_KEY)).contains("services: bq.");
  }

  /** The config as a stored pipeline returns it: a map, not the typed class. */
  private static IngestionPipeline pipeline(boolean incremental, boolean enabled) {
    Map<String, Object> config =
        Map.of("type", "DatabaseMetadata", "incremental", Map.of("enabled", incremental));
    return new IngestionPipeline()
        .withPipelineType(PipelineType.METADATA)
        .withEnabled(enabled)
        .withSourceConfig(new SourceConfig().withConfig(config));
  }

  private static Map<String, Object> hit(String entityType, String service, boolean updated) {
    Map<String, Object> lifeCycle = new HashMap<>(Map.of("created", Map.of("timestamp", 1L)));
    if (updated) {
      lifeCycle.put("updated", Map.of("timestamp", 2L));
    }
    return new HashMap<>(
        Map.of("entityType", entityType, "service", service, "lifeCycle", lifeCycle));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> lifeCycle(Map<String, Object> hit) {
    return (Map<String, Object>) hit.get("lifeCycle");
  }
}
