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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedStatement;
import org.openmetadata.service.ontology.sql.TypedValues;

/**
 * Sends the strings of {@code ontology/sql-value-cases.json} to the database this suite runs on,
 * written as the engine family of that database writes them, and reads back what the engine made
 * of each one. A string that comes back changed, or a statement that fails, means that the engine
 * read part of a value as SQL.
 */
class OntologySqlLiteralIT {
  private static final String CHARACTER_TYPE = "VARCHAR";
  private static final Column TEXT = column(ColumnDataType.VARCHAR);
  private static final String SERVER_MODE = "SET SESSION sql_mode = DEFAULT";
  private static final String NO_BACKSLASH_ESCAPES =
      "SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'";

  private static SqlEngineFamily family() {
    return TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL
        ? SqlEngineFamily.MYSQL
        : SqlEngineFamily.POSTGRES;
  }

  /**
   * The session settings under which the family promises the same characters back. Postgres reads a
   * backslash in an ordinary string as an escape only when {@code standard_conforming_strings} is
   * off, and the family writes one text for both settings.
   */
  private static List<String> sessionsThatReadTheSameCharacters() {
    return family() == SqlEngineFamily.MYSQL
        ? List.of(SERVER_MODE)
        : List.of("SET standard_conforming_strings = on", "SET standard_conforming_strings = off");
  }

  /** Every string that a case gives as a row filter value, a member of a list or a part of a key. */
  static Stream<Arguments> strings() {
    return writtenForThisFamily().stream()
        .filter(json -> List.of("rowFilterValue", "keyValue").contains(json.get("path").asText()))
        .flatMap(OntologySqlLiteralIT::stringsOf);
  }

  static Stream<Arguments> searches() {
    return writtenForThisFamily().stream()
        .filter(json -> "searchText".equals(json.get("path").asText()))
        .map(json -> Arguments.of(json.get("id").asText(), json.get("input").asText()));
  }

  private static List<JsonNode> writtenForThisFamily() {
    final String family = family().name().toLowerCase(Locale.ROOT);
    return OntologySqlValueCases.withOutcome("rendered").stream()
        .filter(json -> family.equals(json.get("engineFamily").asText()))
        .toList();
  }

  /**
   * A case gives one data type for a value or for a list, and one data type per part for a key.
   * Only a string for a character column is written as a string.
   */
  private static Stream<Arguments> stringsOf(final JsonNode json) {
    final JsonNode input = json.get("input");
    final String[] types = json.get("columnType").asText().split(",");
    final List<Arguments> strings = new ArrayList<>();
    for (int member = 0; member < Math.max(1, input.size()); member++) {
      final JsonNode value = input.isArray() ? input.get(member) : input;
      final String type = types[Math.min(member, types.length - 1)];
      if (value.isTextual() && CHARACTER_TYPE.equals(type)) {
        strings.add(Arguments.of(json.get("id").asText(), value.asText()));
      }
    }
    return strings.stream();
  }

  @Test
  void theCasesGiveThisDatabaseItsStringsAndItsSearches() {
    assertEquals(31, strings().count());
    assertEquals(9, searches().count());
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("strings")
  void theEngineReadsBackEachStringAsItArrived(final String caseId, final String text)
      throws SQLException {
    final String select = sent(sql -> sql.sql("SELECT ").value(TypedValues.value(TEXT, text)));

    try (Handle handle = TestSuiteBootstrap.getJdbi().open();
        Statement statement = unescaped(handle)) {
      for (final String session : sessionsThatReadTheSameCharacters()) {
        statement.execute(session);

        assertEquals(List.of(text), onlyRow(statement, select), session);
      }
    }
  }

  /**
   * MySQL with {@code NO_BACKSLASH_ESCAPES} reads the doubled backslash that the family writes as
   * two backslashes. The value that comes back is then another value, and it is still one value:
   * no part of it ended the string.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("strings")
  void mysqlWithoutBackslashEscapesKeepsEachStringInsideItsQuotes(
      final String caseId, final String text) throws SQLException {
    assumeTrue(family() == SqlEngineFamily.MYSQL, "Only MySQL has this mode");
    final String select = sent(sql -> sql.sql("SELECT ").value(TypedValues.value(TEXT, text)));

    try (Handle handle = TestSuiteBootstrap.getJdbi().open();
        Statement statement = unescaped(handle)) {
      statement.execute(NO_BACKSLASH_ESCAPES);

      assertEquals(List.of(text.replace("\\", "\\\\")), onlyRow(statement, select));
    }
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("searches")
  void aSearchFindsItsOwnTextAndNoTextThatOnlyAWildcardWouldMatch(
      final String caseId, final String text) throws SQLException {
    final String withPlainCharacters = text.replace('%', 'a').replace('_', 'b');
    final String itself = like(text, text);
    final String another = like(withPlainCharacters, text);

    try (Handle handle = TestSuiteBootstrap.getJdbi().open();
        Statement statement = unescaped(handle)) {
      for (final String session : sessionsThatReadTheSameCharacters()) {
        statement.execute(session);

        assertTrue(matches(statement, itself), session);
        if (!withPlainCharacters.equals(text)) {
          assertFalse(matches(statement, another), session);
        }
      }
    }
  }

  /**
   * The pattern of a search is a string too. With {@code NO_BACKSLASH_ESCAPES} it comes back with
   * each backslash doubled, and it is still one string.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("searches")
  void mysqlWithoutBackslashEscapesKeepsEachPatternInsideItsQuotes(
      final String caseId, final String text) throws SQLException {
    assumeTrue(family() == SqlEngineFamily.MYSQL, "Only MySQL has this mode");
    final String select =
        sent(sql -> sql.sql("SELECT ").contains(TypedValues.searchText(TEXT, text)));

    try (Handle handle = TestSuiteBootstrap.getJdbi().open();
        Statement statement = unescaped(handle)) {
      statement.execute(SERVER_MODE);
      final String pattern = onlyRow(statement, select).getFirst();
      statement.execute(NO_BACKSLASH_ESCAPES);

      assertEquals(List.of(pattern.replace("\\", "\\\\")), onlyRow(statement, select));
    }
  }

  @Test
  void theEngineReadsATimeOfDayAsTheTimeItWasGiven() throws SQLException {
    final String time = "23:59:58.123456";
    final String select =
        sent(sql -> sql.sql("SELECT ").value(TypedValues.value(column(ColumnDataType.TIME), time)));

    try (Handle handle = TestSuiteBootstrap.getJdbi().open();
        Statement statement = unescaped(handle);
        ResultSet rows = statement.executeQuery(select)) {
      assertTrue(rows.next(), select);
      assertEquals(LocalTime.parse(time), rows.getObject(1, LocalTime.class));
    }
  }

  private static Column column(final ColumnDataType type) {
    return new Column().withName("c").withDataType(type);
  }

  /** {@code SELECT <candidate> LIKE <the pattern that searches for text>}. */
  private static String like(final String candidate, final String text) {
    return sent(
        sql ->
            sql.sql("SELECT ")
                .value(TypedValues.value(TEXT, candidate))
                .sql(" LIKE ")
                .contains(TypedValues.searchText(TEXT, text)));
  }

  /**
   * The finished text as it reaches a driver. The reader of {@code :name} parameters has turned
   * each {@code \:} back into a colon by then.
   */
  private static String sent(final Consumer<TypedStatement.Builder> parts) {
    final TypedStatement.Builder sql = TypedStatement.builder();
    parts.accept(sql);
    return family().inline(sql.build()).replace("\\:", ":");
  }

  /** A statement that the driver sends as it is, with no JDBC escape syntax read out of it. */
  private static Statement unescaped(final Handle handle) throws SQLException {
    final Statement statement = handle.getConnection().createStatement();
    statement.setEscapeProcessing(false);
    return statement;
  }

  private static List<String> onlyRow(final Statement statement, final String select)
      throws SQLException {
    try (ResultSet rows = statement.executeQuery(select)) {
      assertTrue(rows.next(), select);
      final List<String> row = new ArrayList<>();
      for (int column = 1; column <= rows.getMetaData().getColumnCount(); column++) {
        row.add(rows.getString(column));
      }
      assertFalse(rows.next(), select);
      return row;
    }
  }

  private static boolean matches(final Statement statement, final String select)
      throws SQLException {
    try (ResultSet rows = statement.executeQuery(select)) {
      assertTrue(rows.next(), select);
      assertEquals(1, rows.getMetaData().getColumnCount(), select);
      return rows.getBoolean(1);
    }
  }
}
