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
package org.openmetadata.it.tests.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.ReindexScheduleMigration;

/** The 2.2.0 step against real rows: shipped weekly reindexes are retired, other schedules stay. */
@ExtendWith(ScratchDatabasePerTest.class)
class ReindexScheduleMigrationIT {
  private static final String MYSQL = "mysql";
  private static final String SEARCH_INDEXING = "SearchIndexingApplication";
  private static final String RDF_INDEXING = "RdfIndexApp";
  private static final String OTHER_APP = "DataInsightsApplication";
  private static final String OPERATOR_CRON = "0 3 * * *";

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void onlyShippedWeeklySchedulesAreRetired(final String dialect) throws IOException {
    final String createApps = createInstalledApps(dialect);
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              handle.execute(createApps);
              insertApp(handle, dialect, SEARCH_INDEXING, "30 0 * * 0");
              insertApp(handle, dialect, RDF_INDEXING, OPERATOR_CRON);
              insertApp(handle, dialect, OTHER_APP, "30 0 * * 0");

              ReindexScheduleMigration.migrate(handle, connectionType(dialect));

              final JsonNode retired = schedule(handle, SEARCH_INDEXING);
              assertEquals("None", retired.path("scheduleTimeline").asText());
              assertEquals(1, retired.size(), "the shipped cron goes with the schedule");
              assertEquals(
                  OPERATOR_CRON, schedule(handle, RDF_INDEXING).path("cronExpression").asText());
              assertEquals(
                  "30 0 * * 0", schedule(handle, OTHER_APP).path("cronExpression").asText());
            });
  }

  private static ConnectionType connectionType(final String dialect) {
    return MYSQL.equals(dialect) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
  }

  private static String createInstalledApps(final String dialect) throws IOException {
    final String ddl =
        Files.readString(
            Path.of("..", "bootstrap", "sql", "migrations", "native", "1.2.0")
                .resolve(dialect)
                .resolve("schemaChanges.sql"));
    final int start = ddl.indexOf("CREATE TABLE IF NOT EXISTS installed_apps (");
    return ddl.substring(start, ddl.indexOf(';', start));
  }

  private static void insertApp(
      final Handle handle, final String dialect, final String name, final String cron) {
    final String json =
        """
        {"id":"%s","name":"%s","updatedAt":1,"updatedBy":"admin",
         "appSchedule":{"scheduleTimeline":"Custom","cronExpression":"%s"}}
        """
            .formatted(UUID.randomUUID(), name, cron);
    final String value = MYSQL.equals(dialect) ? "?" : "CAST(? AS JSONB)";
    handle.execute(
        "INSERT INTO installed_apps (nameHash, json) VALUES (MD5(?), " + value + ")", name, json);
  }

  private static JsonNode schedule(final Handle handle, final String name) {
    final String json =
        handle
            .createQuery("SELECT json FROM installed_apps WHERE name = :name")
            .bind("name", name)
            .mapTo(String.class)
            .one();
    return JsonUtils.readTree(json).path("appSchedule");
  }
}
