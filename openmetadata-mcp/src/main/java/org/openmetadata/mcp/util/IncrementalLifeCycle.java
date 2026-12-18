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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.Incremental;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;

/**
 * Withholds a table's {@code lifeCycle.updated} when its service's metadata ingestion runs
 * incrementally. An incremental run reads only the tables whose definition changed, so a table
 * whose data changed but whose definition did not keeps the time from the last run that read it.
 * An out-of-date time reads as a real one, so it is withheld rather than returned with a warning.
 * Remove this once incremental runs refresh the time for every table.
 * ADR:2026-12-01-mcp-returns-and-filters-source-lifecycle-times
 */
@Slf4j
public final class IncrementalLifeCycle {

  public static final String NOTE_KEY = "lifeCycleNote";
  private static final String NOTE =
      "lifeCycle.updated is withheld for tables of these services: %s. Their metadata ingestion"
          + " runs incrementally and does not refresh it for tables whose data changed without a"
          + " structure change, so it can be out of date; a filter on"
          + " lifeCycle.updated.timestamp is not reliable for these tables either. Tell the user"
          + " their last data change time is not available yet. Do not answer with updatedAt"
          + " instead: that is when their metadata last changed in OpenMetadata.";
  private static final String RESULTS_KEY = "results";
  private static final String ENTITY_TYPE_KEY = "entityType";
  private static final String SERVICE_KEY = "service";
  private static final String LIFE_CYCLE_KEY = "lifeCycle";
  private static final String UPDATED_KEY = "updated";

  private IncrementalLifeCycle() {}

  /** Withholds the time from the table hits of incremental services, and says why. */
  public static void withholdFromSearch(
      Map<String, Object> response, Predicate<String> incremental) {
    List<Map<String, Object>> tables = tableHitsWithUpdated(response.get(RESULTS_KEY));
    Set<String> services = new TreeSet<>();
    tables.forEach(hit -> services.add((String) hit.get(SERVICE_KEY)));
    Set<String> lagging = lagging(services, incremental);
    tables.stream()
        .filter(hit -> lagging.contains((String) hit.get(SERVICE_KEY)))
        .forEach(IncrementalLifeCycle::dropUpdated);
    putNote(response, lagging);
  }

  /** Withholds the time from one table's details when its service extracts incrementally. */
  public static void withholdFromTable(
      Map<String, Object> details, String serviceFqn, Predicate<String> incremental) {
    if (serviceFqn != null && hasUpdated(details)) {
      Set<String> lagging = lagging(Set.of(serviceFqn), incremental);
      if (!lagging.isEmpty()) {
        dropUpdated(details);
      }
      putNote(details, lagging);
    }
  }

  /** Whether any active metadata ingestion of the database service runs incrementally. */
  public static boolean extractsIncrementally(String serviceFqn) {
    boolean incremental = false;
    try {
      DatabaseService service =
          Entity.getEntityByName(
              Entity.DATABASE_SERVICE, serviceFqn, "pipelines", Include.NON_DELETED);
      incremental =
          listOrEmpty(service.getPipelines()).stream()
              .map(ref -> Entity.<IngestionPipeline>getEntityOrNull(ref, "", Include.NON_DELETED))
              .filter(Objects::nonNull)
              .anyMatch(IncrementalLifeCycle::isIncrementalMetadataRun);
    } catch (EntityNotFoundException e) {
      // Not a database service, or deleted since the hit was indexed: nothing to withhold.
    }
    return incremental;
  }

  static boolean isIncrementalMetadataRun(IngestionPipeline pipeline) {
    return PipelineType.METADATA.equals(pipeline.getPipelineType())
        && !Boolean.FALSE.equals(pipeline.getEnabled())
        && incrementalEnabled(pipeline);
  }

  /** A config that no longer reads counts as not incremental, so it cannot fail every search. */
  private static boolean incrementalEnabled(IngestionPipeline pipeline) {
    boolean enabled = false;
    try {
      enabled =
          Optional.ofNullable(pipeline.getSourceConfig())
              .map(SourceConfig::getConfig)
              .map(
                  config ->
                      JsonUtils.convertValueLenient(config, DatabaseServiceMetadataPipeline.class))
              .map(DatabaseServiceMetadataPipeline::getIncremental)
              .map(Incremental::getEnabled)
              .orElse(false);
    } catch (IllegalArgumentException e) {
      LOG.warn(
          "Could not read the source config of pipeline {}: {}",
          pipeline.getFullyQualifiedName(),
          e.getMessage());
    }
    return enabled;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> tableHitsWithUpdated(Object results) {
    List<Map<String, Object>> tables = List.of();
    if (results instanceof List<?> hits) {
      tables =
          hits.stream()
              .filter(Map.class::isInstance)
              .map(hit -> (Map<String, Object>) hit)
              .filter(hit -> Entity.TABLE.equals(hit.get(ENTITY_TYPE_KEY)))
              .filter(hit -> hit.get(SERVICE_KEY) instanceof String)
              .filter(IncrementalLifeCycle::hasUpdated)
              .toList();
    }
    return tables;
  }

  private static Set<String> lagging(Set<String> services, Predicate<String> incremental) {
    Set<String> lagging = new TreeSet<>();
    services.stream().filter(incremental).forEach(lagging::add);
    return lagging;
  }

  /** Drops {@code updated}, and {@code lifeCycle} with it when nothing else is left. */
  private static void dropUpdated(Map<String, Object> asset) {
    if (asset.get(LIFE_CYCLE_KEY) instanceof Map<?, ?> lifeCycle) {
      lifeCycle.remove(UPDATED_KEY);
      if (lifeCycle.isEmpty()) {
        asset.remove(LIFE_CYCLE_KEY);
      }
    }
  }

  private static void putNote(Map<String, Object> target, Set<String> lagging) {
    if (!lagging.isEmpty()) {
      target.put(NOTE_KEY, String.format(NOTE, String.join(", ", lagging)));
    }
  }

  private static boolean hasUpdated(Map<?, ?> asset) {
    return asset.get(LIFE_CYCLE_KEY) instanceof Map<?, ?> lifeCycle
        && lifeCycle.get(UPDATED_KEY) != null;
  }
}
