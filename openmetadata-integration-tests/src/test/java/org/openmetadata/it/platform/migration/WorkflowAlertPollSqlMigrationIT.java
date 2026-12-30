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

package org.openmetadata.it.platform.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * The 2.2.0 statement that moves the workflow alert's shipped one-second poll to its 30-second
 * fallback (ADR:2026-12-27-the-workflow-alert-wakes-on-insert), on the lane's database. Each case
 * builds its own table on a scratch database and runs the statement twice.
 */
@ExtendWith(ScratchDatabasePerTest.class)
class WorkflowAlertPollSqlMigrationIT {
  private static final String MYSQL_DIALECT = "mysql";
  private static final String TABLE = "event_subscription_entity";
  private static final String WORKFLOW_ALERT = "WorkflowEventConsumer";
  private static final String OTHER_ALERT = "teamChannel";

  static Stream<String> dialects() {
    return ScratchDatabasePerTest.laneDialect();
  }

  @ParameterizedTest
  @MethodSource("dialects")
  void theShippedOneSecondPollBecomesThirtyAndOtherAlertsStayHoweverOftenItRuns(String dialect)
      throws IOException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTable(handle, dialect);
      insert(handle, dialect, WORKFLOW_ALERT, 1);
      insert(handle, dialect, OTHER_ALERT, 1);

      run(handle, dialect);
      Map<String, Integer> afterFirstRun = pollIntervalByName(handle, dialect);
      run(handle, dialect);

      assertEquals(Map.of(WORKFLOW_ALERT, 30, OTHER_ALERT, 1), afterFirstRun);
      assertEquals(
          Map.of(WORKFLOW_ALERT, 30, OTHER_ALERT, 1),
          pollIntervalByName(handle, dialect),
          "a second run changes nothing");
    }
  }

  @ParameterizedTest
  @MethodSource("dialects")
  void anIntervalSomeoneChoseStaysHoweverOftenItRuns(String dialect) throws IOException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTable(handle, dialect);
      insert(handle, dialect, WORKFLOW_ALERT, 45);

      run(handle, dialect);
      run(handle, dialect);

      assertEquals(Map.of(WORKFLOW_ALERT, 45), pollIntervalByName(handle, dialect));
    }
  }

  private static void createTable(Handle handle, String dialect) {
    handle.execute("DROP TABLE IF EXISTS " + TABLE);
    handle.execute(
        "CREATE TABLE " + TABLE + " (name VARCHAR(256) NOT NULL, json " + jsonType(dialect) + ")");
  }

  private static void insert(Handle handle, String dialect, String name, int pollInterval) {
    handle
        .createUpdate(
            "INSERT INTO "
                + TABLE
                + " (name, json) VALUES (:name, CAST(:json AS "
                + jsonType(dialect)
                + "))")
        .bind("name", name)
        .bind("json", "{\"name\": \"%s\", \"pollInterval\": %d}".formatted(name, pollInterval))
        .execute();
  }

  private static Map<String, Integer> pollIntervalByName(Handle handle, String dialect) {
    String textType = MYSQL_DIALECT.equals(dialect) ? "CHAR" : "TEXT";
    return handle
        .createQuery("SELECT CAST(json AS " + textType + ") FROM " + TABLE)
        .mapTo(String.class)
        .map(JsonUtils::readTree)
        .collect(
            Collectors.toMap(
                alert -> alert.path("name").asText(),
                alert -> alert.required("pollInterval").asInt()));
  }

  private static String jsonType(String dialect) {
    return MYSQL_DIALECT.equals(dialect) ? "JSON" : "JSONB";
  }

  // The file's statements end with a semicolon at the end of a line; comments are whole lines.
  private static void run(Handle handle, String dialect) throws IOException {
    List<String> statements =
        Arrays.stream(Files.readString(migrationFile(dialect)).split(";\\s*\\R"))
            .map(WorkflowAlertPollSqlMigrationIT::withoutCommentLines)
            .filter(sql -> sql.contains(TABLE))
            .toList();
    assertEquals(1, statements.size(), "Expected one " + TABLE + " statement in " + dialect);
    statements.forEach(handle::execute);
  }

  private static String withoutCommentLines(String chunk) {
    return chunk
        .lines()
        .filter(line -> !line.strip().startsWith("--"))
        .collect(Collectors.joining("\n"))
        .strip();
  }

  private static Path migrationFile(String dialect) {
    Path current = Path.of("").toAbsolutePath();
    while (current != null && !Files.isDirectory(current.resolve("bootstrap/sql/migrations"))) {
      current = current.getParent();
    }
    assertTrue(current != null, "Could not find the repository root");
    return current.resolve(
        "bootstrap/sql/migrations/native/2.2.0/%s/postDataMigrationSQLScript.sql"
            .formatted(dialect));
  }
}
