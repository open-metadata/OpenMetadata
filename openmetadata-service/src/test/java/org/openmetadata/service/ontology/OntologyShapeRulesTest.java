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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyProfileViolation;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.service.exception.BadRequestException;

class OntologyShapeRulesTest {
  private static final URI NAME = URI.create("urn:property:name");

  @Test
  void aShapeWithSatisfiableConstraintsHasNoFindings() {
    final OntologyShape shape =
        shape(
            constraint("name-required").withMinCount(1).withMaxCount(1),
            constraint("name-pattern").withPattern("^[A-Z][a-z]+$"),
            constraint("name-values")
                .withIn(
                    List.of(
                        new OntologyShapeValue().withLiteral(new OntologyLiteral().withValue("A")),
                        new OntologyShapeValue().withIri(URI.create("urn:value:b")))));

    assertEquals(List.of(), validate(shape));
  }

  @Test
  void aMinimumAboveTheMaximumCanNeverBeSatisfied() {
    final var findings = validate(shape(constraint("c1").withMinCount(3).withMaxCount(2)));

    assertEquals(
        List.of(
            "SHAPE_CARDINALITY_CONFLICT /constraints/0: minCount 3 is above maxCount 2, so no value count satisfies the constraint"),
        findings);
  }

  @Test
  void anEmptyInListCanNeverBeSatisfied() {
    final var findings = validate(shape(constraint("c1").withIn(List.of())));

    assertEquals(
        List.of(
            "SHAPE_EMPTY_VALUE_LIST /constraints/0/in: An in list names at least one value, or no value satisfies the constraint"),
        findings);
  }

  @Test
  void aShapeWithMoreConstraintsThanTheCapIsRefusedAtSave() {
    final OntologyShapeConstraint[] constraints =
        java.util.stream.IntStream.rangeClosed(0, OntologyShapeRules.MAX_CONSTRAINTS)
            .mapToObj(index -> constraint("c" + index).withMinCount(1))
            .toArray(OntologyShapeConstraint[]::new);

    final BadRequestException refused =
        assertThrows(
            BadRequestException.class, () -> OntologyShapeRules.requireValid(shape(constraints)));

    assertEquals("/constraints: A shape holds at most 200 constraints: 201", refused.getMessage());
    assertEquals(
        List.of(),
        validate(
            shape(
                java.util.stream.IntStream.range(0, OntologyShapeRules.MAX_CONSTRAINTS)
                    .mapToObj(index -> constraint("c" + index).withMinCount(1))
                    .toArray(OntologyShapeConstraint[]::new))));
  }

  @Test
  void aShapeOverTheMemberSizeLimitIsRefusedAtSave() {
    final OntologyShape shape = shape(constraint("c1").withMinCount(1));
    shape.setDescription("x".repeat(OntologyReleaseManifest.MAX_MEMBER_BYTES));

    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> OntologyShapeRules.requireValid(shape));

    assertEquals("An ontology definition exceeds the 1 MiB member limit", refused.getMessage());
    shape.setDescription("x".repeat(1000));
    OntologyShapeRules.requireValid(shape);
  }

  @Test
  void aRepeatedConstraintIdIsRefused() {
    final var findings =
        validate(shape(constraint("c1").withMinCount(1), constraint("c1").withMaxCount(2)));

    assertEquals(
        List.of(
            "SHAPE_INVALID_CONSTRAINT /constraints/1/id: A constraint id is unique within its shape: c1"),
        findings);
  }

  @Test
  void aConstraintThatStatesNothingIsRefused() {
    final var findings = validate(shape(constraint("c1")));

    assertEquals(1, findings.size());
    assertTrue(findings.getFirst().startsWith("SHAPE_INVALID_CONSTRAINT /constraints/0: "));
  }

  @Test
  void anIdOutsideTheAllowedAlphabetIsRefused() {
    assertEquals(
        1, validate(shape(constraint("has space").withMinCount(1))).size(), "space in the id");
    assertEquals(1, validate(shape(constraint("-leading").withMinCount(1))).size(), "leading dash");
    assertEquals(
        1, validate(shape(constraint("x".repeat(65)).withMinCount(1))).size(), "65 characters");
  }

  @Test
  void aRelativeIriIsRefused() {
    final OntologyShape shape =
        shape(constraint("c1").withMinCount(1).withPath(URI.create("relative")));
    shape.setTargetConcept(URI.create("AlsoRelative"));

    assertEquals(
        List.of(
            "SHAPE_INVALID_CONSTRAINT /targetConcept: An IRI must be absolute: AlsoRelative",
            "SHAPE_INVALID_CONSTRAINT /constraints/0/path: An IRI must be absolute: relative"),
        validate(shape));
  }

  @Test
  void aPatternThatDoesNotCompileIsRefused() {
    final var findings = validate(shape(constraint("c1").withPattern("[unclosed")));

    assertEquals(1, findings.size());
    assertTrue(
        findings.getFirst().startsWith("SHAPE_INVALID_CONSTRAINT /constraints/0/pattern: "),
        findings.getFirst());
  }

  @Test
  void anInValueNeedsExactlyOneOfAnIriOrALiteral() {
    final var both =
        new OntologyShapeValue()
            .withIri(URI.create("urn:v"))
            .withLiteral(new OntologyLiteral().withValue("v"));
    final var findings =
        validate(shape(constraint("c1").withIn(List.of(both, new OntologyShapeValue()))));

    assertEquals(
        List.of(
            "SHAPE_INVALID_CONSTRAINT /constraints/0/in/0: An in value is exactly one of an iri or a literal",
            "SHAPE_INVALID_CONSTRAINT /constraints/0/in/1: An in value is exactly one of an iri or a literal"),
        findings);
  }

  @Test
  void savingASatisfiableShapeThrowsNothingAndAnInvalidOneNamesTheFirstProblem() {
    OntologyShapeRules.requireValid(shape(constraint("c1").withMinCount(1)));

    final var refused =
        assertThrows(
            BadRequestException.class,
            () ->
                OntologyShapeRules.requireValid(
                    shape(constraint("c1").withMinCount(2).withMaxCount(1))));
    assertEquals(
        "/constraints/0: minCount 2 is above maxCount 1, so no value count satisfies the constraint",
        refused.getMessage());
  }

  private static List<String> validate(final OntologyShape shape) {
    return OntologyShapeRules.validate(shape).stream()
        .map(OntologyShapeRulesTest::describe)
        .toList();
  }

  private static String describe(final OntologyProfileViolation violation) {
    return violation.getCode() + " " + violation.getPath() + ": " + violation.getMessage();
  }

  private static OntologyShape shape(final OntologyShapeConstraint... constraints) {
    return new OntologyShape()
        .withId(UUID.randomUUID())
        .withName("PersonShape")
        .withTargetConcept(URI.create("urn:class:Person"))
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withConstraints(List.of(constraints));
  }

  private static OntologyShapeConstraint constraint(final String id) {
    return new OntologyShapeConstraint().withId(id).withPath(NAME);
  }
}
