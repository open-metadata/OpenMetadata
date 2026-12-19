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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyPropertyKind;

class OntologyDraftNarrowingTest {
  private static final URI ORDER = URI.create("https://example.org/sales/Order");
  private static final URI CUSTOMER = URI.create("https://example.org/sales/Customer");
  private static final URI STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");
  private static final String REFUSAL_HEAD =
      "Ontology operations need classes that only removed operations create: ";

  @Test
  void refusesAPropertyKeptWithoutTheClassOnlyARemovedOperationCreates() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation placedBy = objectProperty("placedBy", ORDER, CUSTOMER);
    final OntologyChangeOperation customer = concept(CUSTOMER);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> narrow(List.of(placedBy), List.of(order, customer, placedBy), Set.of()));

    assertEquals(
        REFUSAL_HEAD
            + "https://example.org/sales/Customer, https://example.org/sales/Order."
            + " Keep the operation that creates each class, or remove the operations that need"
            + " it.",
        refusal.getMessage());
  }

  @Test
  void acceptsAPropertyKeptWithTheClassesItsKeptOperationsCreate() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation customer = concept(CUSTOMER);
    final OntologyChangeOperation placedBy = objectProperty("placedBy", ORDER, CUSTOMER);
    final OntologyChangeOperation total = dataProperty("total", ORDER);

    assertDoesNotThrow(
        () ->
            narrow(
                List.of(order, customer, placedBy),
                List.of(order, customer, placedBy, total),
                Set.of()));
  }

  @Test
  void acceptsAPropertyWhoseClassTheOntologyAlreadyDeclares() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation total = dataProperty("total", ORDER);

    assertDoesNotThrow(
        () -> narrow(List.of(total), List.of(order, total), Set.of(ORDER.toString())));
  }

  @Test
  void namesOnlyTheClassesTheOntologyLacks() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation customer = concept(CUSTOMER);
    final OntologyChangeOperation placedBy = objectProperty("placedBy", ORDER, CUSTOMER);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () ->
                narrow(
                    List.of(placedBy),
                    List.of(order, customer, placedBy),
                    Set.of(ORDER.toString())));

    assertEquals(
        REFUSAL_HEAD
            + "https://example.org/sales/Customer. Keep the operation that creates each class,"
            + " or remove the operations that need it.",
        refusal.getMessage());
  }

  @Test
  void leavesAClassThatNothingCreatesToTheApplyCheck() {
    final OntologyChangeOperation total = dataProperty("total", ORDER);

    assertDoesNotThrow(() -> narrow(List.of(total), List.of(total, concept(CUSTOMER)), Set.of()));
  }

  @Test
  void refusesAClassKeptPastTheUndoCursor() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation total = dataProperty("total", ORDER);

    assertThrows(
        BadRequestException.class,
        () -> narrow(List.of(total, order), 1, List.of(order, total), Set.of()));
  }

  @Test
  void namesAClassKeptPastTheUndoCursorAsUndoneAndNotAsRemoved() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation total = dataProperty("total", ORDER);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> narrow(List.of(total, order), 1, List.of(order, total), Set.of()));

    assertEquals(
        "Ontology operations need classes that only kept operations past the undo cursor create: "
            + "https://example.org/sales/Order. Move the undo cursor past the operation that"
            + " creates each class, or remove the operations that need it.",
        refusal.getMessage());
  }

  @Test
  void namesBothKindsOfLostClassInOneRefusal() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation customer = concept(CUSTOMER);
    final OntologyChangeOperation placedBy = objectProperty("placedBy", ORDER, CUSTOMER);
    final OntologyChangeOperation lateCustomer = concept(CUSTOMER);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () ->
                narrow(
                    List.of(placedBy, lateCustomer),
                    1,
                    List.of(order, customer, placedBy, lateCustomer),
                    Set.of()));

    assertEquals(
        REFUSAL_HEAD
            + "https://example.org/sales/Order. Keep the operation that creates each class, or"
            + " remove the operations that need it."
            + " Ontology operations need classes that only kept operations past the undo cursor"
            + " create: https://example.org/sales/Customer. Move the undo cursor past the"
            + " operation that creates each class, or remove the operations that need it.",
        refusal.getMessage());
  }

  @Test
  void refusesAClassOnlyARemovedOperationCreatedWhenARedoWouldActivateTheOperationThatNeedsIt() {
    final OntologyChangeOperation order = concept(ORDER);
    final OntologyChangeOperation total = dataProperty("total", ORDER);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> narrow(List.of(total), 0, List.of(order, total), Set.of()));

    assertEquals(
        REFUSAL_HEAD
            + "https://example.org/sales/Order. Keep the operation that creates each class, or"
            + " remove the operations that need it.",
        refusal.getMessage());
  }

  /**
   * Over every subset of a six-operation draft, every undo cursor and every redo target, a
   * narrowing that is accepted leaves a draft that applies at each of the cursors a redo can
   * reach, and one that is refused would fail at one of them.
   */
  @Test
  void aNarrowingIsAcceptedExactlyWhenEveryRedoTargetApplies() {
    final URI existing = URI.create("https://example.org/sales/Existing");
    final OntologyChangeOperation classA = concept(ORDER);
    final OntologyChangeOperation classB = concept(CUSTOMER);
    final OntologyChangeOperation axiom = subclassOf(CUSTOMER, ORDER);
    final OntologyChangeOperation p1 = dataProperty("p1", ORDER);
    final OntologyChangeOperation p2 = objectProperty("p2", CUSTOMER, ORDER);
    final OntologyChangeOperation p3 = dataProperty("p3", existing);
    final List<OntologyChangeOperation> draft = List.of(classA, classB, axiom, p1, p2, p3);
    final Set<String> declared = Set.of(existing.toString());
    int accepted = 0;
    int refused = 0;
    int accepting = 0;

    for (int mask = 0; mask < (1 << draft.size()); mask++) {
      final List<OntologyChangeOperation> kept = new java.util.ArrayList<>();
      for (int bit = 0; bit < draft.size(); bit++) {
        if ((mask & (1 << bit)) != 0) {
          kept.add(draft.get(bit));
        }
      }
      for (int cursor = 0; cursor <= kept.size(); cursor++) {
        boolean narrowed = true;
        try {
          narrow(kept, cursor, draft, declared);
        } catch (BadRequestException refusal) {
          narrowed = false;
        }
        boolean everyTargetApplies = true;
        for (int target = cursor; target <= kept.size(); target++) {
          everyTargetApplies &= applies(kept.subList(0, target), draft, declared);
        }
        assertEquals(everyTargetApplies, narrowed, "subset " + mask + " cursor " + cursor);
        accepted += narrowed ? 1 : 0;
        refused += narrowed ? 0 : 1;
        accepting += narrowed && everyTargetApplies ? 1 : 0;
      }
    }

    assertEquals(100, accepted);
    assertEquals(156, refused);
    assertEquals(accepted, accepting);
  }

  /** What apply decides for the active operations: each class a stored operation made is there. */
  private static boolean applies(
      final List<OntologyChangeOperation> active,
      final List<OntologyChangeOperation> stored,
      final Set<String> declared) {
    final Set<String> storedClasses = OntologyChangePreflight.createdConceptIris(stored);
    final Set<String> created = OntologyChangePreflight.createdConceptIris(active);
    final var dataProperties = OntologyChangePreflight.dataProperties(active);
    return active.stream()
        .flatMap(
            operation ->
                OntologyChangePreflight.neededClassIris(operation, dataProperties).stream())
        .filter(storedClasses::contains)
        .allMatch(iri -> created.contains(iri) || declared.contains(iri));
  }

  private static OntologyChangeOperation subclassOf(final URI child, final URI parent) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_AXIOM)
        .withAxiom(
            new org.openmetadata.schema.entity.data.OntologyAxiom()
                .withId(UUID.randomUUID())
                .withAxiomType(org.openmetadata.schema.type.OntologyAxiomType.SUBCLASS_OF)
                .withSubjectIri(child)
                .withExpressions(
                    List.of(
                        new org.openmetadata.schema.type.OntologyExpression()
                            .withKind(
                                org.openmetadata.schema.type.OntologyExpressionKind.NAMED_CLASS)
                            .withClassIri(parent))));
  }

  private static void narrow(
      final List<OntologyChangeOperation> kept,
      final List<OntologyChangeOperation> stored,
      final Set<String> declared) {
    narrow(kept, kept.size(), stored, declared);
  }

  private static void narrow(
      final List<OntologyChangeOperation> kept,
      final int cursor,
      final List<OntologyChangeOperation> stored,
      final Set<String> declared) {
    final OntologyChangeSet replaced =
        new OntologyChangeSet()
            .withOntology(new EntityReference().withId(UUID.randomUUID()).withType("ontology"))
            .withOperations(kept)
            .withUndoCursor(cursor);
    OntologyDraftNarrowing.requireNoLostClasses(
        replaced,
        stored,
        (ontologyId, iris) ->
            iris.stream().filter(declared::contains).collect(java.util.stream.Collectors.toSet()));
  }

  private static OntologyChangeOperation concept(final URI iri) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_CONCEPT)
        .withConcept(new OntologyConcept().withId(UUID.randomUUID()).withIri(iri));
  }

  private static OntologyChangeOperation dataProperty(final String name, final URI domain) {
    return property(name, OntologyPropertyKind.DATA, domain, STRING);
  }

  private static OntologyChangeOperation objectProperty(
      final String name, final URI domain, final URI range) {
    return property(name, OntologyPropertyKind.OBJECT, domain, range);
  }

  private static OntologyChangeOperation property(
      final String name, final OntologyPropertyKind kind, final URI domain, final URI range) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_PROPERTY)
        .withProperty(
            new OntologyProperty()
                .withId(UUID.randomUUID())
                .withName(name)
                .withIri(URI.create("https://example.org/sales/" + name))
                .withKind(kind)
                .withDomain(List.of(domain))
                .withRange(List.of(range)));
  }
}
