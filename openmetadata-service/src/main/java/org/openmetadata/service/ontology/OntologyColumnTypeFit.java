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

import java.net.URI;
import java.util.EnumSet;
import java.util.Set;
import org.openmetadata.schema.type.ColumnDataType;

/**
 * Whether a column's type can hold the values of an XSD datatype. A datatype that is not listed
 * here fits every column, and a column type that is neither numeric, text, a date or time,
 * {@code BOOLEAN} nor {@code BIT} is never reported, since it may hold any value as text.
 */
final class OntologyColumnTypeFit {
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

  private static final Set<String> NUMERIC_DATATYPES =
      Set.of(
          "integer",
          "int",
          "long",
          "short",
          "byte",
          "nonNegativeInteger",
          "positiveInteger",
          "negativeInteger",
          "nonPositiveInteger",
          "unsignedLong",
          "unsignedInt",
          "unsignedShort",
          "unsignedByte",
          "decimal",
          "float",
          "double");

  private static final Set<String> DATE_DATATYPES = Set.of("date", "dateTime", "dateTimeStamp");
  private static final String TIME_DATATYPE = "time";
  private static final String BOOLEAN_DATATYPE = "boolean";

  private static final Set<ColumnDataType> NUMERIC =
      EnumSet.of(
          ColumnDataType.NUMBER,
          ColumnDataType.TINYINT,
          ColumnDataType.SMALLINT,
          ColumnDataType.INT,
          ColumnDataType.BIGINT,
          ColumnDataType.BYTEINT,
          ColumnDataType.LONG,
          ColumnDataType.LARGEINT,
          ColumnDataType.UINT,
          ColumnDataType.FLOAT,
          ColumnDataType.DOUBLE,
          ColumnDataType.DECIMAL,
          ColumnDataType.NUMERIC,
          ColumnDataType.MONEY);

  private static final Set<ColumnDataType> TEXT =
      EnumSet.of(
          ColumnDataType.STRING,
          ColumnDataType.CHAR,
          ColumnDataType.VARCHAR,
          ColumnDataType.TEXT,
          ColumnDataType.MEDIUMTEXT,
          ColumnDataType.NTEXT,
          ColumnDataType.CLOB);

  private static final Set<ColumnDataType> DATES =
      EnumSet.of(
          ColumnDataType.DATE,
          ColumnDataType.TIMESTAMP,
          ColumnDataType.TIMESTAMPZ,
          ColumnDataType.DATETIME);

  private static final Set<ColumnDataType> FLAGS =
      EnumSet.of(ColumnDataType.BOOLEAN, ColumnDataType.BIT);

  private OntologyColumnTypeFit() {}

  /** Whether a column of {@code type} is one a value of {@code datatype} does not fit. */
  static boolean mismatched(final URI datatype, final ColumnDataType type) {
    final Set<ColumnDataType> accepted = accepted(datatype);
    return accepted != null && judged(type) && !accepted.contains(type);
  }

  /** The column types that hold the datatype, or null when the datatype fits every column. */
  private static Set<ColumnDataType> accepted(final URI datatype) {
    final String iri = datatype.toString();
    if (OwlDatatypeSupport.isDate(iri)) {
      return DATES;
    }
    if (!iri.startsWith(XSD)) {
      return null;
    }
    final String local = iri.substring(XSD.length());
    if (NUMERIC_DATATYPES.contains(local)) {
      return NUMERIC;
    }
    if (DATE_DATATYPES.contains(local)) {
      return DATES;
    }
    if (TIME_DATATYPE.equals(local)) {
      return union(DATES, EnumSet.of(ColumnDataType.TIME));
    }
    return BOOLEAN_DATATYPE.equals(local) ? union(FLAGS, NUMERIC) : null;
  }

  private static boolean judged(final ColumnDataType type) {
    return NUMERIC.contains(type)
        || TEXT.contains(type)
        || DATES.contains(type)
        || type == ColumnDataType.TIME
        || FLAGS.contains(type);
  }

  private static Set<ColumnDataType> union(
      final Set<ColumnDataType> left, final Set<ColumnDataType> right) {
    final Set<ColumnDataType> union = EnumSet.copyOf(left);
    union.addAll(right);
    return union;
  }
}
