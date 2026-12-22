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

import static org.openmetadata.service.ontology.OntologySettled.of;
import static org.openmetadata.service.ontology.OntologySettled.refused;
import static org.openmetadata.service.ontology.OntologySettled.when;

import java.net.URI;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyCheckGates.Records;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideList;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideRange;
import org.openmetadata.service.ontology.OntologyCheckProbe.Unmatched;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Place;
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
  private static final String TRUE = "true";
  private static final String FALSE = "false";

  private static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";

  /** The datatypes of a literal that carries a language tag, which no column value has. */
  private static final Set<String> TAGGED = Set.of(RDF + "langString", RDF + "PlainLiteral");

  private static final Set<Kind> ORDERED =
      EnumSet.of(Kind.WHOLE, Kind.DECIMAL, Kind.DATE, Kind.TIME, Kind.TIMESTAMP);

  /** The one service type whose engine was run against every construct a pattern may use. */
  private static final String MATCHES_AS_SHACL_DOES = DatabaseServiceType.Postgres.value();

  private OntologyShapeValueRules() {}

  /** The bounds of a range as values of the column. A range has at least one. */
  private record Bounds(Optional<TypedValue> min, Optional<TypedValue> max) {}

  /** Every value that the column can store is a value of the datatype, so no test is needed. */
  static OntologySettled<OntologyPartOutcome> datatype(final URI datatype, final Place place) {
    return OntologyCheckGates.column(place)
        .then(
            column ->
                OntologyHeldDatatypes.reads(datatype)
                    ? when(
                        OntologyHeldDatatypes.holdsOnly(
                            place.holder().serviceType(), datatype, column),
                        new HeldByMapping(),
                        OntologyShapeCheckReason.DATATYPE_MISMATCH)
                    : refused(OntologyShapeCheckReason.DATATYPE_NOT_SUPPORTED));
  }

  /** Every value lies between the bounds of the constraint, which are part of the range. */
  static OntologySettled<OntologyPartOutcome> range(
      final OntologyShapeConstraint constraint, final Records records, final Place place) {
    final List<String> path = place.binding().getColumnPath();
    return OntologyCheckGates.column(place)
        .then(column -> bounds(column, constraint))
        .then(
            bounds ->
                OntologyCheckGates.route(records, place)
                    .then(OntologyCheckGates::reach)
                    .map(reach -> new OutsideRange(reach, path, bounds.min(), bounds.max())))
        .map(probe -> check(place, probe));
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

  /** Every value is one of the listed literals. */
  static OntologySettled<OntologyPartOutcome> in(
      final List<OntologyShapeValue> list, final Records records, final Place place) {
    final List<String> path = place.binding().getColumnPath();
    return OntologyCheckGates.column(place)
        .then(column -> listed(column, list))
        .then(
            values ->
                OntologyCheckGates.route(records, place)
                    .then(OntologyCheckGates::reach)
                    .map(reach -> new OutsideList(reach, path, values)))
        .map(probe -> check(place, probe));
  }

  private static OntologySettled<List<TypedValue>> listed(
      final Column column, final List<OntologyShapeValue> list) {
    if (TypedValues.kind(column).isEmpty()) {
      return refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED);
    }
    return OntologySettled.all(
        list.stream().map(item -> value(column, item.getLiteral())).toList());
  }

  /**
   * Every value matches the pattern. An engine gets a statement only where it was run against
   * every construct that {@link OntologyPortablePattern} lets through, so the service type is
   * asked first and a pattern has one answer on every other one.
   */
  static OntologySettled<OntologyPartOutcome> pattern(
      final String pattern, final Records records, final Place place) {
    if (!MATCHES_AS_SHACL_DOES.equals(records.identity().table().serviceType())) {
      return refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED);
    }
    final List<String> path = place.binding().getColumnPath();
    return OntologyCheckGates.column(place)
        .then(column -> matched(column, pattern))
        .then(
            written ->
                OntologyCheckGates.route(records, place)
                    .then(OntologyCheckGates::reach)
                    .map(reach -> new Unmatched(reach, path, written)))
        .map(probe -> check(place, probe));
  }

  /**
   * The pattern as a text value that the engine matches the column with. A {@code CHAR} column
   * pads its values with spaces, and nothing says whether a pattern is asked of the padding too.
   */
  private static OntologySettled<TypedValue> matched(final Column column, final String pattern) {
    final boolean text = TypedValues.kind(column).filter(Kind.TEXT::equals).isPresent();
    if (!text || column.getDataType() == ColumnDataType.CHAR) {
      return refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED);
    }
    return OntologyPortablePattern.forPostgres(pattern)
        .flatMap(written -> text(column, written))
        .map(OntologySettled::of)
        .orElseGet(() -> refused(OntologyShapeCheckReason.PATTERN_NOT_PORTABLE));
  }

  /** Empty when the text is longer than a statement takes. */
  private static Optional<TypedValue> text(final Column column, final String text) {
    try {
      return Optional.of(TypedValues.value(column, text));
    } catch (final BadRequestException tooLong) {
      return Optional.empty();
    }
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

  private static OntologyPartOutcome check(final Place place, final OntologyCheckProbe probe) {
    return OntologyCheckGates.check(place, List.of(place.binding().getColumnPath()), probe);
  }
}
