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

package org.openmetadata.service.migration.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * An upgrade runs each version's Java data migration before the SQL of later versions, and the
 * platform code it calls reads tables those later versions create. The earlier version's SQL
 * creates them too (e.g. 2.0.5 creates custom_property_reference, which 2.1.0 introduced). A
 * database already past the earlier version gets them from the later one instead, so both copies
 * must define the same table
 * (ADR:2026-12-24-tables-an-older-data-migration-reads-are-created-in-its-own-sql).
 */
class TablesReadByDataMigrationsTest {

  private static final Pattern LEADING_COMMENTS = Pattern.compile("^(\\s*--[^\\n]*\\n)+");

  @ParameterizedTest(name = "{0} creates {2} as {1} does on {3}")
  @MethodSource("tablesCreatedEarly")
  void theEarlierSqlCreatesTheTablesExactlyAsTheLaterDoes(
      String earlier, String later, List<String> tables, ConnectionType dialect) {
    List<String> createdEarlier = statementsOn(tables, statements(earlier, dialect));
    List<String> createdLater = statementsOn(tables, statements(later, dialect));

    assertFalse(createdLater.isEmpty(), later + " no longer creates " + tables);
    assertEquals(createdLater, createdEarlier);
  }

  private static Stream<Arguments> tablesCreatedEarly() {
    return Stream.of(ConnectionType.values())
        .flatMap(
            dialect ->
                Stream.of(
                    Arguments.of(
                        "2.0.0",
                        "2.1.0",
                        List.of(
                            "test_case_incident",
                            "metric_group_entity",
                            "change_request",
                            "custom_property_reference"),
                        dialect),
                    Arguments.of("2.0.5", "2.1.0", List.of("custom_property_reference"), dialect),
                    Arguments.of(
                        "2.0.5", "2.1.2", List.of("pipeline_status_time_series"), dialect)));
  }

  private static List<String> statementsOn(List<String> tables, List<String> statements) {
    return statements.stream().filter(statement -> isOnATable(tables, statement)).toList();
  }

  private static boolean isOnATable(List<String> tables, String statement) {
    return tables.stream()
        .anyMatch(
            table ->
                Pattern.compile(
                        "^CREATE (TABLE IF NOT EXISTS|(UNIQUE )?INDEX IF NOT EXISTS \\S+\\s+ON) "
                            + table
                            + " \\(")
                    .matcher(statement)
                    .find());
  }

  private static List<String> statements(String version, ConnectionType dialect) {
    Path file =
        repositoryRoot()
            .resolve("bootstrap/sql/migrations/native")
            .resolve(version)
            .resolve(dialect == ConnectionType.MYSQL ? "mysql" : "postgres")
            .resolve("schemaChanges.sql");
    return MigrationFile.parseSQLFile(file.toFile(), dialect).stream()
        .map(TablesReadByDataMigrationsTest::withoutLeadingComments)
        .toList();
  }

  // The parser keeps the comment lines that precede a statement, and the two files comment
  // differently.
  private static String withoutLeadingComments(String statement) {
    return LEADING_COMMENTS.matcher(statement).replaceFirst("").strip();
  }

  private static Path repositoryRoot() {
    Path current = Path.of("").toAbsolutePath();
    while (current != null && !Files.isDirectory(current.resolve("bootstrap/sql/migrations"))) {
      current = current.getParent();
    }
    if (current == null) {
      throw new IllegalStateException("Unable to locate the OpenMetadata repository root");
    }
    return current;
  }
}
