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

package org.openmetadata.service.ontology.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.exception.BadRequestException;

class SqlEngineFamilyTest {
  private static final String ANSI_NAMES = "order_id, \"order\", \"Amount USD\", \"a`b\"\"c]d\\e\"";
  private static final String BACKTICK_NAMES = "`order_id`, `order`, `Amount USD`, `a``b\"c]d\\e`";
  private static final String ESCAPED_BACKTICK_NAMES =
      "`order_id`, `order`, `Amount USD`, `a\\`b\"c]d\\\\e`";
  private static final String BANG_PATTERN = "%50!%!_[a]!!\\%";
  private static final String BACKSLASH_PATTERN = "%50\\%\\_[a]!\\\\%";
  private static final String BACKSLASH_SEARCH = "'%50\\\\%\\\\_[a]!\\\\\\\\%'";

  static Stream<Arguments> serviceTypes() {
    return Stream.of(
        Arguments.of("Postgres", SqlEngineFamily.POSTGRES, OntologyConceptQueryDialect.ANSI),
        Arguments.of("Timescale", SqlEngineFamily.POSTGRES, OntologyConceptQueryDialect.ANSI),
        Arguments.of("Redshift", SqlEngineFamily.REDSHIFT, OntologyConceptQueryDialect.ANSI),
        Arguments.of("Trino", SqlEngineFamily.TRINO, OntologyConceptQueryDialect.ANSI),
        Arguments.of("Presto", SqlEngineFamily.TRINO, OntologyConceptQueryDialect.ANSI),
        Arguments.of("Athena", SqlEngineFamily.TRINO, OntologyConceptQueryDialect.ANSI),
        Arguments.of("Mysql", SqlEngineFamily.MYSQL, OntologyConceptQueryDialect.MYSQL),
        Arguments.of("MariaDB", SqlEngineFamily.MYSQL, OntologyConceptQueryDialect.MYSQL),
        Arguments.of("SingleStore", SqlEngineFamily.MYSQL, OntologyConceptQueryDialect.MYSQL),
        Arguments.of("Doris", SqlEngineFamily.MYSQL, OntologyConceptQueryDialect.MYSQL),
        Arguments.of("StarRocks", SqlEngineFamily.MYSQL, OntologyConceptQueryDialect.MYSQL),
        Arguments.of("Clickhouse", SqlEngineFamily.CLICKHOUSE, OntologyConceptQueryDialect.MYSQL),
        Arguments.of("BigQuery", SqlEngineFamily.BIGQUERY, OntologyConceptQueryDialect.BIGQUERY),
        Arguments.of("Snowflake", SqlEngineFamily.SNOWFLAKE, OntologyConceptQueryDialect.SNOWFLAKE),
        Arguments.of("Databricks", SqlEngineFamily.SPARK, OntologyConceptQueryDialect.SPARK),
        Arguments.of("UnityCatalog", SqlEngineFamily.SPARK, OntologyConceptQueryDialect.SPARK),
        Arguments.of("Hive", SqlEngineFamily.SPARK, OntologyConceptQueryDialect.SPARK),
        Arguments.of("Impala", SqlEngineFamily.SPARK, OntologyConceptQueryDialect.SPARK),
        Arguments.of("Iomete", SqlEngineFamily.SPARK, OntologyConceptQueryDialect.SPARK),
        Arguments.of("Mssql", SqlEngineFamily.TSQL, OntologyConceptQueryDialect.TSQL),
        Arguments.of("AzureSQL", SqlEngineFamily.TSQL, OntologyConceptQueryDialect.TSQL),
        Arguments.of("Synapse", SqlEngineFamily.TSQL, OntologyConceptQueryDialect.TSQL),
        Arguments.of("MicrosoftFabric", SqlEngineFamily.TSQL, OntologyConceptQueryDialect.TSQL));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("serviceTypes")
  void aServiceTypeBelongsToOneFamilyAndKeepsItsDialect(
      final String serviceType,
      final SqlEngineFamily family,
      final OntologyConceptQueryDialect dialect) {
    assertEquals(family, SqlEngineFamily.ofServiceType(serviceType));
    assertEquals(dialect, family.dialect());
  }

  @Test
  void aServiceTypeThatNoFamilyListsIsANamedBadRequest() {
    for (final String serviceType : List.of("Oracle", "MongoDB", "mysql")) {
      final BadRequestException refusal =
          assertThrows(BadRequestException.class, () -> SqlEngineFamily.ofServiceType(serviceType));

      assertEquals("SQL generation does not support " + serviceType, refusal.getMessage());
      assertEquals(400, refusal.getResponse().getStatus());
    }
  }

  static Stream<Arguments> strings() {
    return Stream.of(
        Arguments.of(SqlEngineFamily.POSTGRES, "E'O''Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.REDSHIFT, "'O''Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.TRINO, "'O''Brien \\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.MYSQL, "'O''Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.CLICKHOUSE, "'O''Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.BIGQUERY, "'O\\'Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.SNOWFLAKE, "'O''Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.SPARK, "'O\\'Brien \\\\ co\\: 100%'"),
        Arguments.of(SqlEngineFamily.TSQL, "N'O''Brien \\ co\\: 100%'"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("strings")
  void aStringIsWrittenWithTheQuoteAndTheBackslashAsItsFamilyReadsThem(
      final SqlEngineFamily family, final String written) {
    assertEquals(written, family.inline(of(text("O'Brien \\ co: 100%"))));
  }

  @Test
  void postgresWritesAStringWithNoBackslashInTheStandardForm() {
    assertEquals("'O''Brien'", SqlEngineFamily.POSTGRES.inline(of(text("O'Brien"))));
  }

  static Stream<Arguments> literals() {
    return Stream.of(
        Arguments.of(ColumnDataType.BIGINT, "-42", "-42", "-42"),
        Arguments.of(ColumnDataType.DECIMAL, "-0.50", "-0.50", "-0.50"),
        Arguments.of(
            ColumnDataType.DOUBLE, 1.0E21, "1000000000000000000000", "1000000000000000000000"),
        Arguments.of(ColumnDataType.BOOLEAN, true, "TRUE", "1"),
        Arguments.of(ColumnDataType.BIT, false, "FALSE", "0"),
        Arguments.of(
            ColumnDataType.DATE, "2024-02-29", "DATE '2024-02-29'", "CAST(N'2024-02-29' AS date)"),
        Arguments.of(
            ColumnDataType.TIME,
            "23:59:59.5",
            "TIME '23\\:59\\:59.5'",
            "CAST(N'23\\:59\\:59.5' AS time)"),
        Arguments.of(
            ColumnDataType.TIMESTAMP,
            "2024-01-01T10:30:00",
            "TIMESTAMP '2024-01-01 10\\:30\\:00'",
            "CAST(N'2024-01-01T10\\:30\\:00' AS datetime2)"),
        Arguments.of(
            ColumnDataType.TIMESTAMPZ,
            "2024-01-01 10:30:00.120000",
            "TIMESTAMP '2024-01-01 10\\:30\\:00.12'",
            "CAST(N'2024-01-01T10\\:30\\:00.12' AS datetime2)"));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("literals")
  void aValueIsWrittenAsALiteralOfItsType(
      final ColumnDataType type, final Object raw, final String standard, final String tsql) {
    final TypedStatement statement = of(TypedValues.value(column(type), raw));

    for (final SqlEngineFamily family : EnumSet.complementOf(EnumSet.of(SqlEngineFamily.TSQL))) {
      assertEquals(standard, family.inline(statement), family::name);
    }
    assertEquals(tsql, SqlEngineFamily.TSQL.inline(statement));
  }

  @Test
  void aDatetimeColumnTakesADatetimeLiteralOnBigQueryAndATimestampLiteralElsewhere() {
    final TypedStatement statement =
        of(TypedValues.value(column(ColumnDataType.DATETIME), "2024-01-01 10:30:00.123456"));

    assertEquals(
        "DATETIME '2024-01-01 10\\:30\\:00.123456'", SqlEngineFamily.BIGQUERY.inline(statement));
    assertEquals(
        "TIMESTAMP '2024-01-01 10\\:30\\:00.123456'", SqlEngineFamily.MYSQL.inline(statement));
    assertEquals(
        "CAST(N'2024-01-01T10\\:30\\:00.123456' AS datetime2)",
        SqlEngineFamily.TSQL.inline(statement));
  }

  @Test
  void aUuidIsWrittenInLowercaseAsAStringAndAsAUuidLiteralOnTrino() {
    final TypedStatement statement =
        of(TypedValues.value(column(ColumnDataType.UUID), "0F8FAD5B-D9CB-469F-A165-70867728950E"));

    assertEquals(
        "'0f8fad5b-d9cb-469f-a165-70867728950e'", SqlEngineFamily.POSTGRES.inline(statement));
    assertEquals(
        "UUID '0f8fad5b-d9cb-469f-a165-70867728950e'", SqlEngineFamily.TRINO.inline(statement));
    assertEquals("N'0f8fad5b-d9cb-469f-a165-70867728950e'", SqlEngineFamily.TSQL.inline(statement));
  }

  static Stream<Arguments> names() {
    return Stream.of(
        Arguments.of(SqlEngineFamily.POSTGRES, ANSI_NAMES),
        Arguments.of(SqlEngineFamily.REDSHIFT, ANSI_NAMES),
        Arguments.of(SqlEngineFamily.TRINO, ANSI_NAMES),
        Arguments.of(SqlEngineFamily.MYSQL, BACKTICK_NAMES),
        Arguments.of(SqlEngineFamily.CLICKHOUSE, ESCAPED_BACKTICK_NAMES),
        Arguments.of(SqlEngineFamily.BIGQUERY, ESCAPED_BACKTICK_NAMES),
        Arguments.of(
            SqlEngineFamily.SNOWFLAKE,
            "\"order_id\", \"order\", \"Amount USD\", \"a`b\"\"c]d\\e\""),
        Arguments.of(SqlEngineFamily.SPARK, BACKTICK_NAMES),
        Arguments.of(SqlEngineFamily.TSQL, "[order_id], [order], [Amount USD], [a`b\"c]]d\\e]"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("names")
  void aNameIsQuotedSoThatItsFamilyReadsBackTheSameCharacters(
      final SqlEngineFamily family, final String written) {
    final TypedStatement statement =
        statement(
            sql ->
                sql.name("order_id")
                    .sql(", ")
                    .name("order")
                    .sql(", ")
                    .name("Amount USD")
                    .sql(", ")
                    .name("a`b\"c]d\\e"));

    assertEquals(written, family.inline(statement));
  }

  static Stream<Arguments> searches() {
    return Stream.of(
        Arguments.of(
            SqlEngineFamily.POSTGRES,
            "E'%50!%!_[a]!!\\\\%' ESCAPE '!'",
            ":p0 ESCAPE '!'",
            BANG_PATTERN),
        Arguments.of(
            SqlEngineFamily.REDSHIFT,
            "'%50!%!_[a]!!\\\\%' ESCAPE '!'",
            ":p0 ESCAPE '!'",
            BANG_PATTERN),
        Arguments.of(
            SqlEngineFamily.TRINO, "'%50!%!_[a]!!\\%' ESCAPE '!'", ":p0 ESCAPE '!'", BANG_PATTERN),
        Arguments.of(
            SqlEngineFamily.SNOWFLAKE,
            "'%50!%!_[a]!!\\\\%' ESCAPE '!'",
            ":p0 ESCAPE '!'",
            BANG_PATTERN),
        Arguments.of(
            SqlEngineFamily.TSQL,
            "N'%50!%!_![a]!!\\%' ESCAPE '!'",
            ":p0 ESCAPE '!'",
            "%50!%!_![a]!!\\%"),
        Arguments.of(SqlEngineFamily.MYSQL, BACKSLASH_SEARCH, ":p0", BACKSLASH_PATTERN),
        Arguments.of(SqlEngineFamily.CLICKHOUSE, BACKSLASH_SEARCH, ":p0", BACKSLASH_PATTERN),
        Arguments.of(SqlEngineFamily.BIGQUERY, BACKSLASH_SEARCH, ":p0", BACKSLASH_PATTERN),
        Arguments.of(SqlEngineFamily.SPARK, BACKSLASH_SEARCH, ":p0", BACKSLASH_PATTERN));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("searches")
  void aSearchMatchesTheWildcardsOfItsTextAsPlainCharacters(
      final SqlEngineFamily family,
      final String written,
      final String boundText,
      final String boundPattern) {
    final Column name = column(ColumnDataType.VARCHAR);
    final TypedStatement statement =
        statement(sql -> sql.contains(TypedValues.searchText(name, "50%_[a]!\\")));

    final BoundStatement bound = family.bind(statement);

    assertEquals(written, family.inline(statement));
    assertEquals(boundText, bound.text());
    assertEquals(List.of(new ParsedValue.Text(boundPattern)), parsed(bound));
    assertEquals("50%_[a]!\\", bound.parameters().getFirst().source());
  }

  @Test
  void everyColonInFinishedTextIsEscapedInANameAndInAValue() {
    final TypedStatement statement =
        statement(sql -> sql.sql("SELECT ").name("a:b").sql(" = ").value(text(":name ::int \\:x")));

    assertEquals(
        "SELECT \"a\\:b\" = E'\\:name \\:\\:int \\\\\\:x'",
        SqlEngineFamily.POSTGRES.inline(statement));
    assertEquals(
        "SELECT [a\\:b] = N'\\:name \\:\\:int \\\\:x'", SqlEngineFamily.TSQL.inline(statement));
  }

  @Test
  void aFinishedStatementComesInAFormToReadAndAFormToRunFromOneText() {
    final TypedStatement statement =
        statement(sql -> sql.sql("SELECT ").name("a:b").sql(" = ").value(text(":name ::int \\:x")));

    final FinishedStatement postgres = SqlEngineFamily.POSTGRES.finish(statement);
    final FinishedStatement tsql = SqlEngineFamily.TSQL.finish(statement);

    assertEquals("SELECT \"a:b\" = E':name ::int \\\\:x'", postgres.sql());
    assertEquals("SELECT \"a\\:b\" = E'\\:name \\:\\:int \\\\\\:x'", postgres.escapedSql());
    assertEquals("SELECT [a:b] = N':name ::int \\:x'", tsql.sql());
    assertEquals("SELECT [a\\:b] = N'\\:name \\:\\:int \\\\:x'", tsql.escapedSql());
  }

  @Test
  void theBoundFormNamesEachValueAsAParameterAndKeepsEveryValueOutOfItsText() {
    final Column qty = column(ColumnDataType.INT);
    final TypedStatement statement =
        statement(
            sql ->
                sql.sql("SELECT * FROM t WHERE ")
                    .name("a:b")
                    .sql(" IN ")
                    .values(List.of(TypedValues.value(qty, 1), TypedValues.value(qty, "2")))
                    .sql(" AND ")
                    .name("note")
                    .sql(" = ")
                    .value(text("x' OR '1'='1")));

    final BoundStatement bound = SqlEngineFamily.POSTGRES.bind(statement);

    assertEquals("SELECT * FROM t WHERE \"a\\:b\" IN (:p0, :p1) AND note = :p2", bound.text());
    assertEquals(
        List.of(
            new ParsedValue.WholeNumber(BigInteger.ONE),
            new ParsedValue.WholeNumber(BigInteger.TWO),
            new ParsedValue.Text("x' OR '1'='1")),
        parsed(bound));
  }

  @Test
  void everyFamilyIsCoveredByTheTablesOfThisTest() {
    assertEquals(
        EnumSet.allOf(SqlEngineFamily.class),
        Set.copyOf(strings().map(row -> (SqlEngineFamily) row.get()[0]).toList()));
    assertEquals(
        EnumSet.allOf(SqlEngineFamily.class),
        Set.copyOf(names().map(row -> (SqlEngineFamily) row.get()[0]).toList()));
    assertEquals(
        EnumSet.allOf(SqlEngineFamily.class),
        Set.copyOf(searches().map(row -> (SqlEngineFamily) row.get()[0]).toList()));
  }

  private static TypedValue text(final String value) {
    return TypedValues.value(column(ColumnDataType.VARCHAR), value);
  }

  private static Column column(final ColumnDataType type) {
    return new Column().withName("c").withDataType(type);
  }

  private static TypedStatement of(final TypedValue value) {
    return statement(sql -> sql.value(value));
  }

  private static TypedStatement statement(final Consumer<TypedStatement.Builder> parts) {
    final TypedStatement.Builder sql = TypedStatement.builder();
    parts.accept(sql);
    return sql.build();
  }

  private static List<ParsedValue> parsed(final BoundStatement bound) {
    return bound.parameters().stream().map(TypedValue::parsed).toList();
  }
}
