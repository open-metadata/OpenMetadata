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
package org.openmetadata.service.migration.utils.v220;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.DataMigrationStep;

/**
 * Search and the RDF graph stay in step through live writes and their scheduled repairs, so the
 * weekly full reindexes the Search Indexing and RDF Knowledge Graph Indexing applications shipped
 * with are retired: installs still on a shipped schedule are moved to on-demand runs. A schedule an
 * operator chose is kept.
 */
@Slf4j
public final class ReindexScheduleMigration {
  public static final String STEP_NAME = "retireShippedWeeklyReindexes";

  /** Each reindex application and the weekly cron it shipped with. */
  static final Map<String, String> SHIPPED_WEEKLY_CRONS =
      Map.of(
          "SearchIndexingApplication", "30 0 * * 0",
          "RdfIndexApp", "0 0 * * 6");

  private static final String APP_SCHEDULE = "appSchedule";
  private static final String SCHEDULE_TIMELINE = "scheduleTimeline";
  private static final String CRON_EXPRESSION = "cronExpression";
  private static final String CUSTOM = "Custom";
  private static final String NONE = "None";

  private static final String SELECT_APP = "SELECT json FROM installed_apps WHERE name = :name";
  private static final String UPDATE_APP_MYSQL =
      "UPDATE installed_apps SET json = :json WHERE name = :name";
  private static final String UPDATE_APP_POSTGRES =
      "UPDATE installed_apps SET json = CAST(:json AS JSONB) WHERE name = :name";

  private ReindexScheduleMigration() {}

  /** A failure leaves the schedules for the next run of this version and continues the upgrade. */
  public static void retireOnce(
      final MigrationDAO migrationDAO,
      final String version,
      final Handle handle,
      final ConnectionType connectionType) {
    try {
      DataMigrationStep.runOnce(
          migrationDAO, version, STEP_NAME, () -> migrate(handle, connectionType));
    } catch (RuntimeException e) {
      LOG.error("Could not retire the weekly reindex schedules; continuing the upgrade", e);
    }
  }

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    SHIPPED_WEEKLY_CRONS.forEach(
        (name, shippedCron) -> retireIfShipped(handle, connectionType, name, shippedCron));
  }

  private static void retireIfShipped(
      final Handle handle,
      final ConnectionType connectionType,
      final String name,
      final String shippedCron) {
    final Optional<String> stored =
        handle.createQuery(SELECT_APP).bind("name", name).mapTo(String.class).findOne();
    if (stored.isPresent()
        && JsonUtils.readTree(stored.get()) instanceof ObjectNode application
        && retireShippedSchedule(application, shippedCron)) {
      handle
          .createUpdate(
              connectionType == ConnectionType.MYSQL ? UPDATE_APP_MYSQL : UPDATE_APP_POSTGRES)
          .bind("name", name)
          .bind("json", application.toString())
          .execute();
      LOG.info("Moved {} from its shipped weekly schedule to on-demand runs", name);
    }
  }

  static boolean retireShippedSchedule(final ObjectNode application, final String shippedCron) {
    final JsonNode schedule = application.path(APP_SCHEDULE);
    final boolean shipped =
        CUSTOM.equals(schedule.path(SCHEDULE_TIMELINE).asText())
            && shippedCron.equals(schedule.path(CRON_EXPRESSION).asText());
    if (shipped) {
      application.putObject(APP_SCHEDULE).put(SCHEDULE_TIMELINE, NONE);
    }
    return shipped;
  }
}
