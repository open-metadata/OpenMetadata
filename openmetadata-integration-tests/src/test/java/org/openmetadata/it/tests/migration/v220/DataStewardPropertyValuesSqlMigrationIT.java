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

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
 * Runs the 2.2.0 statement that appends the property-values rule to DataStewardPolicy against real
 * MySQL and PostgreSQL. The statement is read from the shipped {@code
 * postDataMigrationSQLScript.sql}, so the test fails if either dialect drifts from what upgrades
 * really run.
 */
@ExtendWith(ScratchDatabasePerTest.class)
class DataStewardPropertyValuesSqlMigrationIT {
  private static final String MYSQL_DIALECT = "mysql";
  private static final String RULE = "DataStewardPolicy-EditPropertyValuesRule";
  private static final String STEWARD_POLICY = "DataStewardPolicy";
  private static final String OTHER_POLICY = "DataConsumerPolicy";
  private static final String EDIT_RULE = "DataStewardPolicy-EditRule";

  static Stream<String> dialects() {
    return ScratchDatabasePerTest.laneDialect();
  }

  @ParameterizedTest
  @MethodSource("dialects")
  void appendsTheRuleToTheStewardPolicyOnly(final String dialect) {
    try (final Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      seed(handle, dialect);

      run(handle, dialect);

      final JsonNode steward = policy(handle, dialect, STEWARD_POLICY);
      assertEquals(List.of(EDIT_RULE, RULE), ruleNames(steward));
      final JsonNode rule = steward.path("rules").get(1);
      assertEquals("[\"glossaryTerm\"]", rule.path("resources").toString());
      assertEquals("[\"EditPropertyValues\"]", rule.path("operations").toString());
      assertEquals("allow", rule.path("effect").asText());
      assertEquals(
          List.of("DataConsumerPolicy-ViewRule"), ruleNames(policy(handle, dialect, OTHER_POLICY)));
    }
  }

  @ParameterizedTest
  @MethodSource("dialects")
  void aSecondRunAndAnInstallThatAlreadyHasTheRuleChangeNothing(final String dialect) {
    try (final Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      seed(handle, dialect);
      run(handle, dialect);
      final JsonNode afterFirstRun = policy(handle, dialect, STEWARD_POLICY);

      run(handle, dialect);

      assertEquals(afterFirstRun, policy(handle, dialect, STEWARD_POLICY));
      assertEquals(2, ruleNames(policy(handle, dialect, STEWARD_POLICY)).size());
    }
  }

  private static void seed(final Handle handle, final String dialect) {
    handle.execute("DROP TABLE IF EXISTS policy_entity");
    handle.execute(MYSQL_DIALECT.equals(dialect) ? MYSQL_TABLE : POSTGRES_TABLE);
    insert(handle, dialect, STEWARD_POLICY, EDIT_RULE);
    insert(handle, dialect, OTHER_POLICY, "DataConsumerPolicy-ViewRule");
  }

  private static void insert(
      final Handle handle, final String dialect, final String name, final String rule) {
    final String json =
        """
        {"id": "%s", "name": "%s", "rules": [{"name": "%s", "resources": ["all"], \
        "operations": ["ViewAll"], "effect": "allow"}]}"""
            .formatted(UUID.randomUUID(), name, rule);
    final String value = MYSQL_DIALECT.equals(dialect) ? ":json" : "CAST(:json AS JSONB)";
    handle
        .createUpdate("INSERT INTO policy_entity (json) VALUES (" + value + ")")
        .bind("json", json)
        .execute();
  }

  private static JsonNode policy(final Handle handle, final String dialect, final String name) {
    final String cast = "CAST(json AS " + (MYSQL_DIALECT.equals(dialect) ? "CHAR" : "TEXT") + ")";
    return JsonUtils.readTree(
        handle
            .createQuery("SELECT " + cast + " FROM policy_entity WHERE name = :name")
            .bind("name", name)
            .mapTo(String.class)
            .one());
  }

  private static List<String> ruleNames(final JsonNode policy) {
    final List<String> names = new ArrayList<>();
    policy.path("rules").forEach(rule -> names.add(rule.path("name").asText()));
    return names;
  }

  private static void run(final Handle handle, final String dialect) {
    final ConnectionType connectionType =
        MYSQL_DIALECT.equals(dialect) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
    final List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(dialect).toFile(), connectionType).stream()
            .filter(sql -> sql.contains(RULE))
            .toList();
    assertEquals(1, statements.size(), "Expected one " + RULE + " statement in " + dialect);
    statements.forEach(handle::execute);
  }

  private static Path migrationFile(final String dialect) {
    Path current = Path.of("").toAbsolutePath();
    while (current != null && !Files.isDirectory(current.resolve("bootstrap/sql/migrations"))) {
      current = current.getParent();
    }
    assertTrue(current != null, "Could not find the repository root");
    return current.resolve(
        "bootstrap/sql/migrations/native/2.2.0/%s/postDataMigrationSQLScript.sql"
            .formatted(dialect));
  }

  private static final String MYSQL_TABLE =
      """
      CREATE TABLE policy_entity (
        id VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.id') STORED NOT NULL,
        name VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.name') NOT NULL,
        json JSON NOT NULL,
        PRIMARY KEY (id))
      """;

  private static final String POSTGRES_TABLE =
      """
      CREATE TABLE policy_entity (
        id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED NOT NULL,
        name VARCHAR(256) GENERATED ALWAYS AS (json ->> 'name') STORED NOT NULL,
        json JSONB NOT NULL,
        PRIMARY KEY (id))
      """;
}
