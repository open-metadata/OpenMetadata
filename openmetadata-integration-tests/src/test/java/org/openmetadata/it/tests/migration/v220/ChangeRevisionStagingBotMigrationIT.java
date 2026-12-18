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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

@ExtendWith(ScratchDatabasePerTest.class)
class ChangeRevisionStagingBotMigrationIT {
  static Stream<String> dialects() {
    return ScratchDatabasePerTest.laneDialect();
  }

  @ParameterizedTest
  @MethodSource("dialects")
  void addsNullableAttributionAndPreservesRevisionsOnRerun(final String dialect) {
    final boolean mysql = "mysql".equals(dialect);
    final String jsonType = mysql ? "JSON" : "JSONB";
    final String castType = mysql ? "CHAR" : "TEXT";
    final String legacyJson = "{\"createdBy\":\"requester\"}";
    final List<String> statements = migrationStatements(dialect, mysql);
    try (final Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      handle.execute(
          "CREATE TABLE change_revision (id VARCHAR(36) PRIMARY KEY, json " + jsonType + ")");
      handle.execute(
          "INSERT INTO change_revision (id, json) VALUES ('legacy', '" + legacyJson + "')");

      statements.forEach(handle::execute);
      assertNull(readBot(handle));
      handle.execute("UPDATE change_revision SET stagingBot = 'fixture-bot' WHERE id = 'legacy'");
      statements.forEach(handle::execute);

      assertEquals("fixture-bot", readBot(handle));
      final String storedJson =
          handle
              .createQuery("SELECT CAST(json AS " + castType + ") FROM change_revision")
              .mapTo(String.class)
              .one();
      assertEquals(JsonUtils.readTree(legacyJson), JsonUtils.readTree(storedJson));
    }
  }

  private static String readBot(final Handle handle) {
    return handle.createQuery("SELECT stagingBot FROM change_revision").mapTo(String.class).one();
  }

  private static List<String> migrationStatements(final String dialect, final boolean mysql) {
    Path root = Path.of("").toAbsolutePath();
    while (root != null && !Files.isDirectory(root.resolve("bootstrap/sql/migrations"))) {
      root = root.getParent();
    }
    assertTrue(root != null, "Could not find the repository root");
    final Path migration =
        root.resolve(
            "bootstrap/sql/migrations/native/2.2.0/%s/schemaChanges.sql".formatted(dialect));
    final List<String> statements =
        MigrationFile.parseSQLFile(
                migration.toFile(), mysql ? ConnectionType.MYSQL : ConnectionType.POSTGRES)
            .stream()
            .filter(
                sql ->
                    sql.contains("change_revision_staging_bot")
                        || sql.toLowerCase(Locale.ROOT)
                            .contains(
                                "alter table change_revision add column if not exists stagingbot"))
            .toList();
    assertEquals(mysql ? 4 : 1, statements.size());
    return statements;
  }
}
