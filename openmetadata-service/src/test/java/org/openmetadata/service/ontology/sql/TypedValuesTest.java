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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.exception.BadRequestException;

class TypedValuesTest {
  private static final String WHOLE =
      "a whole number is written in ASCII digits, with a leading minus sign when negative and no"
          + " leading zeros";
  private static final String DECIMAL =
      "a decimal number is written in ASCII digits with at most one decimal point, a leading"
          + " minus sign when negative, and no exponent or leading zeros";
  private static final String TIMESTAMP =
      "a timestamp is written YYYY-MM-DD hh:mm:ss with at most six fraction digits and no offset";

  static Stream<Arguments> parsedValues() {
    return Stream.of(
        Arguments.of(ColumnDataType.INT, 42, new ParsedValue.WholeNumber(BigInteger.valueOf(42))),
        Arguments.of(ColumnDataType.INT, "-0", new ParsedValue.WholeNumber(BigInteger.ZERO)),
        Arguments.of(
            ColumnDataType.BIGINT,
            "-9223372036854775808",
            new ParsedValue.WholeNumber(BigInteger.valueOf(Long.MIN_VALUE))),
        Arguments.of(
            ColumnDataType.LARGEINT,
            new BigInteger("170141183460469231731687303715884105727"),
            new ParsedValue.WholeNumber(new BigInteger("170141183460469231731687303715884105727"))),
        Arguments.of(
            ColumnDataType.TINYINT, 255, new ParsedValue.WholeNumber(BigInteger.valueOf(255))),
        Arguments.of(
            ColumnDataType.DECIMAL, "0.10", new ParsedValue.DecimalNumber(new BigDecimal("0.10"))),
        Arguments.of(
            ColumnDataType.DOUBLE, 100.0, new ParsedValue.DecimalNumber(new BigDecimal("100.0"))),
        Arguments.of(
            ColumnDataType.NUMBER,
            1.0E21,
            new ParsedValue.DecimalNumber(new BigDecimal("1000000000000000000000"))),
        Arguments.of(ColumnDataType.NUMERIC, 7, new ParsedValue.DecimalNumber(new BigDecimal("7"))),
        Arguments.of(ColumnDataType.VARCHAR, "O'Brien", new ParsedValue.Text("O'Brien")),
        Arguments.of(ColumnDataType.TEXT, 42, new ParsedValue.Text("42")),
        Arguments.of(ColumnDataType.STRING, 1.5, new ParsedValue.Text("1.5")),
        Arguments.of(ColumnDataType.BOOLEAN, true, new ParsedValue.Bool(true)),
        Arguments.of(ColumnDataType.BIT, false, new ParsedValue.Bool(false)),
        Arguments.of(
            ColumnDataType.DATE,
            "2024-02-29",
            new ParsedValue.CalendarDate(LocalDate.of(2024, 2, 29))),
        Arguments.of(
            ColumnDataType.TIME,
            "23:59:59.5",
            new ParsedValue.TimeOfDay(LocalTime.of(23, 59, 59, 500_000_000))),
        Arguments.of(
            ColumnDataType.TIMESTAMP,
            "2024-01-01T10:30:00",
            new ParsedValue.Timestamp(LocalDateTime.of(2024, 1, 1, 10, 30, 0))),
        Arguments.of(
            ColumnDataType.DATETIME,
            "2024-01-01 10:30:00.123456",
            new ParsedValue.Timestamp(LocalDateTime.of(2024, 1, 1, 10, 30, 0, 123_456_000))),
        Arguments.of(
            ColumnDataType.UUID,
            "0F8FAD5B-D9CB-469F-A165-70867728950E",
            new ParsedValue.Uuid(UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e"))));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("parsedValues")
  void aValueParsesAsTheTypeOfItsColumn(
      final ColumnDataType type, final Object raw, final ParsedValue parsed) {
    final TypedValue value = TypedValues.value(column("c", type), raw);

    assertEquals(parsed, value.parsed());
    assertEquals(type, value.type());
  }

  static Stream<Arguments> refusedValues() {
    return Stream.of(
        Arguments.of(ColumnDataType.INT, "1 OR 1=1", "INT: " + WHOLE),
        Arguments.of(ColumnDataType.INT, 1.5, "INT: " + WHOLE),
        Arguments.of(ColumnDataType.INT, 1.0, "INT: " + WHOLE),
        Arguments.of(ColumnDataType.INT, true, "INT: " + WHOLE),
        Arguments.of(ColumnDataType.INT, List.of(1), "INT: " + WHOLE),
        Arguments.of(
            ColumnDataType.INT,
            "2147483648",
            "INT: the type holds whole numbers from -2147483648 to 2147483647"),
        Arguments.of(
            ColumnDataType.TINYINT, 256, "TINYINT: the type holds whole numbers from -128 to 255"),
        Arguments.of(
            ColumnDataType.BYTEINT, 128, "BYTEINT: the type holds whole numbers from -128 to 127"),
        Arguments.of(ColumnDataType.DECIMAL, "1e3", "DECIMAL: " + DECIMAL),
        Arguments.of(ColumnDataType.DECIMAL, ".5", "DECIMAL: " + DECIMAL),
        Arguments.of(ColumnDataType.DOUBLE, Double.NaN, "DOUBLE: " + DECIMAL),
        Arguments.of(ColumnDataType.FLOAT, Double.POSITIVE_INFINITY, "FLOAT: " + DECIMAL),
        Arguments.of(ColumnDataType.VARCHAR, true, "VARCHAR: a string or a number is expected"),
        Arguments.of(
            ColumnDataType.VARCHAR, Map.of("a", 1), "VARCHAR: a string or a number is expected"),
        Arguments.of(
            ColumnDataType.BOOLEAN, "true", "BOOLEAN: a boolean is the JSON value true or false"),
        Arguments.of(ColumnDataType.BIT, 1, "BIT: a boolean is the JSON value true or false"),
        Arguments.of(
            ColumnDataType.DATE,
            "2023-02-29",
            "DATE: a date is written YYYY-MM-DD and names a real calendar day"),
        Arguments.of(
            ColumnDataType.DATE,
            "0000-01-01",
            "DATE: a date is written YYYY-MM-DD and names a real calendar day"),
        Arguments.of(
            ColumnDataType.DATE,
            20240229,
            "DATE: a date is written YYYY-MM-DD and names a real calendar day"),
        Arguments.of(
            ColumnDataType.TIME,
            "24:00:00",
            "TIME: a time is written hh:mm:ss with at most six fraction digits"),
        Arguments.of(
            ColumnDataType.TIME,
            "10:30:00.1234567",
            "TIME: a time is written hh:mm:ss with at most six fraction digits"),
        Arguments.of(ColumnDataType.TIMESTAMP, "2024-01-01T10:30:00Z", "TIMESTAMP: " + TIMESTAMP),
        Arguments.of(ColumnDataType.TIMESTAMP, "2024-02-30 10:30:00", "TIMESTAMP: " + TIMESTAMP),
        Arguments.of(ColumnDataType.DATETIME, "2024-01-01 10:60:00", "DATETIME: " + TIMESTAMP),
        Arguments.of(ColumnDataType.TIMESTAMPZ, "2024-01-01", "TIMESTAMPZ: " + TIMESTAMP),
        Arguments.of(
            ColumnDataType.UUID,
            "0f8fad5b-d9cb-469f-a165-70867728950e' OR '1'='1",
            "UUID: a UUID is written as 32 hexadecimal digits in groups of 8, 4, 4, 4 and 12"));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("refusedValues")
  void aValueThatDoesNotParseIsRefusedWithItsColumnItsTypeAndWhatTheTypeExpects(
      final ColumnDataType type, final Object raw, final String problem) {
    assertRefused(
        "The value for column qty does not parse as " + problem,
        () -> TypedValues.value(column("qty", type), raw));
  }

  @Test
  void aStringTakesAtMost1024CharactersAndNoControlCharacter() {
    final Column status = column("status", ColumnDataType.VARCHAR);

    assertEquals(
        new ParsedValue.Text("a".repeat(1024)),
        TypedValues.value(status, "a".repeat(1024)).parsed());
    assertRefused(
        "The value for column status must have at most 1024 characters",
        () -> TypedValues.value(status, "a".repeat(1025)));
    for (final String control : List.of("\n", "\t", "\u0000", "\u007f", "\u0085", "\u009f")) {
      assertRefused(
          "The value for column status must not hold a control character",
          () -> TypedValues.value(status, "a" + control + "b"));
    }
    assertEquals(new ParsedValue.Text("a b c"), TypedValues.value(status, "a b c").parsed());
  }

  @Test
  void aNumberTakesTheLengthCapOfAStringBeforeItsDigitsAreWrittenOut() {
    final Column status = column("status", ColumnDataType.VARCHAR);
    final Column amount = column("amount", ColumnDataType.DECIMAL);

    assertEquals(
        new ParsedValue.Text("9".repeat(1024)),
        TypedValues.value(status, new BigInteger("9".repeat(1024))).parsed());
    assertRefused(
        "The value for column status must have at most 1024 characters",
        () -> TypedValues.value(status, new BigInteger("9".repeat(1025))));
    assertRefused(
        "The value for column amount must have at most 1024 characters",
        () -> TypedValues.value(amount, new BigDecimal("1E+2000000000")));
    assertRefused(
        "The value for column amount must have at most 1024 characters",
        () -> TypedValues.value(amount, new BigDecimal("1E-2000000000")));
    assertEquals(
        new ParsedValue.DecimalNumber(new BigDecimal("1000")),
        TypedValues.value(amount, new BigDecimal("1E+3")).parsed());
  }

  @Test
  void aTypedValueKeepsTheTextItArrivedAs() {
    final Column qty = column("qty", ColumnDataType.INT);
    final Column amount = column("amount", ColumnDataType.DECIMAL);
    final Column name = column("name", ColumnDataType.VARCHAR);

    assertEquals("-0", TypedValues.value(qty, "-0").source());
    assertEquals("42", TypedValues.value(qty, 42).source());
    assertEquals("100.0", TypedValues.value(amount, 100.0).source());
    assertEquals("1000", TypedValues.value(amount, new BigDecimal("1E+3")).source());
    assertEquals(
        "true", TypedValues.value(column("active", ColumnDataType.BOOLEAN), true).source());
    assertEquals(
        "2024-01-01T10:30:00",
        TypedValues.value(column("created_at", ColumnDataType.TIMESTAMP), "2024-01-01T10:30:00")
            .source());
    assertEquals("O'Brien", TypedValues.value(name, "O'Brien").source());
    assertEquals("50%", TypedValues.searchText(name, "50%").source());
    assertEquals(TypedValues.value(qty, "0"), TypedValues.value(qty, "0"));
    assertNotEquals(TypedValues.value(qty, "-0"), TypedValues.value(qty, "0"));
  }

  @Test
  void aTypedValueShowsItsDataTypeAndNeverItsValueWhenItIsLogged() {
    assertEquals(
        "TypedValue[VARCHAR]",
        TypedValues.value(column("name", ColumnDataType.VARCHAR), "O'Brien").toString());
  }

  @Test
  void aNullValueIsRefused() {
    assertRefused(
        "The value for column qty is null",
        () -> TypedValues.value(column("qty", ColumnDataType.INT), null));
  }

  @ParameterizedTest
  @EnumSource(
      value = ColumnDataType.class,
      names = {
        "JSON", "ARRAY", "STRUCT", "MAP", "BINARY", "BLOB", "UINT", "LONG", "NTEXT", "MONEY"
      })
  void aDataTypeWithNoWrittenFormTakesNoValue(final ColumnDataType type) {
    assertRefused(
        "SQL generation does not support column type " + type.value() + " of column payload",
        () -> TypedValues.value(column("payload", type), "a"));
  }

  @Test
  void aKeyTakesOneValueForEachOfItsColumnsInOrder() {
    final List<Column> columns =
        List.of(column("tenant", ColumnDataType.VARCHAR), column("id", ColumnDataType.INT));

    assertEquals(
        List.of(new ParsedValue.Text(" eu"), new ParsedValue.WholeNumber(BigInteger.valueOf(42))),
        TypedValues.key(columns, List.of(" eu", 42)).stream().map(TypedValue::parsed).toList());
    assertRefused(
        "The key has 2 columns but the request gives 1 value",
        () -> TypedValues.key(columns, List.of(" eu")));
    assertRefused(
        "The key has 1 column but the request gives 2 values",
        () -> TypedValues.key(columns.subList(1, 2), List.of(42, 43)));
    assertRefused(
        "The value for column id is null",
        () -> TypedValues.key(columns, Arrays.asList("eu", null)));
  }

  @Test
  void searchTextIsCharacterDataOfAtMost256CharactersForACharacterColumn() {
    final Column name = column("name", ColumnDataType.VARCHAR);

    assertEquals(new ParsedValue.Text("50%_off"), TypedValues.searchText(name, "50%_off").parsed());
    assertEquals(
        new ParsedValue.Text("a".repeat(256)),
        TypedValues.searchText(name, "a".repeat(256)).parsed());
    assertRefused(
        "Search text must have at most 256 characters",
        () -> TypedValues.searchText(name, "a".repeat(257)));
    assertRefused(
        "Search text must not hold a control character",
        () -> TypedValues.searchText(name, "a\rb"));
    assertRefused("Search text is null", () -> TypedValues.searchText(name, null));
    assertRefused(
        "A search reads character data, and column qty has data type INT",
        () -> TypedValues.searchText(column("qty", ColumnDataType.INT), "1"));
    assertRefused(
        "SQL generation does not support column type JSON of column payload",
        () -> TypedValues.searchText(column("payload", ColumnDataType.JSON), "1"));
  }

  @Test
  void aRowFilterTakesNoValueForANullTestOneForAComparisonAndAListForIn() {
    final Column qty = column("qty", ColumnDataType.INT);

    assertEquals(
        List.of(),
        TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.IS_NULL, null)).values());
    assertEquals(
        List.of(new ParsedValue.WholeNumber(BigInteger.TEN)),
        parsed(TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.LESS_THAN, 10))));
    assertEquals(
        List.of(
            new ParsedValue.WholeNumber(BigInteger.ONE),
            new ParsedValue.WholeNumber(BigInteger.TWO)),
        parsed(TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.IN, List.of(1, "2")))));
    assertEquals(
        List.of("qty"),
        TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.IS_NOT_NULL, null)).column());
  }

  @Test
  void aNullTestAppliesToAColumnOfAnyTypeBecauseItTakesNoValue() {
    final TypedRowFilter filter =
        TypedValues.rowFilter(
            column("qty", ColumnDataType.JSON),
            filter(OntologyRowFilterOperator.IS_NOT_NULL, null));

    assertEquals(OntologyRowFilterOperator.IS_NOT_NULL, filter.operator());
    assertEquals(List.of(), filter.values());
  }

  @Test
  void aRowFilterListMustHoldOneToAHundredValuesThatEachParse() {
    final Column qty = column("qty", ColumnDataType.INT);
    final String size = "A row filter on column qty with `in` takes a list of 1 to 100 values";

    assertRefused(size, () -> TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.IN, 1)));
    assertRefused(
        size, () -> TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.IN, List.of())));
    assertRefused(
        size,
        () ->
            TypedValues.rowFilter(
                qty, filter(OntologyRowFilterOperator.IN, Collections.nCopies(101, 1))));
    assertRefused(
        "The value for column qty does not parse as INT: " + WHOLE,
        () ->
            TypedValues.rowFilter(
                qty, filter(OntologyRowFilterOperator.IN, List.of(1, "2 OR 1=1"))));
    assertRefused(
        "The value for column qty does not parse as INT: " + WHOLE,
        () -> TypedValues.rowFilter(qty, filter(OntologyRowFilterOperator.EQUALS, List.of(1, 2))));
  }

  private static List<ParsedValue> parsed(final TypedRowFilter filter) {
    return filter.values().stream().map(TypedValue::parsed).toList();
  }

  private static OntologyRowFilter filter(
      final OntologyRowFilterOperator operator, final Object value) {
    return new OntologyRowFilter()
        .withColumn(List.of("qty"))
        .withOperator(operator)
        .withValue(value);
  }

  private static Column column(final String name, final ColumnDataType type) {
    return new Column().withName(name).withDataType(type);
  }

  private static void assertRefused(final String message, final Executable call) {
    final BadRequestException refusal = assertThrows(BadRequestException.class, call);

    assertEquals(message, refusal.getMessage());
    assertEquals(400, refusal.getResponse().getStatus());
  }
}
