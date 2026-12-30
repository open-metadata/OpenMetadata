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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.sql.ParsedValue;
import org.openmetadata.service.ontology.sql.TypedRowFilter;
import org.openmetadata.service.ontology.sql.TypedValue;

class OntologyTableBindingChecksTest {
  private static final Table ORDERS =
      new Table()
          .withFullyQualifiedName("svc.db.sales.orders")
          .withColumns(
              List.of(
                  column("status", ColumnDataType.VARCHAR),
                  column("qty", ColumnDataType.INT),
                  column("address", ColumnDataType.STRUCT)
                      .withChildren(List.of(column("city", ColumnDataType.VARCHAR)))));

  @Test
  void aRowFilterValueIsParsedAsTheDataTypeOfTheFilterColumn() {
    final TypedRowFilter typed =
        OntologyTableBindingChecks.typedRowFilter(
            ORDERS, filter(List.of("qty"), OntologyRowFilterOperator.IN, List.of(5, "6")));

    assertEquals(List.of("qty"), typed.column());
    assertEquals(OntologyRowFilterOperator.IN, typed.operator());
    assertEquals(
        List.of(
            new ParsedValue.WholeNumber(BigInteger.valueOf(5)),
            new ParsedValue.WholeNumber(BigInteger.valueOf(6))),
        typed.values().stream().map(TypedValue::parsed).toList());
  }

  @Test
  void aRowFilterValueOfAnotherTypeIsRefusedWithTheColumnTheTypeAndWhatTheTypeExpects() {
    assertRefused(
        "The value for column qty does not parse as INT: a whole number is written in ASCII"
            + " digits, with a leading minus sign when negative and no leading zeros",
        filter(List.of("qty"), OntologyRowFilterOperator.EQUALS, "5 OR 1=1"));
    assertRefused(
        "The value for column status does not parse as VARCHAR: a string or a number is expected",
        filter(List.of("status"), OntologyRowFilterOperator.NOT_EQUALS, true));
    assertRefused(
        "The value for column status must not hold a control character",
        filter(List.of("status"), OntologyRowFilterOperator.EQUALS, "open\n-- "));
  }

  @Test
  void aRowFilterOnANestedColumnIsParsedAsTheDataTypeOfThatColumn() {
    final List<String> city = List.of("address", "city");

    final TypedRowFilter typed =
        OntologyTableBindingChecks.typedRowFilter(
            ORDERS, filter(city, OntologyRowFilterOperator.EQUALS, "Paris"));

    assertEquals(city, typed.column());
    assertEquals(
        List.of(new ParsedValue.Text("Paris")),
        typed.values().stream().map(TypedValue::parsed).toList());
  }

  @Test
  void aColumnWhoseDataTypeHasNoWrittenFormTakesANullTestOnly() {
    assertRefused(
        "SQL generation does not support column type STRUCT of column address",
        filter(List.of("address"), OntologyRowFilterOperator.EQUALS, "x"));
    assertEquals(
        List.of(),
        OntologyTableBindingChecks.typedRowFilter(
                ORDERS, filter(List.of("address"), OntologyRowFilterOperator.IS_NOT_NULL, null))
            .values());
  }

  @Test
  void aRowFilterOnAColumnTheTableLacksIsRefused() {
    assertRefused(
        "A row filter column must exist in the bound table",
        filter(List.of("state"), OntologyRowFilterOperator.EQUALS, "open"));
    assertRefused(
        "A row filter column must exist in the bound table",
        filter(List.of("address", "zip"), OntologyRowFilterOperator.IS_NULL, null));
  }

  private static void assertRefused(final String message, final OntologyRowFilter filter) {
    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> OntologyTableBindingChecks.typedRowFilter(ORDERS, filter));

    assertEquals(message, refusal.getMessage());
    assertEquals(400, refusal.getResponse().getStatus());
  }

  private static OntologyRowFilter filter(
      final List<String> column, final OntologyRowFilterOperator operator, final Object value) {
    return new OntologyRowFilter().withColumn(column).withOperator(operator).withValue(value);
  }

  private static Column column(final String name, final ColumnDataType type) {
    return new Column().withName(name).withDataType(type);
  }
}
