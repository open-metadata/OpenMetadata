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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyColumnBindingChange;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;

/** What a draft with binding and shape operations must name before it is saved. */
class OntologyDraftPreflightTest {
  private static final UUID ONTOLOGY_ID = UUID.fromString("2ecf752a-956d-4a44-95ec-cce029f5c1d7");
  private static final UUID OPERATION_ID = UUID.fromString("7a1c0f5e-3f0b-4f43-9a5c-6a0d6de0b001");
  private static final UUID ORDERS_ID = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0002");
  private static final UUID CUSTOMERS_ID = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0003");
  private static final UUID MISSING_ID = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0004");
  private static final String ORDER = "https://example.org/sales/Order";
  private static final String CUSTOMER = "https://example.org/sales/Customer";
  private static final String TOTAL = "https://example.org/sales/total";
  private static final String PLACED_BY = "https://example.org/sales/placedBy";
  private static final String NEEDS = "Ontology operation '" + OPERATION_ID + "' needs the ";
  private static final String NAMES = "Ontology operation '" + OPERATION_ID + "' names the ";

  private final Set<String> declaredClasses = new HashSet<>(Set.of(ORDER, CUSTOMER));
  private final Set<String> declaredProperties = new HashSet<>(Set.of(TOTAL, PLACED_BY));
  private final Map<UUID, Table> tables = new HashMap<>();
  private final OntologyDraftPreflight preflight =
      new OntologyDraftPreflight(new Declared(), tables::get);

  OntologyDraftPreflightTest() {
    tables.put(
        ORDERS_ID,
        table(
            ORDERS_ID,
            column("order_id"),
            column("customer_id"),
            column("total"),
            column("status"),
            column("shipping").withChildren(List.of(column("zip")))));
    tables.put(CUSTOMERS_ID, table(CUSTOMERS_ID, column("id")));
  }

  @Test
  void acceptsABindingAndAShapeWhoseNamesAllExist() {
    assertDoesNotThrow(() -> validate(binding(change -> {}), shape(CUSTOMER)));
  }

  @Test
  void acceptsAClassAndAPropertyThatAnEarlierOperationCreates() {
    declaredClasses.remove(ORDER);
    declaredProperties.remove(TOTAL);

    assertDoesNotThrow(
        () -> validate(classOperation(ORDER), propertyOperation(TOTAL), binding(change -> {})));
  }

  @Test
  void refusesABindingWhoseClassNothingDeclaresOrCreatesEarlier() {
    declaredClasses.remove(ORDER);

    assertRefused(
        NEEDS
            + "class "
            + ORDER
            + ", which the ontology does not declare and no earlier operation creates",
        binding(change -> {}));
    assertRefused(
        NEEDS
            + "class "
            + ORDER
            + ", which the ontology does not declare and no earlier operation creates",
        binding(change -> {}),
        classOperation(ORDER));
  }

  @Test
  void refusesAShapeWhoseTargetClassNothingDeclaresOrCreatesEarlier() {
    declaredClasses.remove(CUSTOMER);

    assertRefused(
        NEEDS
            + "class "
            + CUSTOMER
            + ", which the ontology does not declare and no earlier operation creates",
        shape(CUSTOMER).withId(OPERATION_ID));
  }

  @Test
  void aShapeMayTargetAVocabularyClassButABindingNeedsADeclaredOne() {
    final String thing = "http://www.w3.org/2002/07/owl#Thing";

    assertDoesNotThrow(() -> validate(shape(thing)));
    assertRefused(
        NEEDS
            + "class "
            + thing
            + ", which the ontology does not declare and no earlier operation creates",
        binding(change -> change.setClassIri(URI.create(thing))));
  }

  @Test
  void refusesAConceptAnOperationListsAsRequiredButNothingDeclares() {
    final String region = "https://example.org/sales/Region";

    assertRefused(
        NEEDS
            + "class "
            + region
            + ", which the ontology does not declare and no earlier operation creates",
        binding(change -> {}).withRequiresConceptIris(List.of(URI.create(region))));
    assertDoesNotThrow(
        () ->
            validate(
                binding(change -> {})
                    .withRequiresConceptIris(
                        List.of(
                            URI.create("http://www.w3.org/2002/07/owl#Thing"),
                            URI.create("http://www.w3.org/2001/XMLSchema#string")))));
  }

  @Test
  void refusesABindingWhosePropertyNothingDeclaresOrCreatesEarlier() {
    declaredProperties.remove(TOTAL);

    assertRefused(
        NEEDS
            + "property "
            + TOTAL
            + ", which the ontology does not declare and no earlier operation creates",
        binding(change -> {}));
  }

  @Test
  void refusesATableTheCatalogDoesNotHold() {
    assertRefused(
        NAMES + "table " + MISSING_ID + ", which does not exist",
        binding(change -> change.setTableId(MISSING_ID)));
  }

  @Test
  void refusesEachColumnTheBoundTableDoesNotHave() {
    final String missing = ", which table " + ORDERS_ID + " does not have";

    assertRefused(
        NAMES + "column order_number" + missing,
        binding(change -> change.setSubjectKey(List.of(List.of("order_number")))));
    assertRefused(
        NAMES + "column state" + missing,
        binding(
            change ->
                change.setRowFilter(
                    new OntologyRowFilter()
                        .withColumn(List.of("state"))
                        .withOperator(OntologyRowFilterOperator.IS_NOT_NULL))));
    assertRefused(
        NAMES + "column amount" + missing,
        binding(change -> change.setColumns(List.of(column(TOTAL, List.of("amount"), null)))));
    assertRefused(
        NAMES + "column shipping.city" + missing,
        binding(
            change ->
                change.setColumns(List.of(column(TOTAL, List.of("shipping", "city"), null)))));
  }

  @Test
  void acceptsANestedColumnByItsPath() {
    assertDoesNotThrow(
        () ->
            validate(
                binding(
                    change ->
                        change.setColumns(
                            List.of(column(TOTAL, List.of("shipping", "zip"), null))))));
  }

  @Test
  void refusesAJoinWhoseTargetTableOrColumnsDoNotExist() {
    assertRefused(
        NAMES + "join target table " + MISSING_ID + ", which does not exist",
        binding(change -> change.setColumns(List.of(joined(MISSING_ID, "customer_id", "id")))));
    assertRefused(
        NAMES + "column buyer_id, which table " + ORDERS_ID + " does not have",
        binding(change -> change.setColumns(List.of(joined(CUSTOMERS_ID, "buyer_id", "id")))));
    assertRefused(
        NAMES + "column customer_key, which table " + CUSTOMERS_ID + " does not have",
        binding(
            change ->
                change.setColumns(List.of(joined(CUSTOMERS_ID, "customer_id", "customer_key")))));
    assertDoesNotThrow(
        () ->
            validate(
                binding(
                    change ->
                        change.setColumns(List.of(joined(CUSTOMERS_ID, "customer_id", "id"))))));
  }

  private void validate(final OntologyChangeOperation... operations) {
    preflight.validate(ONTOLOGY_ID, List.of(operations));
  }

  private void assertRefused(final String expected, final OntologyChangeOperation... operations) {
    final BadRequestException refusal =
        assertThrows(BadRequestException.class, () -> validate(operations));
    assertEquals(expected, refusal.getMessage());
  }

  /** Answers for one ontology only, so a lookup in another ontology finds nothing. */
  private final class Declared implements OntologyDraftPreflight.Declarations {
    @Override
    public Set<String> classes(final UUID ontologyId, final Set<String> iris) {
      return known(ontologyId, iris, declaredClasses);
    }

    @Override
    public Set<String> properties(final UUID ontologyId, final Set<String> iris) {
      return known(ontologyId, iris, declaredProperties);
    }

    private Set<String> known(
        final UUID ontologyId, final Set<String> iris, final Set<String> declared) {
      final Set<String> known = new HashSet<>(iris);
      known.retainAll(ONTOLOGY_ID.equals(ontologyId) ? declared : Set.of());
      return known;
    }
  }

  /** An identity binding of the orders table, changed by {@code edit} before it is sent. */
  private static OntologyChangeOperation binding(final Consumer<OntologyBindingChange> edit) {
    final OntologyBindingChange change =
        new OntologyBindingChange()
            .withClassIri(URI.create(ORDER))
            .withTableId(ORDERS_ID)
            .withRole(OntologyBindingRole.IDENTITY)
            .withSubjectKey(List.of(List.of("order_id")))
            .withRowFilter(
                new OntologyRowFilter()
                    .withColumn(List.of("status"))
                    .withOperator(OntologyRowFilterOperator.EQUALS)
                    .withValue("placed"))
            .withColumns(List.of(column(TOTAL, List.of("total"), null)));
    edit.accept(change);
    return new OntologyChangeOperation()
        .withId(OPERATION_ID)
        .withOperationType(OntologyChangeOperationType.UPSERT_BINDING)
        .withBinding(change);
  }

  private static OntologyColumnBindingChange column(
      final String propertyIri, final List<String> path, final OntologyJoinChange join) {
    return new OntologyColumnBindingChange()
        .withPropertyIri(URI.create(propertyIri))
        .withColumnPath(path)
        .withJoin(join);
  }

  private static OntologyColumnBindingChange joined(
      final UUID target, final String child, final String parent) {
    return column(
        PLACED_BY,
        List.of(child),
        new OntologyJoinChange()
            .withTargetAssetId(target)
            .withOn(
                List.of(
                    new OntologyJoinColumnPair()
                        .withChild(List.of(child))
                        .withParent(List.of(parent)))));
  }

  private static OntologyChangeOperation shape(final String targetClass) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_SHAPE)
        .withShape(
            new OntologyShape()
                .withId(UUID.randomUUID())
                .withTargetConcept(URI.create(targetClass)));
  }

  private static OntologyChangeOperation classOperation(final String iri) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_CONCEPT)
        .withConcept(new OntologyConcept().withId(UUID.randomUUID()).withIri(URI.create(iri)));
  }

  private static OntologyChangeOperation propertyOperation(final String iri) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_PROPERTY)
        .withProperty(new OntologyProperty().withId(UUID.randomUUID()).withIri(URI.create(iri)));
  }

  private static Table table(final UUID id, final Column... columns) {
    return new Table().withId(id).withColumns(List.of(columns));
  }

  private static Column column(final String name) {
    return new Column().withName(name);
  }
}
