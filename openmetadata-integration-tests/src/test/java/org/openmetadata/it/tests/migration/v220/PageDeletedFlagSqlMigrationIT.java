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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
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
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * Runs the shipped 2.2.0 statement that marks the pages stored before pages could be archived as
 * live. Without it lists that leave out archived pages would leave those out too.
 */
@ExtendWith(ScratchDatabasePerTest.class)
class PageDeletedFlagSqlMigrationIT {
  private static final String MYSQL_DIALECT = "mysql";
  private static final String TABLE = "knowledge_center";
  private static final Map<String, Boolean> DELETED_AFTER =
      Map.of("old", false, "live", false, "archived", true);

  static Stream<String> dialects() {
    return ScratchDatabasePerTest.laneDialect();
  }

  @ParameterizedTest
  @MethodSource("dialects")
  void onlyAPageThatSaysNothingBecomesLiveHoweverOftenItRuns(String dialect) {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      String jsonType = MYSQL_DIALECT.equals(dialect) ? "JSON" : "JSONB";
      handle.execute("DROP TABLE IF EXISTS " + TABLE);
      handle.execute("CREATE TABLE " + TABLE + " (json " + jsonType + " NOT NULL)");
      insert(handle, jsonType, "{\"name\": \"old\"}");
      insert(handle, jsonType, "{\"name\": \"live\", \"deleted\": false}");
      insert(handle, jsonType, "{\"name\": \"archived\", \"deleted\": true}");

      run(handle, dialect);
      Map<String, Boolean> afterFirstRun = deletedByName(handle, dialect);
      run(handle, dialect);

      assertEquals(DELETED_AFTER, afterFirstRun);
      assertEquals(DELETED_AFTER, deletedByName(handle, dialect));
    }
  }

  private static void insert(Handle handle, String jsonType, String json) {
    handle
        .createUpdate("INSERT INTO " + TABLE + " (json) VALUES (CAST(:json AS " + jsonType + "))")
        .bind("json", json)
        .execute();
  }

  private static Map<String, Boolean> deletedByName(Handle handle, String dialect) {
    String textType = MYSQL_DIALECT.equals(dialect) ? "CHAR" : "TEXT";
    return handle
        .createQuery("SELECT CAST(json AS " + textType + ") FROM " + TABLE)
        .mapTo(String.class)
        .map(JsonUtils::readTree)
        .collect(
            Collectors.toMap(
                page -> page.path("name").asText(), page -> page.required("deleted").asBoolean()));
  }

  private static void run(Handle handle, String dialect) {
    ConnectionType connectionType =
        MYSQL_DIALECT.equals(dialect) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
    List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(dialect).toFile(), connectionType).stream()
            .filter(sql -> sql.contains(TABLE))
            .toList();
    assertEquals(1, statements.size(), "Expected one " + TABLE + " statement in " + dialect);
    statements.forEach(handle::execute);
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
