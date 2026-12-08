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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.api.data.OntologyStatementDirection.FORWARD;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.plan;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.sql;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyStatementColumn;
import org.openmetadata.schema.api.data.OntologyStatementMask;
import org.openmetadata.schema.api.data.OntologyStatementMaskedColumns;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/** A mask withholds columns from the select list and leaves every join, filter and order alone. */
class OntologyStatementMaskTest {
  private static final String POSTGRES = "Postgres";
  private static final String FIND_SQL =
      "SELECT t0.id, t0.name, t0.email\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\nLIMIT 25";

  @Test
  void aRequestWithNoMaskWritesTheSameStatementAndMarksNoColumn() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY);
    final RecordStatement unmasked =
        OntologyConceptSqlGenerator.find(model.mapped("Customer"), null);
    final RecordStatement empty =
        OntologyConceptSqlGenerator.find(
            model.mapped("Customer"), null, OntologyStatementMasks.of(new OntologyStatementMask()));

    assertEquals(FIND_SQL, sql(unmasked));
    assertEquals(FIND_SQL, sql(empty));
    assertEquals(List.of(false, false, false), masked(unmasked));
    assertEquals(List.of(true, false, false), keys(unmasked));
  }

  @Test
  void aMaskedPropertyColumnIsWrittenAsNullWithItsOwnName() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY);

    final RecordStatement find =
        OntologyConceptSqlGenerator.find(
            model.mapped("Customer"), null, columns(model, "customers", "email"));

    assertEquals(
        "SELECT t0.id, t0.name, NULL AS email\nFROM shop.customers t0\n"
            + "WHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find));
    assertEquals(List.of(false, false, true), masked(find));
    assertEquals(
        plan(OntologyConceptSqlGenerator.find(model.mapped("Customer"), null)), plan(find));
  }

  @Test
  void aMaskedTableWritesEveryColumnButItsKeyAsNull() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY);
    final OntologyStatementMask mask =
        new OntologyStatementMask().withTables(List.of(model.id("customers")));

    final RecordStatement find =
        OntologyConceptSqlGenerator.find(
            model.mapped("Customer"), null, OntologyStatementMasks.of(mask));

    assertEquals(
        "SELECT t0.id, NULL AS name, NULL AS email\nFROM shop.customers t0\n"
            + "WHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find));
    assertEquals(List.of(true, true, true), masked(find));
    assertEquals(List.of(true, false, false), keys(find));
  }

  @Test
  void aMaskedKeyColumnKeepsItsValueAndIsFlaggedMaskedAndKey() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY);

    final RecordStatement find =
        OntologyConceptSqlGenerator.find(
            model.mapped("Customer"), null, columns(model, "customers", "id"));

    assertEquals(FIND_SQL, sql(find));
    assertEquals(List.of(true, false, false), masked(find));
    assertEquals(List.of(true, false, false), keys(find));
  }

  @Test
  void aMaskedJoinColumnStaysInTheJoinAndAMaskedRelatedNameIsNullInTheSelect() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION);
    final OntologyStatementMask mask =
        new OntologyStatementMask()
            .withColumns(
                List.of(named(model, "orders", "customer_id"), named(model, "customers", "name")));

    final RecordStatement expand =
        OntologyConceptSqlGenerator.expand(
            model.path("Order", "placedBy", FORWARD),
            List.of(31),
            null,
            OntologyStatementMasks.of(mask));

    assertEquals(
        "SELECT t0.id, t1.id, NULL AS name\nFROM shop.orders t0\n"
            + "JOIN shop.customers t1 ON t1.id = t0.customer_id\n"
            + "WHERE t0.id = 31\n  AND t1.id IS NOT NULL\nORDER BY t1.id\nLIMIT 26",
        sql(expand));
    assertEquals(List.of(false, false, true), masked(expand));
    assertEquals(List.of(true, true, false), keys(expand));
  }

  @Test
  void aMaskedDisplayNameRefusesMatchText() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY);

    assertEquals(
        "Class https://example.org/unfilteredIdentity#Customer takes no match text, because the mask"
            + " withholds its display name column",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.find(
                        model.mapped("Customer"), "ada", columns(model, "customers", "name")))
            .getMessage());
  }

  @Test
  void aMaskedNestedFieldHidesTheColumnThatHoldsItAndTheFieldsInsideIt() {
    final UUID table = UUID.randomUUID();
    final OntologyStatementMasks mask =
        OntologyStatementMasks.of(
            new OntologyStatementMask()
                .withColumns(
                    List.of(
                        new OntologyStatementMaskedColumns()
                            .withTable(table)
                            .withNames(List.of("profile.contact.email")))));

    assertTrue(mask.hides(table, List.of("profile")));
    assertTrue(mask.hides(table, List.of("profile", "contact")));
    assertTrue(mask.hides(table, List.of("profile", "contact", "email")));
    assertTrue(mask.hides(table, List.of("profile", "contact", "email", "domain")));
    assertFalse(mask.hides(table, List.of("profile", "contact", "phone")));
    assertFalse(mask.hides(table, List.of("profile", "address")));
    assertFalse(mask.hides(table, List.of("profile_name")));
    assertFalse(mask.hides(UUID.randomUUID(), List.of("profile")));
  }

  @Test
  void aMaskedFieldOfTheNameColumnWritesTheWholeColumnAsNull() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY);

    final RecordStatement find =
        OntologyConceptSqlGenerator.find(
            model.mapped("Customer"), null, columns(model, "customers", "name.first"));

    assertEquals(
        "SELECT t0.id, NULL AS name, t0.email\nFROM shop.customers t0\n"
            + "WHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find));
    assertEquals(List.of(false, true, false), masked(find));
  }

  private static OntologyMappingShapeModel model(final Shape shape) {
    return new OntologyMappingShapeModel(shape, POSTGRES);
  }

  private static OntologyStatementMaskedColumns named(
      final OntologyMappingShapeModel model, final String table, final String column) {
    return new OntologyStatementMaskedColumns()
        .withTable(model.id(table))
        .withNames(List.of(column));
  }

  private static OntologyStatementMasks columns(
      final OntologyMappingShapeModel model, final String table, final String column) {
    return OntologyStatementMasks.of(
        new OntologyStatementMask().withColumns(List.of(named(model, table, column))));
  }

  private static List<Boolean> masked(final RecordStatement statement) {
    return statement.columns().stream().map(OntologyStatementColumn::getMasked).toList();
  }

  private static List<Boolean> keys(final RecordStatement statement) {
    return statement.columns().stream().map(OntologyStatementColumn::getKey).toList();
  }
}
