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
import static org.openmetadata.schema.api.data.OntologyStatementDirection.FORWARD;
import static org.openmetadata.schema.api.data.OntologyStatementDirection.INVERSE;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.plan;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.read;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.sql;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.FILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;

import jakarta.ws.rs.ClientErrorException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.security.AuthorizationException;

/**
 * The counting statements: the number of records of a class, and the records of a class that
 * relate to the most records along one relation.
 */
class OntologyAggregateStatementTest {
  private static final String POSTGRES = "Postgres";

  @Test
  void aClassCountCountsTheDistinctKeysThatTheRowFilterKeeps() {
    final RecordStatement count =
        OntologyConceptSqlGenerator.count(model(FILTERED_IDENTITY, POSTGRES).mapped("Person"));

    assertEquals(
        "SELECT COUNT(*) AS records\nFROM (\n  SELECT DISTINCT t0.id AS k0\n"
            + "  FROM shop.parties t0\n  WHERE t0.id IS NOT NULL\n    AND t0.kind = 'person'\n"
            + ") k\nLIMIT 1",
        sql(count));
    assertEquals(List.of("0 count Person"), plan(count));
    assertEquals(List.of("parties"), read(count));
    assertEquals(1, count.rowCap());
    assertFalse(count.extraRow());
  }

  @Test
  void aClassCountOverATwoColumnKeyCountsEachPairOnce() {
    assertEquals(
        "SELECT TOP 1 COUNT(*) AS records\nFROM (\n"
            + "  SELECT DISTINCT t0.[tenant_id] AS k0, t0.[customer_id] AS k1\n"
            + "  FROM [shop].[crm_customers] t0\n  WHERE t0.[tenant_id] IS NOT NULL\n"
            + "    AND t0.[customer_id] IS NOT NULL\n) k",
        sql(OntologyConceptSqlGenerator.count(model(COMPOSITE_KEY, "Mssql").mapped("Account"))));
  }

  @Test
  void aClassCountNeedsTheIdentityTableOfTheClass() {
    final OntologyMappingShapeModel hidden = model(COMPOSITE_KEY, POSTGRES).hide("crm_customers");

    assertEquals(
        "The identity table of class https://example.org/compositeKey#Account is not visible to"
            + " you",
        assertThrows(
                AuthorizationException.class,
                () -> OntologyConceptSqlGenerator.count(hidden.mapped("Account")))
            .getMessage());
  }

  @Test
  void aRelationCountRanksTheRecordsOfTheClassByTheRecordsTheyRelateTo() {
    final RecordStatement top =
        OntologyConceptSqlGenerator.top(
            model(COLUMN_RELATION, "Mysql").path("Customer", "placedBy", INVERSE));

    assertEquals(
        "SELECT t0.`id`, t0.`name`, COUNT(*) AS records\nFROM `shop`.`customers` t0\n"
            + "JOIN `shop`.`orders` t1 ON t1.`customer_id` = t0.`id`\n"
            + "WHERE t0.`id` IS NOT NULL\n  AND t1.`id` IS NOT NULL\n"
            + "GROUP BY t0.`id`, t0.`name`\nORDER BY records DESC, t0.`id`\nLIMIT 8",
        sql(top));
    assertEquals(
        List.of("0 key Customer part 0", "1 displayName Customer customerName", "2 count Order"),
        plan(top));
    assertEquals(List.of("customers", "orders"), read(top));
    assertEquals(8, top.rowCap());
    assertFalse(top.extraRow());
  }

  @Test
  void aRelationCountThroughALinkTableKeepsTheRowFilterOfEveryTable() {
    final RecordStatement top =
        OntologyConceptSqlGenerator.top(
            OntologyExpandStatementTest.filteredLinkTable("Mssql")
                .path("Order", "contains", FORWARD));

    assertEquals(
        "SELECT TOP 8 t0.[id], COUNT(*) AS records\nFROM [shop].[orders] t0\n"
            + "JOIN [shop].[order_items] t1 ON t1.[order_id] = t0.[id]\n"
            + "JOIN [shop].[products] t2 ON t2.[sku] = t1.[product_sku]\n"
            + "WHERE t0.[id] IS NOT NULL\n  AND t0.[channel] = N'web'\n  AND t1.[quantity] > 0\n"
            + "  AND t2.[sku] IS NOT NULL\n  AND t2.[title] <> N'Drill'\n"
            + "GROUP BY t0.[id]\nORDER BY records DESC, t0.[id]",
        sql(top));
    assertEquals(List.of("0 key Order part 0", "1 count Product"), plan(top));
  }

  @Test
  void aRelationCountFollowsOnlyTheJoinThatExpandFollows() {
    final OntologyMappingShapeModel model = model(LINK_TABLE, POSTGRES).delete("order_items");

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class,
            () -> OntologyConceptSqlGenerator.top(model.path("Order", "contains", FORWARD)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Relation https://example.org/linkTable#contains has no join from class"
            + " https://example.org/linkTable#Order to the identity table of class"
            + " https://example.org/linkTable#Product",
        refused.getMessage());
  }

  @Test
  void aLinkCountOverAColumnCountsTheDistinctPairsOfAStartKeyAndTheColumnThatHoldsTheJoin() {
    final RecordStatement links =
        OntologyConceptSqlGenerator.links(
            model(COLUMN_RELATION, "Mysql").path("Order", "placedBy", FORWARD));

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.`id` AS k0, t0.`customer_id` AS r0\n"
            + "  FROM `shop`.`orders` t0\n"
            + "  WHERE t0.`id` IS NOT NULL\n"
            + "    AND t0.`customer_id` IS NOT NULL\n) k",
        sql(links));
    assertEquals(List.of("0 count Customer"), plan(links));
    assertEquals(List.of("orders"), read(links));
    assertEquals(1, links.rowCap());
    assertFalse(links.extraRow());
  }

  @Test
  void aLinkCountGoingBackJoinsTheClassThatHoldsTheColumnAndReadsItsKey() {
    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.id AS k0, t1.id AS r0\n"
            + "  FROM shop.customers t0\n"
            + "  JOIN shop.orders t1 ON t1.customer_id = t0.id\n"
            + "  WHERE t0.id IS NOT NULL\n"
            + "    AND t1.id IS NOT NULL\n) k",
        sql(
            OntologyConceptSqlGenerator.links(
                model(COLUMN_RELATION, POSTGRES).path("Customer", "placedBy", INVERSE))));
  }

  @Test
  void aLinkCountGoingBackOverALinkTableJoinsTheIdentityTableOfTheClassThatBindsTheRelation() {
    final RecordStatement forward =
        OntologyConceptSqlGenerator.links(
            model(LINK_TABLE, POSTGRES).path("Order", "contains", FORWARD));
    final RecordStatement inverse =
        OntologyConceptSqlGenerator.links(
            model(LINK_TABLE, POSTGRES).path("Product", "contains", INVERSE));

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.id AS k0, t1.product_sku AS r0\n"
            + "  FROM shop.orders t0\n"
            + "  JOIN shop.order_items t1 ON t1.order_id = t0.id\n"
            + "  WHERE t0.id IS NOT NULL\n"
            + "    AND t1.product_sku IS NOT NULL\n) k",
        sql(forward));
    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.sku AS k0, t2.id AS r0\n"
            + "  FROM shop.products t0\n"
            + "  JOIN shop.order_items t1 ON t1.product_sku = t0.sku\n"
            + "  JOIN shop.orders t2 ON t2.id = t1.order_id\n"
            + "  WHERE t0.sku IS NOT NULL\n"
            + "    AND t2.id IS NOT NULL\n) k",
        sql(inverse));
    assertEquals(List.of("orders", "order_items"), read(forward));
    assertEquals(List.of("products", "order_items", "orders"), read(inverse));
    assertEquals(List.of("0 count Product"), plan(forward));
    assertEquals(List.of("0 count Order"), plan(inverse));
  }

  @Test
  void
      aLinkCountKeepsTheRowFilterOfTheClassThatBindsTheRelationAndOfALinkTableAndNeverOfTheObjectClass() {
    final OntologyMappingShapeModel filtered =
        OntologyExpandStatementTest.filteredLinkTable("Mssql");

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.[id] AS k0, t1.[product_sku] AS r0\n"
            + "  FROM [shop].[orders] t0\n"
            + "  JOIN [shop].[order_items] t1 ON t1.[order_id] = t0.[id]\n"
            + "  WHERE t0.[id] IS NOT NULL\n"
            + "    AND t0.[channel] = N'web'\n"
            + "    AND t1.[product_sku] IS NOT NULL\n"
            + "    AND t1.[quantity] > 0\n) k",
        sql(OntologyConceptSqlGenerator.links(filtered.path("Order", "contains", FORWARD))));
    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.[sku] AS k0, t2.[id] AS r0\n"
            + "  FROM [shop].[products] t0\n"
            + "  JOIN [shop].[order_items] t1 ON t1.[product_sku] = t0.[sku]\n"
            + "  JOIN [shop].[orders] t2 ON t2.[id] = t1.[order_id]\n"
            + "  WHERE t0.[sku] IS NOT NULL\n"
            + "    AND t0.[title] <> N'Drill'\n"
            + "    AND t2.[id] IS NOT NULL\n"
            + "    AND t1.[quantity] > 0\n"
            + "    AND t2.[channel] = N'web'\n) k",
        sql(OntologyConceptSqlGenerator.links(filtered.path("Product", "contains", INVERSE))));
  }

  @Test
  void aLinkCountGoingBackOverAFilteredColumnKeepsTheRowFilterOfBothClasses() {
    final OntologyMappingShapeModel parties =
        new OntologyMappingShapeModel(OntologyLinkShapes.FILTERED_START, POSTGRES);

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.id AS k0, t1.id AS r0\n"
            + "  FROM shop.parties t0\n"
            + "  JOIN shop.parties t1 ON t1.employer_id = t0.id\n"
            + "  WHERE t0.id IS NOT NULL\n"
            + "    AND t0.kind = 'organization'\n"
            + "    AND t1.id IS NOT NULL\n"
            + "    AND t1.kind = 'person'\n) k",
        sql(OntologyConceptSqlGenerator.links(parties.path("Organization", "worksFor", INVERSE))));
  }

  @Test
  void aLinkCountOverATableThatIsNoLinkTableKeepsItsRowFilterInBothDirections() {
    final OntologyMappingShapeModel details =
        new OntologyMappingShapeModel(OntologyLinkShapes.FILTERED_CONTRIBUTING, POSTGRES);

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.id AS k0, t1.customer_id AS r0\n"
            + "  FROM shop.orders t0\n"
            + "  JOIN shop.order_details t1 ON t1.order_id = t0.id\n"
            + "  WHERE t0.id IS NOT NULL\n"
            + "    AND t0.channel = 'web'\n"
            + "    AND t1.customer_id IS NOT NULL\n"
            + "    AND t1.region = 'eu'\n) k",
        sql(OntologyConceptSqlGenerator.links(details.path("Order", "placedBy", FORWARD))));
    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.id AS k0, t2.id AS r0\n"
            + "  FROM shop.customers t0\n"
            + "  JOIN shop.order_details t1 ON t1.customer_id = t0.id\n"
            + "  JOIN shop.orders t2 ON t2.id = t1.order_id\n"
            + "  WHERE t0.id IS NOT NULL\n"
            + "    AND t2.id IS NOT NULL\n"
            + "    AND t1.region = 'eu'\n"
            + "    AND t2.channel = 'web'\n) k",
        sql(OntologyConceptSqlGenerator.links(details.path("Customer", "placedBy", INVERSE))));
  }

  @Test
  void aLinkCountOverATwoColumnJoinNeedsEachColumnToBeSet() {
    final OntologyMappingShapeModel branches =
        new OntologyMappingShapeModel(OntologyLinkShapes.COMPOSITE_KEY, POSTGRES);

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.id AS k0, t0.tenant AS r0, t0.branch AS r1\n"
            + "  FROM shop.employees t0\n"
            + "  WHERE t0.id IS NOT NULL\n"
            + "    AND t0.tenant IS NOT NULL\n"
            + "    AND t0.branch IS NOT NULL\n) k",
        sql(OntologyConceptSqlGenerator.links(branches.path("Employee", "worksAt", FORWARD))));
    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.tenant_id AS k0, t0.branch_id AS k1, t1.id AS r0\n"
            + "  FROM shop.branches t0\n"
            + "  JOIN shop.employees t1 ON t1.tenant = t0.tenant_id AND t1.branch = t0.branch_id\n"
            + "  WHERE t0.tenant_id IS NOT NULL\n"
            + "    AND t0.branch_id IS NOT NULL\n"
            + "    AND t1.id IS NOT NULL\n) k",
        sql(OntologyConceptSqlGenerator.links(branches.path("Branch", "worksAt", INVERSE))));
  }

  @Test
  void aLinkCountOverALinkTableOfATwoColumnKeyJoinsTheOrderOnBothPairedColumns() {
    final OntologyMappingShapeModel lines =
        new OntologyMappingShapeModel(OntologyLinkShapes.COMPOSITE_LINK_TABLE, POSTGRES);

    assertEquals(
        "SELECT COUNT(*) AS links\nFROM (\n"
            + "  SELECT DISTINCT t0.sku AS k0, t2.tenant AS r0, t2.order_no AS r1\n"
            + "  FROM shop.products t0\n"
            + "  JOIN shop.order_lines t1 ON t1.sku = t0.sku\n"
            + "  JOIN shop.orders t2 ON t2.tenant = t1.tenant AND t2.order_no = t1.order_no\n"
            + "  WHERE t0.sku IS NOT NULL\n"
            + "    AND t2.tenant IS NOT NULL\n"
            + "    AND t2.order_no IS NOT NULL\n) k",
        sql(OntologyConceptSqlGenerator.links(lines.path("Product", "contains", INVERSE))));
  }

  @Test
  void aLinkCountIsRefusedLikeTheRecordsThatRelateToTheMost() {
    final OntologyMappingShapeModel missing = model(LINK_TABLE, POSTGRES).delete("order_items");
    final OntologyMappingShapeModel hidden = model(COLUMN_RELATION, POSTGRES).hide("customers");

    final ClientErrorException noJoin =
        assertThrows(
            ClientErrorException.class,
            () -> OntologyConceptSqlGenerator.links(missing.path("Order", "contains", FORWARD)));

    assertEquals(409, noJoin.getResponse().getStatus());
    assertEquals(
        "Relation https://example.org/linkTable#contains has no join from class"
            + " https://example.org/linkTable#Order to the identity table of class"
            + " https://example.org/linkTable#Product",
        noJoin.getMessage());
    assertEquals(
        "The identity table of class https://example.org/columnRelation#Customer is not visible"
            + " to you",
        assertThrows(
                AuthorizationException.class,
                () -> OntologyConceptSqlGenerator.links(hidden.path("Order", "placedBy", FORWARD)))
            .getMessage());
  }

  private static OntologyMappingShapeModel model(final Shape shape, final String serviceType) {
    return new OntologyMappingShapeModel(shape, serviceType);
  }
}
