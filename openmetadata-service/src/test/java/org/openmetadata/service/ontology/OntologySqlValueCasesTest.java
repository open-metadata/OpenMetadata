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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundConcept;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundTable;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.Hop;
import org.openmetadata.service.ontology.sql.BoundStatement;
import org.openmetadata.service.ontology.sql.ParsedValue;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedRowFilter;
import org.openmetadata.service.ontology.sql.TypedStatement;
import org.openmetadata.service.ontology.sql.TypedValue;
import org.openmetadata.service.ontology.sql.TypedValues;

/**
 * Runs the cases of {@code ontology/sql-value-cases.json}. A case gives a value, a name or a label
 * as it can arrive, the data type of the column it is for, and what must happen to it on one
 * engine family: the exact text it is written as, the parameters a driver binds, or the refusal. A
 * case for every family runs once per family when its outcome depends on the family.
 *
 * <p>The expected text of a case is the oracle. A case is never edited to make this test pass.
 */
class OntologySqlValueCasesTest {
  private static final String CASES = "/ontology/sql-value-cases.json";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String EVERY_FAMILY = "any";
  private static final int FORBIDDEN = 403;

  /** How each family writes a lowercase name that is no reserved word, such as a case's column. */
  private static final Map<SqlEngineFamily, String> PLAIN_NAME =
      Map.of(
          SqlEngineFamily.POSTGRES, "%s",
          SqlEngineFamily.REDSHIFT, "%s",
          SqlEngineFamily.TRINO, "%s",
          SqlEngineFamily.MYSQL, "`%s`",
          SqlEngineFamily.CLICKHOUSE, "`%s`",
          SqlEngineFamily.BIGQUERY, "`%s`",
          SqlEngineFamily.SNOWFLAKE, "\"%s\"",
          SqlEngineFamily.SPARK, "`%s`",
          SqlEngineFamily.TSQL, "[%s]");

  private static final Map<SqlEngineFamily, String> A_SERVICE_TYPE =
      Map.of(
          SqlEngineFamily.POSTGRES, "Postgres",
          SqlEngineFamily.REDSHIFT, "Redshift",
          SqlEngineFamily.TRINO, "Trino",
          SqlEngineFamily.MYSQL, "Mysql",
          SqlEngineFamily.CLICKHOUSE, "Clickhouse",
          SqlEngineFamily.BIGQUERY, "BigQuery",
          SqlEngineFamily.SNOWFLAKE, "Snowflake",
          SqlEngineFamily.SPARK, "Databricks",
          SqlEngineFamily.TSQL, "Mssql");

  private static final Map<String, String> OPERATORS = Map.of("equals", " = ", "in", " IN ");

  /** One case on one engine family, or on none when its outcome is the same on every family. */
  private record Run(JsonNode json, SqlEngineFamily family) {
    String kind() {
      return json.get("path").asText() + " " + json.at("/expectedOutcome/kind").asText();
    }

    Object input() {
      return JSON.convertValue(json.get("input"), Object.class);
    }

    String expectedText() {
      return json.at("/expectedOutcome/text").asText();
    }

    List<String> expected(final String field) {
      final List<String> texts = new ArrayList<>();
      json.at("/expectedOutcome/" + field).forEach(text -> texts.add(text.asText()));
      return texts;
    }

    @Override
    public String toString() {
      final String id = json.get("id").asText();
      return family == null ? id : id + " " + family.name().toLowerCase(Locale.ROOT);
    }
  }

  static Stream<Run> runs() throws IOException {
    try (InputStream cases = OntologySqlValueCasesTest.class.getResourceAsStream(CASES)) {
      final List<Run> runs = new ArrayList<>();
      JSON.readTree(cases).forEach(json -> runs.addAll(runsOf(json)));
      return runs.stream();
    }
  }

  private static List<Run> runsOf(final JsonNode json) {
    final String family = json.get("engineFamily").asText();
    if (!EVERY_FAMILY.equals(family)) {
      return List.of(new Run(json, SqlEngineFamily.valueOf(family.toUpperCase(Locale.ROOT))));
    }
    final String outcome = json.at("/expectedOutcome/kind").asText();
    final boolean writesSql = List.of("rendered", "bound").contains(outcome);
    return writesSql
        ? Arrays.stream(SqlEngineFamily.values()).map(each -> new Run(json, each)).toList()
        : List.of(new Run(json, null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("runs")
  void eachCaseIsWrittenBoundOrRefusedAsItSays(final Run run) {
    skipWhatAnotherTestOwns(run);
    switch (run.kind()) {
      case "rowFilterValue rendered" -> assertEquals(
          plainName(run) + operator(run) + run.expectedText(),
          written(run, sql -> saved(run).appendTo(sql, null)));
      case "rowFilterValue refusedAtSave" -> assertRefused(run, () -> saved(run));
      case "rowFilterValue refusedAtBuild" -> assertRefused(run, () -> builtFromStored(run));
      case "rowFilterValue bound" -> assertRowFilterValueIsBound(run);
      case "keyValue rendered" -> assertEquals(
          run.expectedText(),
          key(run).stream()
              .map(part -> written(run, sql -> sql.value(part)))
              .collect(Collectors.joining(" | ")));
      case "keyValue refusedAtRequest" -> assertRefused(run, () -> key(run));
      case "keyValue bound" -> assertKeyValueIsBound(run);
      case "searchText rendered" -> assertEquals(
          run.expectedText(), written(run, sql -> sql.contains(searchText(run))));
      case "searchText refusedAtRequest" -> assertRefused(run, () -> searchText(run));
      case "identifier rendered" -> assertEquals(
          run.expectedText(), written(run, sql -> sql.name((String) run.input())));
      case "identifier refusedAtBuild" -> assertRefused(
          run, () -> TypedStatement.builder().name((String) run.input()));
      case "identifier bound" -> assertANameThatLooksLikeAParameterIsNotOne(run);
      case "commentText rendered" -> assertTheLabelStaysOutOfTheStatement(run);
      default -> fail("No test covers " + run.kind());
    }
  }

  @Test
  void everyServiceTypeACaseNamesBelongsToTheFamilyOfThatCase() throws IOException {
    final List<Run> ofOneFamily =
        runs()
            .filter(run -> !EVERY_FAMILY.equals(run.json().get("engineFamily").asText()))
            .toList();

    assertEquals(599, ofOneFamily.size());
    for (final Run run : ofOneFamily) {
      for (final JsonNode type : run.json().get("serviceTypes")) {
        assertEquals(run.family(), SqlEngineFamily.ofServiceType(type.asText()), run::toString);
      }
    }
  }

  /**
   * Constraint values belong to the tests generated from shapes and stored counts to the job that
   * stores them. Neither exists in this code. A write the authorizer refuses needs a server and a
   * caller without the right, so OntologyRowFilterValueIT runs those cases. One of them writes
   * through a change set, and OntologyChangeSetBindingIT applies that change set.
   */
  private static void skipWhatAnotherTestOwns(final Run run) {
    if (run.kind().startsWith("constraintValue ")) {
      abort("Constraint values belong to the tests generated from shapes");
    }
    if (run.kind().endsWith(" countWithheld")) {
      abort("Stored counts are no part of SQL generation");
    }
    if (run.json().at("/expectedOutcome/status").asInt() == FORBIDDEN) {
      abort(
          run.json().at("/input/via").isMissingNode()
              ? "OntologyRowFilterValueIT sends this write as a caller without the right"
              : "OntologyChangeSetBindingIT applies this change set as a caller without the right");
    }
  }

  private static String written(final Run run, final Consumer<TypedStatement.Builder> parts) {
    return run.family().inline(statement(parts));
  }

  private static TypedStatement statement(final Consumer<TypedStatement.Builder> parts) {
    final TypedStatement.Builder sql = TypedStatement.builder();
    parts.accept(sql);
    return sql.build();
  }

  private static String plainName(final Run run) {
    return String.format(PLAIN_NAME.get(run.family()), run.json().at("/column/0").asText());
  }

  private static String operator(final Run run) {
    return OPERATORS.get(run.json().get("operator").asText());
  }

  /** What a write of a binding runs on its row filter: the shape rules, then the typed check. */
  private static TypedRowFilter saved(final Run run) {
    final OntologyRowFilter filter = filter(run);
    OntologyBindingRules.validate(
        new OntologyAssetBinding()
            .withAssetType(OntologyBindingAssetType.TABLE)
            .withAssetId(UUID.randomUUID())
            .withRowFilter(filter));
    return OntologyTableBindingChecks.typedRowFilter(table(run), filter);
  }

  /**
   * What a statement runs on a stored binding when it reads the table: the filter is parsed again,
   * with no shape rule.
   */
  private static TypedRowFilter builtFromStored(final Run run) {
    final BindingRow stored =
        new BindingRow(
            UUID.randomUUID(),
            UUID.randomUUID(),
            OntologyBindingAssetType.TABLE,
            "hash",
            List.of(),
            null,
            null,
            filter(run));
    return OntologyBoundTables.of(table(run), stored, Map.of()).rowFilter().get();
  }

  private static OntologyRowFilter filter(final Run run) {
    return new OntologyRowFilter()
        .withColumn(List.of(run.json().at("/column/0").asText()))
        .withOperator(OntologyRowFilterOperator.fromValue(run.json().get("operator").asText()))
        .withValue(run.input());
  }

  private static Table table(final Run run) {
    return new Table().withFullyQualifiedName("svc.db.sales.orders").withColumns(columns(run));
  }

  /** The case names one column path and type, or a list of paths and as many types. */
  private static List<Column> columns(final Run run) {
    final JsonNode column = run.json().get("column");
    final String[] types = run.json().get("columnType").asText().split(",");
    final List<JsonNode> paths = new ArrayList<>();
    if (column.get(0).isArray()) {
      column.forEach(paths::add);
    } else {
      paths.add(column);
    }
    return IntStream.range(0, paths.size())
        .mapToObj(index -> column(paths.get(index).get(0).asText(), types[index]))
        .toList();
  }

  private static Column column(final String name, final String type) {
    return new Column().withName(name).withDataType(ColumnDataType.fromValue(type));
  }

  private static List<TypedValue> key(final Run run) {
    final Object input = run.input();
    return TypedValues.key(
        columns(run), input instanceof List<?> parts ? parts : Collections.singletonList(input));
  }

  private static TypedValue searchText(final Run run) {
    return TypedValues.searchText(columns(run).getFirst(), (String) run.input());
  }

  private static void assertRefused(final Run run, final Executable call) {
    final BadRequestException refusal = assertThrows(BadRequestException.class, call);

    assertEquals(400, refusal.getResponse().getStatus());
    for (final String words : run.expected("messageContains")) {
      assertTrue(refusal.getMessage().contains(words), refusal::getMessage);
    }
  }

  private static void assertRowFilterValueIsBound(final Run run) {
    final BoundStatement bound =
        run.family().bind(statement(sql -> saved(run).appendTo(sql, null)));

    assertEquals(plainName(run) + " = :p0", bound.text());
    assertEquals(parsed(run.json().at("/expectedOutcome/parameters")), parameters(bound));
    for (final String value : run.expected("textMustNotContain")) {
      assertFalse(bound.text().contains(value), bound::text);
    }
  }

  /** The case gives no catalog type, so the key column is character data. */
  private static void assertKeyValueIsBound(final Run run) {
    final Column id = column("id", "VARCHAR");
    final TypedValue part = TypedValues.key(List.of(id), List.of(run.input())).getFirst();

    final BoundStatement bound =
        run.family()
            .bind(
                statement(
                    sql ->
                        sql.sql("SELECT COUNT(*) FROM t WHERE ")
                            .name("id")
                            .sql(" = ")
                            .value(part)));

    assertEquals(List.of(new ParsedValue.Text((String) run.input())), parameters(bound));
    assertFalse(bound.text().contains((String) run.input()), bound::text);
    for (final String value : run.expected("textMustNotContain")) {
      assertFalse(bound.text().contains(value), bound::text);
    }
  }

  private static void assertANameThatLooksLikeAParameterIsNotOne(final Run run) {
    final String name = (String) run.input();
    final JsonNode parameters = run.json().at("/expectedOutcome/parameters");
    final TypedValue value = TypedValues.value(column(name, "VARCHAR"), parameters.get(0).asText());

    final BoundStatement bound =
        run.family()
            .bind(
                statement(
                    sql ->
                        sql.sql("SELECT COUNT(*) FROM t WHERE ")
                            .name(name)
                            .sql(" = ")
                            .value(value)));

    assertEquals(run.expectedText(), bound.text());
    assertEquals(
        run.json().at("/expectedOutcome/bindParameterCount").asInt(), bound.parameters().size());
    assertEquals(parsed(parameters), parameters(bound));
  }

  private static void assertTheLabelStaysOutOfTheStatement(final Run run) {
    final String sql = statementOverAHopLabelled((String) run.input(), run.family());

    assertTrue(sql.contains("\nJOIN "), sql);
    for (final String forbidden : run.expected("statementMustNotContain")) {
      assertFalse(sql.contains(forbidden), sql);
    }
  }

  private static String statementOverAHopLabelled(
      final String label, final SqlEngineFamily family) {
    final String serviceType = A_SERVICE_TYPE.get(family);
    final BoundTable customers =
        new BoundTable(
            "svc.db.sales.customers",
            serviceType,
            List.of(List.of("name")),
            Map.of(),
            List.of(),
            List.of());
    final TableConstraint toCustomers =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(List.of("customer_id"))
            .withReferredColumns(List.of("svc.db.sales.customers.customer_id"));
    final BoundTable orders =
        new BoundTable(
            "svc.db.sales.orders",
            serviceType,
            List.of(List.of("order_id")),
            Map.of(),
            List.of(),
            List.of(toCustomers));
    final Hop hop =
        new Hop(UUID.randomUUID(), null, label, new BoundConcept("Customer", List.of(customers)));
    return OntologyConceptSqlGenerator.generate(
            new BoundConcept("Order", List.of(orders)), List.of(hop))
        .sql();
  }

  private static List<ParsedValue> parameters(final BoundStatement bound) {
    return bound.parameters().stream().map(TypedValue::parsed).toList();
  }

  /** The parsed form of each expected parameter: a JSON string is text, a JSON integer a number. */
  private static List<ParsedValue> parsed(final JsonNode parameters) {
    final List<ParsedValue> parsed = new ArrayList<>();
    parameters.forEach(
        parameter ->
            parsed.add(
                parameter.isTextual()
                    ? new ParsedValue.Text(parameter.asText())
                    : new ParsedValue.WholeNumber(BigInteger.valueOf(parameter.asLong()))));
    return parsed;
  }
}
