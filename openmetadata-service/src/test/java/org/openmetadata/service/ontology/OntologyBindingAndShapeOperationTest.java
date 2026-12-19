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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyChangeEvidence;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationState;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyColumnBindingChange;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeBasis;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.utils.JsonUtils;

/** The rules a change set applies to binding and shape operations whenever it is saved. */
class OntologyBindingAndShapeOperationTest {
  private static final UUID ONTOLOGY_ID = UUID.fromString("2ecf752a-956d-4a44-95ec-cce029f5c1d7");
  private static final UUID OPERATION_ID = UUID.fromString("7a1c0f5e-3f0b-4f43-9a5c-6a0d6de0b001");
  private static final UUID TABLE_ID = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0002");
  private static final UUID ORDERS_TABLE_ID =
      UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0003");
  private static final URI CUSTOMER = URI.create("https://example.org/sales/Customer");
  private static final URI EMAIL = URI.create("https://example.org/sales/email");
  private static final URI PLACED = URI.create("https://example.org/sales/placed");
  private static final String REFUSED = "Ontology operation '" + OPERATION_ID + "' is invalid: ";

  @Test
  void aDraftCarriesAClassAPropertyABindingAndAShape() {
    final OntologyChangeSet draft =
        draft(
            classOperation(),
            propertyOperation(),
            binding(change -> {}),
            shape(shape -> {}).withId(UUID.randomUUID()));

    OntologyChangeSetValidator.normalizeAndValidate(draft);

    assertEquals(
        List.of(
            OntologyChangeOperationState.ACTIVE,
            OntologyChangeOperationState.ACTIVE,
            OntologyChangeOperationState.ACTIVE,
            OntologyChangeOperationState.ACTIVE),
        draft.getOperations().stream().map(OntologyChangeOperation::getState).toList());
  }

  @Test
  void aBindingOperationRequiresItsBindingAndNoOtherPayload() {
    final OntologyChangeOperation missing = binding(change -> {}).withBinding(null);
    final OntologyChangeOperation two =
        binding(change -> {}).withConcept(classOperation().getConcept());

    assertRefused(REFUSED + "operation UPSERT_BINDING requires exactly one binding", missing);
    assertRefused(REFUSED + "operation UPSERT_BINDING requires exactly one binding", two);
  }

  @Test
  void aBindingOperationNamesItsTableInItsPayload() {
    assertRefused(
        REFUSED + "a binding operation names its table in its payload, not in targetId",
        binding(change -> {}).withTargetId(TABLE_ID));
    assertRefused(
        REFUSED + "a binding requires a tableId", binding(change -> change.setTableId(null)));
  }

  @Test
  void aBindingNamesItsClassAndPropertiesByAbsoluteIri() {
    assertRefused(
        REFUSED + "Ontology classIri must be an absolute IRI",
        binding(change -> change.setClassIri(URI.create("Customer"))));
    assertRefused(
        REFUSED + "Ontology classIri must be an absolute IRI",
        binding(change -> change.setClassIri(null)));
    assertRefused(
        REFUSED + "Ontology propertyIri must be an absolute IRI",
        binding(change -> change.getColumns().getFirst().setPropertyIri(URI.create("email"))));
  }

  @Test
  void aBindingRevisionIsAWholeNumber() {
    assertRefused(
        REFUSED + "baseVersion is the whole binding revision the operation was built against",
        binding(change -> {}).withBaseVersion(1.5));
    assertRefused(
        REFUSED + "baseVersion is the whole binding revision the operation was built against",
        binding(change -> {}).withBaseVersion(-1.0));

    final OntologyChangeSet draft = draft(binding(change -> {}).withBaseVersion(3.0));
    OntologyChangeSetValidator.normalizeAndValidate(draft);
    assertEquals(3L, OntologyBindingChanges.builtAgainst(draft.getOperations().getFirst()));
  }

  @Test
  void aBindingPassesTheRulesOfTheBindingsApiOnItsFields() {
    assertRefused(
        REFUSED
            + "A role and a subject key are set together. A binding with a role names its key columns, and a binding without a role names none",
        binding(change -> change.setSubjectKey(null)));
    assertRefused(
        REFUSED + "Duplicate property and column bindings are not allowed",
        binding(
            change ->
                change.setColumns(
                    List.of(column(EMAIL, "email", null), column(EMAIL, "email", null)))));
    assertRefused(
        REFUSED + "A join requires a target table, a status and 1 to 16 distinct column pairs",
        binding(
            change ->
                change.setColumns(
                    List.of(
                        column(
                            PLACED,
                            "customer_id",
                            new OntologyJoinChange()
                                .withTargetAssetId(ORDERS_TABLE_ID)
                                .withOn(List.of()))))));
    assertRefused(
        REFUSED
            + "A row filter compares with a string of at most 1024 characters, a number or a boolean. `in` takes a list of 1 to 100 of them, and `isNull` and `isNotNull` take no value",
        binding(
            change ->
                change.setRowFilter(
                    new OntologyRowFilter()
                        .withColumn(List.of("status"))
                        .withOperator(OntologyRowFilterOperator.IS_NULL)
                        .withValue("active"))));
    assertRefused(
        REFUSED + "Column paths require 1 to 32 nonblank name segments of at most 256 characters",
        binding(change -> change.setSubjectKey(List.of(List.of(" ")))));
  }

  @Test
  void aDraftWritesEachBindingOnce() {
    final OntologyChangeOperation second = binding(change -> {}).withId(UUID.randomUUID());
    final OntologyChangeOperation otherTable =
        binding(change -> change.setTableId(ORDERS_TABLE_ID)).withId(UUID.randomUUID());

    assertRefused("A native draft may write each binding only once", binding(change -> {}), second);
    OntologyChangeSetValidator.normalizeAndValidate(draft(binding(change -> {}), otherTable));
  }

  @Test
  void aShapeNamesItsTargetClassByAbsoluteIriAndPassesTheShapeRules() {
    assertRefused(
        REFUSED + "Ontology targetConcept must be an absolute IRI",
        shape(shape -> shape.setTargetConcept(URI.create("Customer"))));
    assertRefused(
        REFUSED
            + "/constraints/0: A constraint states at least one of minCount, maxCount, classIri, datatypeIri, minInclusive, maxInclusive, in or pattern",
        shape(
            shape ->
                shape.setConstraints(
                    List.of(new OntologyShapeConstraint().withId("email").withPath(EMAIL)))));
  }

  @Test
  void onlyAShapeOperationCarriesABasis() {
    assertRefused(
        REFUSED + "only a shape operation carries a basis",
        binding(change -> {}).withBasis(OntologyShapeBasis.OBSERVED));

    final OntologyChangeSet draft =
        draft(shape(shape -> {}).withBasis(OntologyShapeBasis.DECLARED));
    OntologyChangeSetValidator.normalizeAndValidate(draft);
    assertEquals(OntologyShapeBasis.DECLARED, draft.getOperations().getFirst().getBasis());
  }

  @Test
  void anEvidenceEntryNamesATableAndAKind() {
    assertRefused(
        REFUSED + "every evidence entry names a table and a kind",
        binding(change -> {})
            .withEvidence(
                List.of(new OntologyChangeEvidence().withKind(OntologyChangeEvidenceKind.NAME))));
    assertRefused(
        REFUSED + "every evidence entry names a table and a kind",
        binding(change -> {})
            .withEvidence(List.of(new OntologyChangeEvidence().withTableId(TABLE_ID))));
  }

  @Test
  void anOperationCarriesEvidenceOfEveryKindInTheClosedList() {
    final List<String> kinds =
        List.of(
            "declaredKey",
            "storedJoinCount",
            "testCase",
            "lineage",
            "profile",
            "name",
            "sampleData",
            "measured");
    assertEquals(
        kinds,
        Arrays.stream(OntologyChangeEvidenceKind.values())
            .map(OntologyChangeEvidenceKind::value)
            .toList());
    final OntologyChangeSet draft =
        draft(
            binding(change -> {})
                .withEvidence(
                    kinds.stream()
                        .map(
                            kind ->
                                new OntologyChangeEvidence()
                                    .withTableId(TABLE_ID)
                                    .withColumns(List.of(List.of("customer_id")))
                                    .withKind(OntologyChangeEvidenceKind.fromValue(kind)))
                        .toList()));

    OntologyChangeSetValidator.normalizeAndValidate(draft);

    assertEquals(
        kinds,
        JsonUtils.readTree(JsonUtils.pojoToJson(draft.getOperations().getFirst()))
            .path("evidence")
            .findValuesAsText("kind"));
  }

  @Test
  void aSaveNeverStoresACountOfWithheldEvidence() {
    final OntologyChangeSet draft = draft(binding(change -> {}).withWithheldEvidenceCount(4));

    OntologyChangeSetValidator.normalizeAndValidate(draft);

    assertNull(draft.getOperations().getFirst().getWithheldEvidenceCount());
  }

  @Test
  void anEmptyEvidenceListIsStoredAsNoEvidence() {
    final OntologyChangeSet draft = draft(binding(change -> {}).withEvidence(List.of()));

    OntologyChangeSetValidator.normalizeAndValidate(draft);

    assertNull(draft.getOperations().getFirst().getEvidence());
  }

  @Test
  void aGlossaryChangeSetTakesNoBindingOrShape() {
    final OntologyChangeSet glossaryDraft =
        new OntologyChangeSet()
            .withGlossaries(
                List.of(new EntityReference().withId(UUID.randomUUID()).withType("glossary")))
            .withOperations(List.of(binding(change -> {})))
            .withUndoCursor(1);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> OntologyChangeSetValidator.normalizeAndValidate(glossaryDraft));

    assertEquals(
        "Bindings and shapes must be authored in an ontology, not a glossary change set",
        refusal.getMessage());
  }

  private static void assertRefused(
      final String expected, final OntologyChangeOperation... operations) {
    final OntologyChangeSet draft = draft(operations);
    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> OntologyChangeSetValidator.normalizeAndValidate(draft));
    assertEquals(expected, refusal.getMessage());
  }

  private static OntologyChangeSet draft(final OntologyChangeOperation... operations) {
    return new OntologyChangeSet()
        .withOntology(ontology())
        .withBaseWorkingRevision(0L)
        .withOperations(List.of(operations))
        .withUndoCursor(operations.length);
  }

  private static EntityReference ontology() {
    return new EntityReference().withId(ONTOLOGY_ID).withType("ontology");
  }

  private static OntologyChangeOperation classOperation() {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_CONCEPT)
        .withConcept(
            new OntologyConcept()
                .withId(UUID.randomUUID())
                .withName("Customer")
                .withIri(CUSTOMER)
                .withOntology(ontology()));
  }

  private static OntologyChangeOperation propertyOperation() {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_PROPERTY)
        .withProperty(
            new OntologyProperty()
                .withId(UUID.randomUUID())
                .withName("email")
                .withIri(EMAIL)
                .withKind(OntologyPropertyKind.DATA)
                .withOntology(ontology()));
  }

  /** An identity binding of the customer table, changed by {@code edit} before it is sent. */
  private static OntologyChangeOperation binding(final Consumer<OntologyBindingChange> edit) {
    final OntologyBindingChange change =
        new OntologyBindingChange()
            .withClassIri(CUSTOMER)
            .withTableId(TABLE_ID)
            .withRole(OntologyBindingRole.IDENTITY)
            .withSubjectKey(List.of(List.of("customer_id")))
            .withColumns(List.of(column(EMAIL, "email", null)));
    edit.accept(change);
    return new OntologyChangeOperation()
        .withId(OPERATION_ID)
        .withOperationType(OntologyChangeOperationType.UPSERT_BINDING)
        .withBinding(change);
  }

  private static OntologyColumnBindingChange column(
      final URI propertyIri, final String column, final OntologyJoinChange join) {
    return new OntologyColumnBindingChange()
        .withPropertyIri(propertyIri)
        .withColumnPath(List.of(column))
        .withJoin(join);
  }

  /** A shape on the customer class, changed by {@code edit} before it is sent. */
  private static OntologyChangeOperation shape(final Consumer<OntologyShape> edit) {
    final OntologyShape shape =
        new OntologyShape()
            .withId(UUID.randomUUID())
            .withName("CustomerShape")
            .withOntology(ontology())
            .withTargetConcept(CUSTOMER)
            .withConstraints(
                List.of(
                    new OntologyShapeConstraint().withId("email").withPath(EMAIL).withMinCount(1)));
    edit.accept(shape);
    return new OntologyChangeOperation()
        .withId(OPERATION_ID)
        .withOperationType(OntologyChangeOperationType.UPSERT_SHAPE)
        .withShape(shape);
  }
}
