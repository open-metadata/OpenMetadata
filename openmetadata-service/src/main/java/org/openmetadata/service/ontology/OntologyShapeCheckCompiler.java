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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.ontology.OntologyCheckGates.isRelation;
import static org.openmetadata.service.ontology.OntologySettled.refused;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.service.ontology.OntologyCheckGates.Records;
import org.openmetadata.service.ontology.OntologyPartOutcome.Check;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotEnforceable;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotMapped;
import org.openmetadata.service.ontology.OntologyPartOutcome.TableCheck;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Place;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Subject;

/**
 * Compiles the shapes that target a class into data quality checks on the tables the class binds
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). A constraint is answered part by
 * part. A part gets a test only when the test finds a violation exactly when a record of the
 * class breaks it. Otherwise the answer says that the mapping already holds the part, that the
 * property is not mapped, or why no exact test exists.
 *
 * <p>Nothing here reads a database or a policy. The facts are the same for every caller, so the
 * answer is too, and what a caller may not view is masked afterwards.
 */
final class OntologyShapeCheckCompiler {
  static final int MOST_LISTED_VALUES = 1000;

  /** What each part of a constraint states, in the order the parts are answered. */
  private static final Map<OntologyShapePart, Function<OntologyShapeConstraint, Object>> STATED =
      stated();

  private final OntologyShapeCheckFacts facts;
  private final OntologySettled<Records> records;

  private OntologyShapeCheckCompiler(final OntologyShapeCheckFacts facts) {
    this.facts = facts;
    this.records = OntologyCheckGates.records(facts.subject());
  }

  record CompiledShape(OntologyShape shape, List<CompiledConstraint> constraints) {}

  /**
   * One constraint with the answer for each part it states.
   *
   * @param rests the ids of the tables the answer rests on: the identity table of the class, each
   *     table that binds the property, and each table a join of the property arrives at
   * @param parts one entry for each part, or one for each different answer when the tables that
   *     hold the property do not agree
   */
  record CompiledConstraint(
      OntologyShapeConstraint constraint, Set<UUID> rests, List<CompiledPart> parts) {}

  record CompiledPart(OntologyShapePart part, OntologyPartOutcome outcome) {}

  /** One constraint with its property as the version declares it and the records of the class. */
  private record Asked(
      OntologyShapeConstraint constraint, OntologyProperty property, Records records) {}

  static List<CompiledShape> compile(
      final OntologyShapeCheckFacts facts, final List<OntologyShape> shapes) {
    final OntologyShapeCheckCompiler compiler = new OntologyShapeCheckCompiler(facts);
    return shapes.stream()
        .map(
            shape ->
                new CompiledShape(
                    shape,
                    listOrEmpty(shape.getConstraints()).stream()
                        .map(compiler::constraint)
                        .toList()))
        .toList();
  }

  private static Map<OntologyShapePart, Function<OntologyShapeConstraint, Object>> stated() {
    final Map<OntologyShapePart, Function<OntologyShapeConstraint, Object>> stated =
        new EnumMap<>(OntologyShapePart.class);
    stated.put(OntologyShapePart.MIN_COUNT, OntologyShapeConstraint::getMinCount);
    stated.put(OntologyShapePart.MAX_COUNT, OntologyShapeConstraint::getMaxCount);
    stated.put(OntologyShapePart.CLASS, OntologyShapeConstraint::getClassIri);
    stated.put(OntologyShapePart.DATATYPE, OntologyShapeConstraint::getDatatypeIri);
    stated.put(
        OntologyShapePart.RANGE,
        constraint ->
            constraint.getMinInclusive() == null
                ? constraint.getMaxInclusive()
                : constraint.getMinInclusive());
    stated.put(OntologyShapePart.IN, OntologyShapeConstraint::getIn);
    stated.put(OntologyShapePart.PATTERN, OntologyShapeConstraint::getPattern);
    return stated;
  }

  private CompiledConstraint constraint(final OntologyShapeConstraint constraint) {
    final OntologyProperty property = facts.properties().get(constraint.getPath());
    final List<Place> places =
        property == null ? List.of() : facts.subject().places(property.getId());
    final List<CompiledPart> parts = new ArrayList<>();
    STATED.forEach(
        (part, value) -> {
          if (value.apply(constraint) != null) {
            answers(part, constraint, property, places)
                .forEach(outcome -> parts.add(new CompiledPart(part, outcome)));
          }
        });
    return new CompiledConstraint(constraint, rests(property), List.copyOf(parts));
  }

  /**
   * A table with no role is among them when it binds the property, because the answer says that
   * the class binds the property there.
   */
  private Set<UUID> rests(final OntologyProperty property) {
    final Set<UUID> rests = new LinkedHashSet<>();
    final Subject subject = facts.subject();
    subject.identity().ifPresent(identity -> rests.add(identity.row().assetId()));
    final List<Place> bindings =
        property == null ? List.<Place>of() : subject.bindings(property.getId());
    for (final Place place : bindings) {
      rests.add(place.holder().row().assetId());
      if (place.binding().getJoin() != null
          && place.binding().getJoin().getTargetAssetId() != null) {
        rests.add(place.binding().getJoin().getTargetAssetId());
      }
    }
    return rests;
  }

  private List<OntologyPartOutcome> answers(
      final OntologyShapePart part,
      final OntologyShapeConstraint constraint,
      final OntologyProperty property,
      final List<Place> places) {
    if (property == null) {
      return List.of(new NotMapped());
    }
    if (places.isEmpty()) {
      return List.of(unmapped(property));
    }
    if (part == OntologyShapePart.MIN_COUNT && constraint.getMinCount() == 0) {
      return List.of(new HeldByMapping());
    }
    return switch (records) {
      case OntologySettled.Refused<Records> none -> List.of(new NotEnforceable(none.reason()));
      case OntologySettled.Value<Records> found -> merged(
          settled(part, new Asked(constraint, property, found.value()), places));
    };
  }

  /**
   * The answer for a property that no identity or contributing table of the class holds. A table
   * with no role holds no value of a record, so a class that binds the property only there has
   * the property and no records to check it on.
   */
  private OntologyPartOutcome unmapped(final OntologyProperty property) {
    final Subject subject = facts.subject();
    if (subject.binds(property.getId())) {
      return subject.identity().isEmpty()
          ? new NotEnforceable(OntologyShapeCheckReason.NO_IDENTITY_TABLE)
          : new NotMapped();
    }
    return isRelation(property) && facts.boundOnInverse().contains(property.getId())
        ? new NotEnforceable(OntologyShapeCheckReason.BOUND_ON_INVERSE)
        : new NotMapped();
  }

  private List<OntologySettled<OntologyPartOutcome>> settled(
      final OntologyShapePart part, final Asked asked, final List<Place> places) {
    final OntologyShapeConstraint constraint = asked.constraint();
    final Records found = asked.records();
    return switch (part) {
      case MIN_COUNT, MAX_COUNT -> List.of(counted(part, asked, places));
      case CLASS -> eachRelation(asked, places);
      case DATATYPE -> eachData(
          asked,
          places,
          place -> OntologyShapeValueRules.datatype(constraint.getDatatypeIri(), place));
      case RANGE -> eachData(
          asked, places, place -> OntologyShapeValueRules.range(constraint, found, place));
      case IN -> listed(asked, places);
      case PATTERN -> eachData(
          asked,
          places,
          place -> OntologyShapeValueRules.pattern(constraint.getPattern(), found, place));
    };
  }

  /** A count over several columns is a count over all of them at once, which no test makes. */
  private static OntologySettled<OntologyPartOutcome> counted(
      final OntologyShapePart part, final Asked asked, final List<Place> places) {
    if (places.size() > 1) {
      return refused(OntologyShapeCheckReason.SEVERAL_TABLES);
    }
    final OntologyShapeConstraint constraint = asked.constraint();
    return OntologyShapeCardinalityRules.values(
            asked.records(), asked.property(), places.getFirst())
        .then(
            values ->
                part == OntologyShapePart.MIN_COUNT
                    ? OntologyShapeCardinalityRules.atLeast(constraint.getMinCount(), values)
                    : OntologyShapeCardinalityRules.atMost(constraint.getMaxCount(), values));
  }

  private List<OntologySettled<OntologyPartOutcome>> eachRelation(
      final Asked asked, final List<Place> places) {
    if (!isRelation(asked.property())) {
      return List.of(refused(OntologyShapeCheckReason.NOT_A_RELATION));
    }
    return places.stream()
        .map(
            place ->
                OntologyShapeCardinalityRules.values(asked.records(), asked.property(), place)
                    .then(
                        values ->
                            OntologyShapeCardinalityRules.reaches(
                                values, facts.targets().get(asked.constraint().getClassIri()))))
        .toList();
  }

  private static List<OntologySettled<OntologyPartOutcome>> eachData(
      final Asked asked,
      final List<Place> places,
      final Function<Place, OntologySettled<OntologyPartOutcome>> rule) {
    return isRelation(asked.property())
        ? List.of(refused(OntologyShapeCheckReason.NOT_A_DATA_PROPERTY))
        : places.stream().map(rule).toList();
  }

  /** A list that names a record compares records, and a column holds no record to compare. */
  private static List<OntologySettled<OntologyPartOutcome>> listed(
      final Asked asked, final List<Place> places) {
    final List<OntologyShapeValue> list = listOrEmpty(asked.constraint().getIn());
    if (list.stream().anyMatch(item -> item.getIri() != null)) {
      return List.of(refused(OntologyShapeCheckReason.VALUES_ARE_RECORDS));
    }
    if (list.size() > MOST_LISTED_VALUES) {
      return List.of(refused(OntologyShapeCheckReason.TOO_MANY_VALUES));
    }
    return eachData(
        asked, places, place -> OntologyShapeValueRules.in(list, asked.records(), place));
  }

  /**
   * One entry when every table gives the same answer: the tests of all of them together, or the
   * one answer they share. Otherwise the tests first, then each other answer once.
   */
  private static List<OntologyPartOutcome> merged(
      final List<OntologySettled<OntologyPartOutcome>> settled) {
    final List<OntologyPartOutcome> outcomes =
        settled.stream().map(OntologyShapeCheckCompiler::outcome).toList();
    final List<TableCheck> checks =
        outcomes.stream()
            .filter(Check.class::isInstance)
            .flatMap(outcome -> ((Check) outcome).checks().stream())
            .toList();
    final List<OntologyPartOutcome> merged = new ArrayList<>();
    if (!checks.isEmpty()) {
      merged.add(new Check(checks));
    }
    outcomes.stream()
        .filter(outcome -> !(outcome instanceof Check))
        .distinct()
        .forEach(merged::add);
    return List.copyOf(merged);
  }

  private static OntologyPartOutcome outcome(final OntologySettled<OntologyPartOutcome> settled) {
    return switch (settled) {
      case OntologySettled.Value<OntologyPartOutcome> found -> found.value();
      case OntologySettled.Refused<OntologyPartOutcome> none -> new NotEnforceable(none.reason());
    };
  }
}
