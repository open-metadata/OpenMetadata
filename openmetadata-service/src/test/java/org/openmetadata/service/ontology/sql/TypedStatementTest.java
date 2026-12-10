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

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.exception.BadRequestException;

class TypedStatementTest {
  private static final Column QTY = new Column().withName("qty").withDataType(ColumnDataType.INT);

  @ParameterizedTest
  @ValueSource(
      strings = {
        "'", "\"", "`", "\\", ":", ";", "-", "/", "#", "[", "]", "?", "%", "@", "{", "$", "!", "|",
        "&", "+", "\t", "\r", " ", "ʼ", "＇"
      })
  void statementTextTakesNoCharacterThatOpensAStringANameAParameterOrAComment(
      final String character) {
    final TypedStatement.Builder sql = TypedStatement.builder();

    final IllegalArgumentException refusal =
        assertThrows(IllegalArgumentException.class, () -> sql.sql("SELECT 1 " + character));

    assertEquals(
        "Statement text takes letters, digits, spaces, line breaks and _ , . ( ) * = < > ~."
            + " Pass a name to name() and a value to value()",
        refusal.getMessage());
  }

  @Test
  void statementTextTakesKeywordsOperatorsAliasesAndNumbersAsTheyAreWritten() {
    final String text =
        "SELECT TOP 50 t0.*, COUNT(*)\nFROM x t0 WHERE a <= 1 AND b <> 2 AND c >= 3 AND d_1 = 4 AND e ~ f";

    assertEquals(text, SqlEngineFamily.TRINO.inline(TypedStatement.builder().sql(text).build()));
    assertEquals(
        text, SqlEngineFamily.TRINO.bind(TypedStatement.builder().sql(text).build()).text());
  }

  @ParameterizedTest
  @ValueSource(strings = {"a\nb", "a\u0000b", "\t", "a\u007f", "a\u0085b", "a\u009fb"})
  void aNameThatHoldsAControlCharacterIsRefusedWhenTheStatementIsBuilt(final String name) {
    final TypedStatement.Builder sql = TypedStatement.builder();

    final BadRequestException refusal =
        assertThrows(BadRequestException.class, () -> sql.name(name));

    assertEquals(
        "SQL generation does not support a name that holds a control character",
        refusal.getMessage());
    assertEquals(400, refusal.getResponse().getStatus());
  }

  @Test
  void aNestedStatementIndentsItsLinesAndKeepsItsNamesAndValues() {
    final Column note = new Column().withName("note").withDataType(ColumnDataType.VARCHAR);
    final TypedStatement inner =
        TypedStatement.builder()
            .sql("SELECT t0.id\nFROM x t0\nWHERE ")
            .column("t0", List.of("note"))
            .sql(" = ")
            .value(TypedValues.value(note, "a b"))
            .build();

    assertEquals(
        "SELECT COUNT(*)\nFROM (\n  SELECT t0.id\n  FROM x t0\n  WHERE t0.note = 'a b'\n) c",
        SqlEngineFamily.TRINO
            .finish(
                TypedStatement.builder()
                    .sql("SELECT COUNT(*)\nFROM (\n  ")
                    .nested(inner, "\n  ")
                    .sql("\n) c")
                    .build())
            .sql());
  }

  @Test
  void aColumnIsItsAliasAndEachSegmentOfItsPathAsAName() {
    assertEquals(
        "t1.\"Address\".city",
        SqlEngineFamily.POSTGRES.inline(
            TypedStatement.builder().column("t1", List.of("Address", "city")).build()));
    assertEquals(
        "`Address`.`city`",
        SqlEngineFamily.MYSQL.inline(
            TypedStatement.builder().column(null, List.of("Address", "city")).build()));
  }

  @Test
  void aListOfValuesIsWrittenInParenthesesWithOneCommaBetweenTwoValues() {
    final List<TypedValue> three =
        List.of(TypedValues.value(QTY, 1), TypedValues.value(QTY, 2), TypedValues.value(QTY, 3));

    assertEquals(
        "(1, 2, 3)", SqlEngineFamily.MYSQL.inline(TypedStatement.builder().values(three).build()));
    assertEquals(
        "(1)",
        SqlEngineFamily.MYSQL.inline(TypedStatement.builder().values(three.subList(0, 1)).build()));
  }

  @Test
  void aSearchTakesCharacterDataOnly() {
    final TypedStatement.Builder sql = TypedStatement.builder();

    assertEquals(
        "LIKE searches character data only",
        assertThrows(IllegalArgumentException.class, () -> sql.contains(TypedValues.value(QTY, 1)))
            .getMessage());
  }

  @ParameterizedTest
  @EnumSource(OntologyRowFilterOperator.class)
  void aRowFilterIsWrittenAsOnePredicateForEachOperator(final OntologyRowFilterOperator operator) {
    final String predicate =
        switch (operator) {
          case EQUALS -> "t0.`qty` = 5";
          case NOT_EQUALS -> "t0.`qty` <> 5";
          case LESS_THAN -> "t0.`qty` < 5";
          case LESS_THAN_OR_EQUALS -> "t0.`qty` <= 5";
          case GREATER_THAN -> "t0.`qty` > 5";
          case GREATER_THAN_OR_EQUALS -> "t0.`qty` >= 5";
          case IN -> "t0.`qty` IN (5, 6)";
          case IS_NULL -> "t0.`qty` IS NULL";
          case IS_NOT_NULL -> "t0.`qty` IS NOT NULL";
        };
    final Object value =
        switch (operator) {
          case IN -> List.of(5, 6);
          case IS_NULL, IS_NOT_NULL -> null;
          default -> 5;
        };
    final OntologyRowFilter filter =
        new OntologyRowFilter().withColumn(List.of("qty")).withOperator(operator).withValue(value);

    final TypedStatement.Builder sql = TypedStatement.builder();
    TypedValues.rowFilter(QTY, filter).appendTo(sql, "t0");

    assertEquals(predicate, SqlEngineFamily.MYSQL.inline(sql.build()));
  }

  @Test
  void aRowFilterWithNoAliasNamesItsColumnAlone() {
    final OntologyRowFilter filter =
        new OntologyRowFilter()
            .withColumn(List.of("qty"))
            .withOperator(OntologyRowFilterOperator.GREATER_THAN)
            .withValue("7");

    final TypedStatement.Builder sql = TypedStatement.builder();
    TypedValues.rowFilter(QTY, filter).appendTo(sql, null);

    assertEquals("[qty] > 7", SqlEngineFamily.TSQL.inline(sql.build()));
  }
}
