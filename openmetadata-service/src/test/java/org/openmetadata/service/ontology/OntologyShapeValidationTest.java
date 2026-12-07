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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;

/** What release validation says about the shapes a release holds. */
class OntologyShapeValidationTest {
  private static final OntologyRelease RELEASE =
      new OntologyRelease().withId(UUID.randomUUID()).withContentDigest("a".repeat(64));
  private static final URI PERSON = URI.create("urn:class:Person");
  private static final URI ADDRESS = URI.create("urn:class:Address");
  private static final URI NAME = URI.create("urn:property:name");
  private static final URI LIVES_AT = URI.create("urn:property:livesAt");

  @Test
  void aShapeOverDeclaredClassesAndPropertiesIsValid() {
    final var report =
        validate(
            shape(
                PERSON,
                new OntologyShapeConstraint().withId("name").withPath(NAME).withMinCount(1),
                new OntologyShapeConstraint()
                    .withId("address")
                    .withPath(LIVES_AT)
                    .withClassIri(ADDRESS)));

    assertTrue(report.getValid(), report.getViolations().toString());
  }

  @Test
  void aTargetClassThatTheReleaseDoesNotDeclareFails() {
    assertEquals(
        List.of("UNDECLARED_CLASS /targetConcept"),
        violations(
            shape(
                URI.create("urn:class:Missing"),
                new OntologyShapeConstraint().withId("name").withPath(NAME).withMinCount(1))));
  }

  @Test
  void aPathThatTheReleaseDoesNotDeclareFails() {
    assertEquals(
        List.of("UNDECLARED_PROPERTY /constraints/0/path"),
        violations(
            shape(
                PERSON,
                new OntologyShapeConstraint()
                    .withId("age")
                    .withPath(URI.create("urn:property:age"))
                    .withMinCount(1))));
  }

  @Test
  void aClassConstraintThatNamesAMissingClassFails() {
    assertEquals(
        List.of("UNDECLARED_CLASS /constraints/0/classIri"),
        violations(
            shape(
                PERSON,
                new OntologyShapeConstraint()
                    .withId("address")
                    .withPath(LIVES_AT)
                    .withClassIri(URI.create("urn:class:Missing")))));
  }

  @Test
  void aMinimumCountAboveTheMaximumFails() {
    assertEquals(
        List.of("SHAPE_CARDINALITY_CONFLICT /constraints/0"),
        violations(
            shape(
                PERSON,
                new OntologyShapeConstraint()
                    .withId("name")
                    .withPath(NAME)
                    .withMinCount(2)
                    .withMaxCount(1))));
  }

  @Test
  void anEmptyInListFails() {
    assertEquals(
        List.of("SHAPE_EMPTY_VALUE_LIST /constraints/0/in"),
        violations(
            shape(
                PERSON,
                new OntologyShapeConstraint()
                    .withId("name")
                    .withPath(NAME)
                    .withIn(List.<OntologyShapeValue>of()))));
  }

  @Test
  void aRepeatedConstraintIdFails() {
    assertEquals(
        List.of("SHAPE_INVALID_CONSTRAINT /constraints/1/id"),
        violations(
            shape(
                PERSON,
                new OntologyShapeConstraint().withId("c").withPath(NAME).withMinCount(1),
                new OntologyShapeConstraint().withId("c").withPath(NAME).withMaxCount(2))));
  }

  @Test
  void aValidShapeOverValidDefinitionsLeavesTheReportValid() {
    final var without = validate(null);
    final var with =
        validate(
            shape(
                PERSON,
                new OntologyShapeConstraint().withId("has-name").withPath(NAME).withMinCount(1),
                new OntologyShapeConstraint()
                    .withId("lives-at")
                    .withPath(LIVES_AT)
                    .withClassIri(ADDRESS)));

    assertTrue(without.getValid());
    assertTrue(with.getValid());
    assertEquals(0, without.getViolationCount());
    assertEquals(0, with.getViolationCount());
    assertEquals(List.of(), with.getViolations());
  }

  private static List<String> violations(final OntologyShape shape) {
    final var report = validate(shape);
    assertEquals(false, report.getValid());
    return report.getViolations().stream()
        .map(issue -> issue.getViolation().getCode() + " " + issue.getViolation().getPath())
        .toList();
  }

  private static org.openmetadata.schema.api.data.OntologyReleaseStructureReport validate(
      final OntologyShape shape) {
    final List<OntologyReleaseMember> members = new ArrayList<>();
    members.add(member(MemberKind.CONCEPT, concept(PERSON)));
    members.add(member(MemberKind.CONCEPT, concept(ADDRESS)));
    members.add(member(MemberKind.PROPERTY, property(NAME, OntologyPropertyKind.DATA)));
    members.add(member(MemberKind.PROPERTY, property(LIVES_AT, OntologyPropertyKind.OBJECT)));
    if (shape != null) {
      members.add(member(MemberKind.SHAPE, shape));
    }
    return OntologyStructureValidator.validate(RELEASE, members);
  }

  private static OntologyShape shape(
      final URI target, final OntologyShapeConstraint... constraints) {
    return new OntologyShape()
        .withId(UUID.randomUUID())
        .withName("PersonShape")
        .withTargetConcept(target)
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withConstraints(List.of(constraints))
        .withOntology(ontology());
  }

  private static OntologyConcept concept(final URI iri) {
    return new OntologyConcept()
        .withId(UUID.randomUUID())
        .withIri(iri)
        .withConceptType(OntologyConceptType.OWL_CLASS)
        .withOntology(ontology());
  }

  private static OntologyProperty property(final URI iri, final OntologyPropertyKind kind) {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withIri(iri)
        .withKind(kind)
        .withOntology(ontology());
  }

  private static EntityReference ontology() {
    return new EntityReference().withId(RELEASE.getId()).withType("ontology");
  }

  private static OntologyReleaseMember member(
      final MemberKind kind, final OntologyDefinition definition) {
    return OntologyReleaseManifest.member(
        RELEASE.getId(), kind, definition.getId(), OntologyReleaseContent.project(definition));
  }
}
