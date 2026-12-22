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

import static java.util.Map.entry;

import java.net.URI;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;

/**
 * The column types that store nothing but values of a datatype, by engine family
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). The catalog gives one name to types
 * that differ between engines, so a line names the families on which every type of that name was
 * read. A column of a service type with no family is held for no datatype.
 *
 * <p>The lines that are missing are missing on purpose. A fixed-point column of Postgres stores
 * {@code NaN}, and its dates and timestamps store {@code infinity}. The MySQL family stores a
 * boolean as a number from -128 to 127, a time of {@code 25:00:00} and the zero date. A {@code
 * TIMESTAMP} column of SQL Server is a row version. The Databricks source reads a {@code decimal}
 * column as a type that the catalog names {@code INT}. A {@code FLOAT} column has 32 bits on one
 * engine and 64 on another, so it can hold a number that no {@code xsd:float} is. {@code DOUBLE}
 * also names a decimal floating-point type. Every text type stores control characters that {@code
 * xsd:string} leaves out.
 */
final class OntologyHeldDatatypes {
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

  private static final Set<SqlEngineFamily> EVERY_FAMILY = EnumSet.allOf(SqlEngineFamily.class);
  private static final Set<SqlEngineFamily> WITH_A_BOOLEAN_TYPE =
      EnumSet.complementOf(EnumSet.of(SqlEngineFamily.MYSQL, SqlEngineFamily.TSQL));
  private static final Set<SqlEngineFamily> WITH_FINITE_FIXED_POINT =
      EnumSet.complementOf(EnumSet.of(SqlEngineFamily.POSTGRES));
  private static final Set<SqlEngineFamily> WITH_INT_FOR_WHOLE_NUMBERS_ONLY =
      EnumSet.complementOf(EnumSet.of(SqlEngineFamily.SPARK));
  private static final Set<SqlEngineFamily> WITH_CALENDAR_VALUES_ONLY =
      EnumSet.of(SqlEngineFamily.BIGQUERY, SqlEngineFamily.TSQL);

  private static final Map<String, List<Held>> HOLDS_ONLY =
      Map.ofEntries(
          entry(XSD + "boolean", List.of(held(WITH_A_BOOLEAN_TYPE, ColumnDataType.BOOLEAN))),
          entry(
              XSD + "integer",
              List.of(
                  held(
                      EVERY_FAMILY,
                      ColumnDataType.TINYINT,
                      ColumnDataType.BYTEINT,
                      ColumnDataType.SMALLINT,
                      ColumnDataType.BIGINT,
                      ColumnDataType.LARGEINT),
                  held(WITH_INT_FOR_WHOLE_NUMBERS_ONLY, ColumnDataType.INT),
                  withNoFraction(
                      WITH_FINITE_FIXED_POINT, ColumnDataType.DECIMAL, ColumnDataType.NUMERIC))),
          entry(
              XSD + "decimal",
              List.of(
                  held(
                      EVERY_FAMILY,
                      ColumnDataType.TINYINT,
                      ColumnDataType.BYTEINT,
                      ColumnDataType.SMALLINT,
                      ColumnDataType.INT,
                      ColumnDataType.BIGINT,
                      ColumnDataType.LARGEINT),
                  held(WITH_FINITE_FIXED_POINT, ColumnDataType.DECIMAL, ColumnDataType.NUMERIC))),
          entry(XSD + "double", List.of(held(EVERY_FAMILY, ColumnDataType.FLOAT))),
          entry(XSD + "float", List.of()),
          entry(XSD + "string", List.of()),
          entry(XSD + "date", List.of(held(WITH_CALENDAR_VALUES_ONLY, ColumnDataType.DATE))),
          entry(XSD + "time", List.of(held(WITH_CALENDAR_VALUES_ONLY, ColumnDataType.TIME))),
          entry(
              XSD + "dateTime",
              List.of(
                  held(WITH_CALENDAR_VALUES_ONLY, ColumnDataType.DATETIME),
                  held(EnumSet.of(SqlEngineFamily.BIGQUERY), ColumnDataType.TIMESTAMP))));

  private OntologyHeldDatatypes() {}

  /**
   * One line of the table: on each of {@code families}, a column of one of {@code types} stores
   * nothing but values of the datatype.
   *
   * @param noFraction true when that is so only for a column with a scale of zero
   */
  private record Held(
      Set<SqlEngineFamily> families, Set<ColumnDataType> types, boolean noFraction) {
    boolean covers(final SqlEngineFamily family, final Column column) {
      final boolean whole = column.getScale() != null && column.getScale() == 0;
      return families.contains(family)
          && types.contains(column.getDataType())
          && (!noFraction || whole);
    }
  }

  private static Held held(
      final Set<SqlEngineFamily> families,
      final ColumnDataType first,
      final ColumnDataType... rest) {
    return new Held(families, EnumSet.of(first, rest), false);
  }

  private static Held withNoFraction(
      final Set<SqlEngineFamily> families,
      final ColumnDataType first,
      final ColumnDataType... rest) {
    return new Held(families, EnumSet.of(first, rest), true);
  }

  /** True when the table has lines for the datatype, which may be none. */
  static boolean reads(final URI datatype) {
    return HOLDS_ONLY.containsKey(datatype.toString());
  }

  /** True when every value that a column of a service of the type stores is of the datatype. */
  static boolean holdsOnly(final String serviceType, final URI datatype, final Column column) {
    final List<Held> lines = HOLDS_ONLY.getOrDefault(datatype.toString(), List.of());
    return SqlEngineFamily.forServiceType(serviceType)
        .filter(family -> lines.stream().anyMatch(line -> line.covers(family, column)))
        .isPresent();
  }
}
