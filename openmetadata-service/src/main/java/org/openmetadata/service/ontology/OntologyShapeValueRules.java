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

import static org.openmetadata.service.ontology.OntologyBuiltinTest.parameter;
import static org.openmetadata.service.ontology.OntologySettled.of;
import static org.openmetadata.service.ontology.OntologySettled.refused;
import static org.openmetadata.service.ontology.OntologySettled.when;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyCheckGates.Records;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideList;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideRange;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyPartOutcome.Test;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Place;
import org.openmetadata.service.ontology.sql.ParsedValue;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedValue;
import org.openmetadata.service.ontology.sql.TypedValues;
import org.openmetadata.service.ontology.sql.TypedValues.Kind;

/**
 * How the parts of a constraint that ask about each value of a data property are checked at one
 * place: {@code datatype}, {@code range}, {@code in} and {@code pattern}
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). A null is no value, so it breaks
 * none of them. A value of a constraint is read as a value of the column it is compared with, and
 * the comparison is the engine's own.
 */
final class OntologyShapeValueRules {
  private static final String MIN_VALUE = "minValue";
  private static final String MAX_VALUE = "maxValue";
  private static final String ALLOWED_VALUES = "allowedValues";
  private static final String MATCH_ENUM = "matchEnum";
  private static final String REGEX = "regex";
  private static final String TRUE = "true";
  private static final String FALSE = "false";

  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
  private static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";

  /** The datatypes of a literal that carries a language tag, which no column value has. */
  private static final Set<String> TAGGED = Set.of(RDF + "langString", RDF + "PlainLiteral");

  private static final Set<Kind> ORDERED =
      EnumSet.of(Kind.WHOLE, Kind.DECIMAL, Kind.DATE, Kind.TIME, Kind.TIMESTAMP);
  private static final Set<Kind> NUMBERS = EnumSet.of(Kind.WHOLE, Kind.DECIMAL);
  private static final Set<Kind> LISTED_BY_A_COLUMN_TEST = EnumSet.of(Kind.TEXT, Kind.WHOLE);
  private static final Set<ColumnConstraint> NEVER_NULL =
      EnumSet.of(ColumnConstraint.NOT_NULL, ColumnConstraint.PRIMARY_KEY);

  private static final Set<ColumnDataType> WHOLE_TYPES =
      EnumSet.of(
          ColumnDataType.TINYINT,
          ColumnDataType.BYTEINT,
          ColumnDataType.SMALLINT,
          ColumnDataType.INT,
          ColumnDataType.BIGINT,
          ColumnDataType.LARGEINT);
  private static final Set<ColumnDataType> FIXED_POINT_TYPES =
      EnumSet.of(ColumnDataType.DECIMAL, ColumnDataType.NUMERIC, ColumnDataType.NUMBER);

  /**
   * The columns whose every value is a value of a datatype, by datatype IRI. A fixed-point column
   * with a scale of zero holds whole numbers only, and a whole-number column holds decimals.
   */
  private static final Map<String, Predicate<Column>> HOLDS_ONLY =
      Map.of(
          XSD + "string",
          ofTypes(
              ColumnDataType.VARCHAR,
              ColumnDataType.CHAR,
              ColumnDataType.STRING,
              ColumnDataType.TEXT,
              ColumnDataType.MEDIUMTEXT,
              ColumnDataType.ENUM),
          XSD + "boolean",
          ofTypes(ColumnDataType.BOOLEAN),
          XSD + "integer",
          column -> WHOLE_TYPES.contains(column.getDataType()) || isFixedPoint(column, true),
          XSD + "decimal",
          column -> WHOLE_TYPES.contains(column.getDataType()) || isFixedPoint(column, false),
          XSD + "double",
          ofTypes(ColumnDataType.DOUBLE, ColumnDataType.FLOAT),
          XSD + "float",
          ofTypes(ColumnDataType.FLOAT),
          XSD + "date",
          ofTypes(ColumnDataType.DATE),
          XSD + "time",
          ofTypes(ColumnDataType.TIME),
          XSD + "dateTime",
          ofTypes(ColumnDataType.TIMESTAMP, ColumnDataType.TIMESTAMPZ, ColumnDataType.DATETIME));

  private OntologyShapeValueRules() {}

  /** The bounds of a range as values of the column. A range has at least one. */
  private record Bounds(Optional<TypedValue> min, Optional<TypedValue> max) {
    boolean fitDoubles() {
      return min.map(OntologyShapeValueRules::fitsADouble).orElse(true)
          && max.map(OntologyShapeValueRules::fitsADouble).orElse(true);
    }
  }

  private static Predicate<Column> ofTypes(
      final ColumnDataType first, final ColumnDataType... rest) {
    final Set<ColumnDataType> types = EnumSet.of(first, rest);
    return column -> types.contains(column.getDataType());
  }

  private static boolean isFixedPoint(final Column column, final boolean wholeOnly) {
    final boolean noFraction = column.getScale() != null && column.getScale() == 0;
    return FIXED_POINT_TYPES.contains(column.getDataType()) && (!wholeOnly || noFraction);
  }

  /** Every value of the column is a value of the datatype, so nothing is left to test. */
  static OntologySettled<OntologyPartOutcome> datatype(final URI datatype, final Place place) {
    final Predicate<Column> holdsOnly = HOLDS_ONLY.get(datatype.toString());
    return OntologyCheckGates.column(place)
        .then(
            column ->
                holdsOnly == null
                    ? refused(OntologyShapeCheckReason.DATATYPE_NOT_SUPPORTED)
                    : when(
                        holdsOnly.test(column),
                        new HeldByMapping(),
                        OntologyShapeCheckReason.DATATYPE_MISMATCH));
  }

  /** Every value lies between the bounds of the constraint, which are part of the range. */
  static OntologySettled<OntologyPartOutcome> range(
      final OntologyShapeConstraint constraint, final Records records, final Place place) {
    return OntologyCheckGates.column(place)
        .then(
            column ->
                bounds(column, constraint).then(bounds -> ranged(records, place, column, bounds)));
  }

  private static OntologySettled<Bounds> bounds(
      final Column column, final OntologyShapeConstraint constraint) {
    if (TypedValues.kind(column).filter(ORDERED::contains).isEmpty()) {
      return refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED);
    }
    return bound(column, constraint.getMinInclusive())
        .then(min -> bound(column, constraint.getMaxInclusive()).map(max -> new Bounds(min, max)));
  }

  private static OntologySettled<Optional<TypedValue>> bound(
      final Column column, final OntologyLiteral literal) {
    return literal == null ? of(Optional.empty()) : value(column, literal).map(Optional::of);
  }

  private static OntologySettled<OntologyPartOutcome> ranged(
      final Records records, final Place place, final Column column, final Bounds bounds) {
    final List<String> path = place.binding().getColumnPath();
    final boolean number = TypedValues.kind(column).filter(NUMBERS::contains).isPresent();
    if (number && bounds.fitDoubles() && takes(OntologyBuiltinTest.BETWEEN, records, place)) {
      return of(columnTest(OntologyBuiltinTest.BETWEEN, place, between(bounds)));
    }
    return OntologyCheckGates.route(records, place)
        .then(OntologyCheckGates::reach)
        .map(reach -> generated(place, new OutsideRange(reach, path, bounds.min(), bounds.max())));
  }

  private static List<TestCaseParameterValue> between(final Bounds bounds) {
    final List<TestCaseParameterValue> parameters = new ArrayList<>();
    bounds.min().ifPresent(min -> parameters.add(parameter(MIN_VALUE, min.source())));
    bounds.max().ifPresent(max -> parameters.add(parameter(MAX_VALUE, max.source())));
    return List.copyOf(parameters);
  }

  /** The range test reads its bounds as doubles, so a bound must be one exactly. */
  private static boolean fitsADouble(final TypedValue bound) {
    final BigDecimal exact =
        switch (bound.parsed()) {
          case ParsedValue.WholeNumber whole -> new BigDecimal(whole.value());
          case ParsedValue.DecimalNumber decimal -> decimal.value();
          default -> null;
        };
    return exact != null
        && Double.isFinite(exact.doubleValue())
        && new BigDecimal(exact.doubleValue()).compareTo(exact) == 0;
  }

  /** Every value is one of the listed literals. */
  static OntologySettled<OntologyPartOutcome> in(
      final List<OntologyShapeValue> list, final Records records, final Place place) {
    return OntologyCheckGates.column(place)
        .then(
            column ->
                listed(column, list).then(values -> listTest(records, place, column, values)));
  }

  private static OntologySettled<List<TypedValue>> listed(
      final Column column, final List<OntologyShapeValue> list) {
    if (TypedValues.kind(column).isEmpty()) {
      return refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED);
    }
    return OntologySettled.all(
        list.stream().map(item -> value(column, item.getLiteral())).toList());
  }

  private static OntologySettled<OntologyPartOutcome> listTest(
      final Records records,
      final Place place,
      final Column column,
      final List<TypedValue> values) {
    final boolean listable =
        TypedValues.kind(column).filter(LISTED_BY_A_COLUMN_TEST::contains).isPresent()
            && NEVER_NULL.contains(column.getConstraint())
            && !values.isEmpty();
    if (listable && takes(OntologyBuiltinTest.IN_SET, records, place)) {
      return of(columnTest(OntologyBuiltinTest.IN_SET, place, inSet(values)));
    }
    return OntologyCheckGates.route(records, place)
        .then(OntologyCheckGates::reach)
        .map(
            reach ->
                generated(place, new OutsideList(reach, place.binding().getColumnPath(), values)));
  }

  /**
   * The parameters of the set test. With {@code matchEnum} it fails for every row whose value is
   * not listed, and without it for no row as long as one listed value occurs.
   */
  private static List<TestCaseParameterValue> inSet(final List<TypedValue> values) {
    final List<Object> allowed =
        values.stream()
            .map(
                value ->
                    value.parsed() instanceof ParsedValue.WholeNumber whole
                        ? (Object) whole.value()
                        : value.source())
            .toList();
    return List.of(
        parameter(ALLOWED_VALUES, JsonUtils.pojoToJson(allowed)), parameter(MATCH_ENUM, TRUE));
  }

  /**
   * Every value matches the pattern. Only the regex test can say so, and it reads rows, so the
   * table must be simple.
   */
  static OntologySettled<OntologyPartOutcome> pattern(
      final String pattern, final Records records, final Place place) {
    return OntologyCheckGates.column(place)
        .then(column -> matched(pattern, records, place, column))
        .map(
            family ->
                columnTest(
                    OntologyBuiltinTest.MATCH_REGEX, place, List.of(parameter(REGEX, pattern))));
  }

  private static OntologySettled<SqlEngineFamily> matched(
      final String pattern, final Records records, final Place place, final Column column) {
    final boolean text = TypedValues.kind(column).filter(Kind.TEXT::equals).isPresent();
    final List<String> path = place.binding().getColumnPath();
    if (!text || !OntologyBuiltinTest.MATCH_REGEX.takes(path, column)) {
      return refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED);
    }
    if (!place.onIdentity() || !records.simple()) {
      return refused(OntologyShapeCheckReason.TABLE_NOT_SIMPLE);
    }
    return SqlEngineFamily.forServiceType(place.holder().serviceType())
        .filter(family -> family != SqlEngineFamily.TSQL)
        .map(
            family ->
                when(
                    OntologyPortablePattern.reads(pattern, family),
                    family,
                    OntologyShapeCheckReason.PATTERN_NOT_PORTABLE))
        .orElseGet(() -> refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED));
  }

  /** One literal of a constraint as a value of the column. */
  private static OntologySettled<TypedValue> value(
      final Column column, final OntologyLiteral literal) {
    final boolean unreadable =
        literal == null
            || literal.getDatatypeIri() != null
                && TAGGED.contains(literal.getDatatypeIri().toString());
    if (unreadable) {
      return refused(OntologyShapeCheckReason.VALUE_DOES_NOT_FIT_COLUMN);
    }
    try {
      return of(TypedValues.value(column, written(column, literal.getValue())));
    } catch (final BadRequestException unparsed) {
      return refused(OntologyShapeCheckReason.VALUE_DOES_NOT_FIT_COLUMN);
    }
  }

  /** A literal is text, and a boolean column takes the JSON values true and false. */
  private static Object written(final Column column, final String text) {
    final boolean bool = TypedValues.kind(column).filter(Kind.BOOL::equals).isPresent();
    if (bool && (TRUE.equals(text) || FALSE.equals(text))) {
      return Boolean.valueOf(text);
    }
    return text;
  }

  /** True when a column test on the place reads exactly the records and the definition takes it. */
  private static boolean takes(
      final OntologyBuiltinTest test, final Records records, final Place place) {
    final List<String> path = place.binding().getColumnPath();
    return place.onIdentity()
        && records.simple()
        && test.takes(path, OntologyBindingRules.resolveColumn(place.holder().table(), path));
  }

  private static OntologyPartOutcome columnTest(
      final OntologyBuiltinTest test,
      final Place place,
      final List<TestCaseParameterValue> parameters) {
    final List<String> path = place.binding().getColumnPath();
    return OntologyCheckGates.check(
        place,
        List.of(path),
        test.on(place.holder().table(), path.getFirst(), parameters),
        List.of(place.holder()));
  }

  private static OntologyPartOutcome generated(final Place place, final OntologyCheckProbe probe) {
    return OntologyCheckGates.check(
        place,
        List.of(place.binding().getColumnPath()),
        new Test.Generated(probe),
        OntologyCheckGates.read(probe.reach()));
  }
}
