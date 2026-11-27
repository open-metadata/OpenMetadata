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
import static org.openmetadata.schema.api.data.OntologyStatementDirection.FORWARD;
import static org.openmetadata.schema.api.data.OntologyStatementDirection.INVERSE;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.plan;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.read;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.sql;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.PAGED_COMPOSITE_RELATED_KEY;

import jakarta.ws.rs.ClientErrorException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyMappingShapes.TableSpec;
import org.openmetadata.service.security.AuthorizationException;

/**
 * The statement that lists the records one record relates to. It follows the confirmed join that
 * the class binding the relation stores, between the identity tables of the two classes.
 */
class OntologyExpandStatementTest {
  private static final String POSTGRES = "Postgres";
  private static final String ORDER = "https://example.org/columnRelation#Order";
  private static final String CUSTOMER = "https://example.org/columnRelation#Customer";
  private static final String PLACED_BY = "https://example.org/columnRelation#placedBy";

  @Test
  void aRelationHeldInAColumnJoinsTheIdentityTableOfTheRelatedClass() {
    final RecordStatement expand =
        expand(model(COLUMN_RELATION, POSTGRES), "Order", "placedBy", FORWARD, List.of(31));

    assertEquals(
        "SELECT t0.id, t1.id, t1.name\nFROM shop.orders t0\n"
            + "JOIN shop.customers t1 ON t1.id = t0.customer_id\n"
            + "WHERE t0.id = 31\n  AND t1.id IS NOT NULL\nORDER BY t1.id\nLIMIT 26",
        sql(expand));
    assertEquals(
        List.of(
            "0 key Order part 0", "1 key Customer part 0", "2 displayName Customer customerName"),
        plan(expand));
    assertEquals(List.of("orders", "customers"), read(expand));
    assertEquals(25, expand.rowCap());
    assertTrue(expand.extraRow());
  }

  @Test
  void aRelatedRecordTakesItsKeyFromItsIdentityTableAndNeverFromTheJoinColumn() {
    final RecordStatement expand =
        expand(model(COLUMN_RELATION, "Mysql"), "Customer", "placedBy", INVERSE, List.of(2));

    assertEquals(
        "SELECT t0.`id`, t1.`id`\nFROM `shop`.`customers` t0\n"
            + "JOIN `shop`.`orders` t1 ON t1.`customer_id` = t0.`id`\n"
            + "WHERE t0.`id` = 2\n  AND t1.`id` IS NOT NULL\nORDER BY t1.`id`\nLIMIT 26",
        sql(expand));
    assertEquals(List.of("0 key Customer part 0", "1 key Order part 0"), plan(expand));
  }

  @Test
  void aLinkTableJoinsBetweenTheTwoIdentityTablesAndEveryTableKeepsItsRowFilter() {
    final OntologyMappingShapeModel model = filteredLinkTable(POSTGRES);

    assertEquals(
        "SELECT t0.id, t2.sku, t2.title\nFROM shop.orders t0\n"
            + "JOIN shop.order_items t1 ON t1.order_id = t0.id\n"
            + "JOIN shop.products t2 ON t2.sku = t1.product_sku\n"
            + "WHERE t0.id = 1\n  AND t0.channel = 'web'\n  AND t1.quantity > 0\n"
            + "  AND t2.sku IS NOT NULL\n  AND t2.title <> 'Drill'\nORDER BY t2.sku\nLIMIT 26",
        sql(expand(model, "Order", "contains", FORWARD, List.of(1))));
    assertEquals(
        "SELECT t0.sku, t2.id\nFROM shop.products t0\n"
            + "JOIN shop.order_items t1 ON t1.product_sku = t0.sku\n"
            + "JOIN shop.orders t2 ON t2.id = t1.order_id\n"
            + "WHERE t0.sku = 'A-1'\n  AND t0.title <> 'Drill'\n  AND t1.quantity > 0\n"
            + "  AND t2.id IS NOT NULL\n  AND t2.channel = 'web'\nORDER BY t2.id\nLIMIT 26",
        sql(expand(model, "Product", "contains", INVERSE, List.of("A-1"))));
  }

  @Test
  void transactSqlAsksForTheExtraRowWithTop() {
    assertEquals(
        "SELECT TOP 26 t0.[id], t1.[id], t1.[name]\nFROM [shop].[orders] t0\n"
            + "JOIN [shop].[customers] t1 ON t1.[id] = t0.[customer_id]\n"
            + "WHERE t0.[id] = 31\n  AND t1.[id] IS NOT NULL\nORDER BY t1.[id]",
        sql(expand(model(COLUMN_RELATION, "Mssql"), "Order", "placedBy", FORWARD, List.of(31))));
  }

  @Test
  void aRelationFromAClassToItselfJoinsItsIdentityTableToItself() {
    final OntologyMappingShapeModel model = model(staff(), POSTGRES);

    assertEquals(
        "SELECT t0.id, t1.id, t1.name\nFROM shop.employees t0\n"
            + "JOIN shop.employees t1 ON t1.id = t0.manager_id\n"
            + "WHERE t0.id = 5\n  AND t1.id IS NOT NULL\nORDER BY t1.id\nLIMIT 26",
        sql(expand(model, "Employee", "reportsTo", FORWARD, List.of(5))));
    assertEquals(
        "SELECT t0.id, t1.id, t1.name\nFROM shop.employees t0\n"
            + "JOIN shop.employees t1 ON t1.manager_id = t0.id\n"
            + "WHERE t0.id = 1\n  AND t1.id IS NOT NULL\nORDER BY t1.id\nLIMIT 26",
        sql(expand(model, "Employee", "reportsTo", INVERSE, List.of(1))));
  }

  @Test
  void aJoinOverSeveralColumnsEquatesEachPair() {
    assertEquals(
        "SELECT t0.id, t1.tenant_id, t1.account_id\nFROM shop.invoices t0\n"
            + "JOIN shop.accounts t1 ON t1.tenant_id = t0.tenant AND t1.account_id = t0.account\n"
            + "WHERE t0.id = 9\n  AND t1.tenant_id IS NOT NULL\n  AND t1.account_id IS NOT NULL\n"
            + "ORDER BY t1.tenant_id, t1.account_id\nLIMIT 26",
        sql(expand(model(billing(), POSTGRES), "Invoice", "billedTo", FORWARD, List.of(9))));
  }

  @Test
  void aJoinThatIsOnlyInferredIsNotFollowed() {
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COLUMN_RELATION,
            POSTGRES,
            List.of(
                COLUMN_RELATION.bindings().getFirst(),
                orders(placedBy(OntologyJoinStatus.INFERRED))));

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Order", "placedBy", FORWARD, List.of(31)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "The join of relation "
            + PLACED_BY
            + " from class "
            + ORDER
            + " to class "
            + CUSTOMER
            + " is not confirmed",
        refused.getMessage());
  }

  @Test
  void aConfirmedJoinOntoAnotherTableThanTheIdentityTableOfTheRelatedClassIsNeverFollowed() {
    final ColumnBindingSpec ontoOrders =
        new ColumnBindingSpec(
            "placedBy",
            "customer_id",
            new JoinSpec(
                "orders", OntologyJoinStatus.CONFIRMED, List.of("customer_id"), List.of("id")));
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COLUMN_RELATION,
            POSTGRES,
            List.of(COLUMN_RELATION.bindings().getFirst(), orders(ontoOrders)));
    final String message =
        "Relation "
            + PLACED_BY
            + " has no join from class "
            + ORDER
            + " to the identity table of class "
            + CUSTOMER;

    final ClientErrorException forward =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Order", "placedBy", FORWARD, List.of(31)));
    final ClientErrorException inverse =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Customer", "placedBy", INVERSE, List.of(2)));

    assertEquals(409, forward.getResponse().getStatus());
    assertEquals(message, forward.getMessage());
    assertEquals(409, inverse.getResponse().getStatus());
    assertEquals(message, inverse.getMessage());
  }

  @Test
  void aRelationWithNoJoinGivesNoStatementInEitherDirection() {
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COLUMN_RELATION,
            POSTGRES,
            List.of(COLUMN_RELATION.bindings().getFirst(), orders(null)));
    final String message =
        "Relation "
            + PLACED_BY
            + " has no join from class "
            + ORDER
            + " to the identity table of class "
            + CUSTOMER;

    final ClientErrorException forward =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Order", "placedBy", FORWARD, List.of(31)));
    final ClientErrorException inverse =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Customer", "placedBy", INVERSE, List.of(2)));

    assertEquals(409, forward.getResponse().getStatus());
    assertEquals(message, forward.getMessage());
    assertEquals(message, inverse.getMessage());
  }

  @Test
  void aLinkTableTheReaderMayNotViewIsRefusedWithoutBeingNamed() {
    final OntologyMappingShapeModel model = model(LINK_TABLE, POSTGRES).hide("order_items");

    final AuthorizationException refused =
        assertThrows(
            AuthorizationException.class,
            () -> expand(model, "Product", "contains", INVERSE, List.of("A-1")));

    assertEquals(
        "The table that links class https://example.org/linkTable#Order to class"
            + " https://example.org/linkTable#Product for relation"
            + " https://example.org/linkTable#contains is not visible to you",
        refused.getMessage());
  }

  @Test
  void theJoinThatIsFollowedNeverDependsOnWhichTablesTheReaderMayView() {
    final Shape shape = twoLinkTables();

    assertEquals(
        List.of("orders", "order_items", "products"),
        read(expand(model(shape, POSTGRES), "Order", "contains", FORWARD, List.of(1))));
    assertThrows(
        AuthorizationException.class,
        () ->
            expand(
                model(shape, POSTGRES).hide("order_items"),
                "Order",
                "contains",
                FORWARD,
                List.of(1)));
  }

  @Test
  void aLinkTableThatNoLongerExistsHoldsNoJoin() {
    final OntologyMappingShapeModel model = model(LINK_TABLE, POSTGRES).delete("order_items");

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Order", "contains", FORWARD, List.of(1)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Relation https://example.org/linkTable#contains has no join from class"
            + " https://example.org/linkTable#Order to the identity table of class"
            + " https://example.org/linkTable#Product",
        refused.getMessage());
  }

  @Test
  void theIdentityTableOfTheRelatedClassMustExistAndBeVisible() {
    final OntologyMappingShapeModel unbound =
        new OntologyMappingShapeModel(
            COLUMN_RELATION, POSTGRES, List.of(COLUMN_RELATION.bindings().getLast()));
    final OntologyMappingShapeModel hidden = model(COLUMN_RELATION, POSTGRES).hide("customers");

    final ClientErrorException missing =
        assertThrows(
            ClientErrorException.class,
            () -> expand(unbound, "Order", "placedBy", FORWARD, List.of(31)));
    final AuthorizationException refused =
        assertThrows(
            AuthorizationException.class,
            () -> expand(hidden, "Order", "placedBy", FORWARD, List.of(31)));

    assertEquals(409, missing.getResponse().getStatus());
    assertEquals("Class " + CUSTOMER + " has no identity table", missing.getMessage());
    assertEquals(
        "The identity table of class " + CUSTOMER + " is not visible to you", refused.getMessage());
  }

  @Test
  void aJoinColumnThatLeftItsTableGivesNoStatement() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION, POSTGRES);
    model.table("orders").getColumns().removeIf(column -> column.getName().equals("customer_id"));

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Order", "placedBy", FORWARD, List.of(31)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Column customer_id of warehouse.sales.shop.orders no longer exists", refused.getMessage());
  }

  @Test
  void aRelatedTableInAnotherDatabaseGivesNoStatement() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION, POSTGRES);
    model.table("customers").setFullyQualifiedName("warehouse.marketing.shop.customers");

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class,
            () -> expand(model, "Order", "placedBy", FORWARD, List.of(31)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Table warehouse.marketing.shop.customers is in another database than the identity table"
            + " of class "
            + ORDER,
        refused.getMessage());
  }

  @Test
  void theKeyOfTheStartRecordIsParsedAsTheKeyOfItsIdentityTable() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION, POSTGRES);

    assertEquals(
        "The key has 1 column but the request gives 2 values",
        assertThrows(
                BadRequestException.class,
                () -> expand(model, "Order", "placedBy", FORWARD, List.of(31, 32)))
            .getMessage());
    assertEquals(
        "The value for column id does not parse as INT: a whole number is written in ASCII"
            + " digits, with a leading minus sign when negative and no leading zeros",
        assertThrows(
                BadRequestException.class,
                () -> expand(model, "Order", "placedBy", FORWARD, List.of("31 OR 1=1")))
            .getMessage());
  }

  @Test
  void aKeyOfOneColumnPagesByTheRelatedKeyAndStartsAfterTheGivenOne() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION, POSTGRES);

    assertEquals(
        "SELECT t0.id, t1.id\nFROM shop.customers t0\n"
            + "JOIN shop.orders t1 ON t1.customer_id = t0.id\n"
            + "WHERE t0.id = 1\n  AND t1.id IS NOT NULL\n  AND t1.id > 25\n"
            + "ORDER BY t1.id\nLIMIT 26",
        sql(expand(model, "Customer", "placedBy", INVERSE, List.of(1), List.of(25))));
  }

  @Test
  void aKeyOfTwoColumnsComparesTheFirstPartThenTheSecondWithoutARowValue() {
    final OntologyMappingShapeModel model = model(PAGED_COMPOSITE_RELATED_KEY, POSTGRES);

    assertEquals(
        "SELECT t0.id, t1.ledger, t1.seq\nFROM shop.accounts t0\n"
            + "JOIN shop.entries t1 ON t1.account_id = t0.id\n"
            + "WHERE t0.id = 1\n  AND t1.ledger IS NOT NULL\n  AND t1.seq IS NOT NULL\n"
            + "  AND (t1.ledger > 'a' OR (t1.ledger = 'a' AND t1.seq > 25))\n"
            + "ORDER BY t1.ledger, t1.seq\nLIMIT 26",
        sql(expand(model, "Account", "postedTo", INVERSE, List.of(1), List.of("a", 25))));
    assertEquals(
        "SELECT TOP 26 t0.[id], t1.[ledger], t1.[seq]\nFROM [shop].[accounts] t0\n"
            + "JOIN [shop].[entries] t1 ON t1.[account_id] = t0.[id]\n"
            + "WHERE t0.[id] = 1\n  AND t1.[ledger] IS NOT NULL\n  AND t1.[seq] IS NOT NULL\n"
            + "  AND (t1.[ledger] > N'a' OR (t1.[ledger] = N'a' AND t1.[seq] > 25))\n"
            + "ORDER BY t1.[ledger], t1.[seq]",
        sql(
            expand(
                model(PAGED_COMPOSITE_RELATED_KEY, "Mssql"),
                "Account",
                "postedTo",
                INVERSE,
                List.of(1),
                List.of("a", 25))));
  }

  @Test
  void aKeyOfTwoColumnsOrdersByBothPartsInKeyOrderWhenNoKeyIsGiven() {
    assertEquals(
        "SELECT t0.`id`, t1.`ledger`, t1.`seq`\nFROM `shop`.`accounts` t0\n"
            + "JOIN `shop`.`entries` t1 ON t1.`account_id` = t0.`id`\n"
            + "WHERE t0.`id` = 1\n  AND t1.`ledger` IS NOT NULL\n  AND t1.`seq` IS NOT NULL\n"
            + "ORDER BY t1.`ledger`, t1.`seq`\nLIMIT 26",
        sql(
            expand(
                model(PAGED_COMPOSITE_RELATED_KEY, "Mysql"),
                "Account",
                "postedTo",
                INVERSE,
                List.of(1))));
  }

  @Test
  void theOrderIsTheKeyOfTheRelatedClassAndTheStartKeyNeverOrdersTheRows() {
    final OntologyMappingShapeModel model = model(PAGED_COMPOSITE_RELATED_KEY, POSTGRES);

    assertEquals(
        List.of(1, 2), expand(model, "Account", "postedTo", INVERSE, List.of(1), null).orderedBy());
    assertEquals(
        List.of(2), expand(model, "Entry", "postedTo", FORWARD, List.of("b", 7), null).orderedBy());
    assertEquals(
        "SELECT t0.ledger, t0.seq, t1.id, t1.name\nFROM shop.entries t0\n"
            + "JOIN shop.accounts t1 ON t1.id = t0.account_id\n"
            + "WHERE t0.ledger = 'b'\n  AND t0.seq = 7\n  AND t1.id IS NOT NULL\n"
            + "  AND t1.id > 0\nORDER BY t1.id\nLIMIT 26",
        sql(expand(model, "Entry", "postedTo", FORWARD, List.of("b", 7), List.of(0))));
  }

  @Test
  void aFindStatementStaysWithoutAnOrderAndOnlyAnExpandStatementIsOrdered() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION, POSTGRES);
    final RecordStatement find = OntologyConceptSqlGenerator.find(model.mapped("Customer"), null);

    assertEquals(
        "SELECT t0.id, t0.name\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find));
    assertEquals(List.of(), find.orderedBy());
    assertEquals(
        List.of(1), expand(model, "Customer", "placedBy", INVERSE, List.of(1), null).orderedBy());
  }

  @Test
  void anAfterOfTheWrongTypeOrTheWrongLengthIsRefusedAsTheKeyIs() {
    final OntologyMappingShapeModel model = model(PAGED_COMPOSITE_RELATED_KEY, POSTGRES);

    assertEquals(
        "The value for column seq does not parse as INT: a whole number is written in ASCII"
            + " digits, with a leading minus sign when negative and no leading zeros",
        assertThrows(
                BadRequestException.class,
                () ->
                    expand(
                        model,
                        "Account",
                        "postedTo",
                        INVERSE,
                        List.of(1),
                        List.of("a", "25 OR 1=1")))
            .getMessage());
    assertEquals(
        "The after key has 2 columns but the request gives 1 value",
        assertThrows(
                BadRequestException.class,
                () -> expand(model, "Account", "postedTo", INVERSE, List.of(1), List.of("a")))
            .getMessage());
    assertEquals(
        "The after key has 2 columns but the request gives 3 values",
        assertThrows(
                BadRequestException.class,
                () -> expand(model, "Account", "postedTo", INVERSE, List.of(1), List.of("a", 1, 2)))
            .getMessage());
    assertEquals(
        sql(expand(model, "Account", "postedTo", INVERSE, List.of(1))),
        sql(expand(model, "Account", "postedTo", INVERSE, List.of(1), List.of())));
  }

  @Test
  void aKeyOfThreeColumnsKeepsEveryEqualityOfTheLeadingPartsInEachLaterDisjunct() {
    final OntologyMappingShapeModel model = model(heldItems(tripleKey()), POSTGRES);

    final RecordStatement page =
        expand(model, "Owner", "heldBy", INVERSE, List.of(1), List.of("m", 5, 5));

    assertEquals(
        "SELECT t0.id, t1.k1, t1.k2, t1.k3\nFROM shop.owners t0\n"
            + "JOIN shop.items t1 ON t1.owner_id = t0.id\n"
            + "WHERE t0.id = 1\n  AND t1.k1 IS NOT NULL\n  AND t1.k2 IS NOT NULL\n"
            + "  AND t1.k3 IS NOT NULL\n"
            + "  AND (t1.k1 > 'm' OR (t1.k1 = 'm' AND t1.k2 > 5)"
            + " OR (t1.k1 = 'm' AND t1.k2 = 5 AND t1.k3 > 5))\n"
            + "ORDER BY t1.k1, t1.k2, t1.k3\nLIMIT 26",
        sql(page));
    assertEquals(List.of(1, 2, 3), page.orderedBy());
  }

  @Test
  void aRelatedKeyWithAJsonColumnWritesNoOrderAndNoOrderedByAndTakesNoAfter() {
    final OntologyMappingShapeModel model =
        model(heldItems(List.of(new ColumnSpec("id", ColumnDataType.JSON))), POSTGRES);

    final RecordStatement first = expand(model, "Owner", "heldBy", INVERSE, List.of(1));

    assertEquals(
        "SELECT t0.id, t1.id\nFROM shop.owners t0\n"
            + "JOIN shop.items t1 ON t1.owner_id = t0.id\n"
            + "WHERE t0.id = 1\n  AND t1.id IS NOT NULL\nLIMIT 26",
        sql(first));
    assertEquals(List.of(), first.orderedBy());
    assertEquals(
        "SQL generation does not support column type JSON of column id",
        assertThrows(
                BadRequestException.class,
                () -> expand(model, "Owner", "heldBy", INVERSE, List.of(1), List.of(1)))
            .getMessage());
  }

  @Test
  void aRelatedKeyWithABlobOrAnArrayColumnAmongOthersWritesNoOrder() {
    for (final ColumnDataType type : List.of(ColumnDataType.BLOB, ColumnDataType.ARRAY)) {
      final OntologyMappingShapeModel model =
          model(
              heldItems(
                  List.of(new ColumnSpec("k1", ColumnDataType.INT), new ColumnSpec("k2", type))),
              POSTGRES);

      final RecordStatement first = expand(model, "Owner", "heldBy", INVERSE, List.of(1));

      assertEquals(
          "SELECT t0.id, t1.k1, t1.k2\nFROM shop.owners t0\n"
              + "JOIN shop.items t1 ON t1.owner_id = t0.id\n"
              + "WHERE t0.id = 1\n  AND t1.k1 IS NOT NULL\n  AND t1.k2 IS NOT NULL\nLIMIT 26",
          sql(first));
      assertEquals(List.of(), first.orderedBy());
      assertEquals(
          "SQL generation does not support column type " + type.value() + " of column k2",
          assertThrows(
                  BadRequestException.class,
                  () -> expand(model, "Owner", "heldBy", INVERSE, List.of(1), List.of(1, 1)))
              .getMessage());
    }
  }

  @Test
  void aStartKeyWithAJsonColumnIsRefusedAsBefore() {
    final OntologyMappingShapeModel model =
        model(heldItems(List.of(new ColumnSpec("id", ColumnDataType.JSON))), POSTGRES);

    assertEquals(
        "SQL generation does not support column type JSON of column id",
        assertThrows(
                BadRequestException.class,
                () -> expand(model, "Item", "heldBy", FORWARD, List.of(1)))
            .getMessage());
  }

  private static OntologyMappingShapeModel model(final Shape shape, final String serviceType) {
    return new OntologyMappingShapeModel(shape, serviceType);
  }

  private static RecordStatement expand(
      final OntologyMappingShapeModel model,
      final String type,
      final String relation,
      final OntologyStatementDirection direction,
      final List<?> key) {
    return expand(model, type, relation, direction, key, null);
  }

  private static RecordStatement expand(
      final OntologyMappingShapeModel model,
      final String type,
      final String relation,
      final OntologyStatementDirection direction,
      final List<?> key,
      final List<?> after) {
    return OntologyConceptSqlGenerator.expand(model.path(type, relation, direction), key, after);
  }

  /** The orders table of the column relation shape, with another join for its relation or none. */
  private static BindingSpec orders(final ColumnBindingSpec placedBy) {
    final List<ColumnBindingSpec> columns = new ArrayList<>();
    columns.add(new ColumnBindingSpec("orderTotal", "total", null));
    if (placedBy != null) {
      columns.add(placedBy);
    }
    return new BindingSpec(
        "Order", "orders", OntologyBindingRole.IDENTITY, List.of("id"), null, columns);
  }

  private static ColumnBindingSpec placedBy(final OntologyJoinStatus status) {
    return new ColumnBindingSpec(
        "placedBy",
        "customer_id",
        new JoinSpec("customers", status, List.of("customer_id"), List.of("id")));
  }

  /** The link table shape with a row filter on each of its three tables. */
  static OntologyMappingShapeModel filteredLinkTable(final String serviceType) {
    return new OntologyMappingShapeModel(
        LINK_TABLE,
        serviceType,
        List.of(
            new BindingSpec(
                "Order",
                "orders",
                OntologyBindingRole.IDENTITY,
                List.of("id"),
                new FilterSpec("channel", OntologyRowFilterOperator.EQUALS, "web"),
                List.of(new ColumnBindingSpec("orderChannel", "channel", null))),
            new BindingSpec(
                "Product",
                "products",
                OntologyBindingRole.IDENTITY,
                List.of("sku"),
                new FilterSpec("title", OntologyRowFilterOperator.NOT_EQUALS, "Drill"),
                List.of(new ColumnBindingSpec("productTitle", "title", null))),
            new BindingSpec(
                "Order",
                "order_items",
                OntologyBindingRole.CONTRIBUTING,
                List.of("order_id"),
                new FilterSpec("quantity", OntologyRowFilterOperator.GREATER_THAN, 0),
                LINK_TABLE.bindings().getLast().columns())));
  }

  /** The link table shape with a second link table that holds the same relation. */
  private static Shape twoLinkTables() {
    final List<TableSpec> tables = new ArrayList<>(LINK_TABLE.tables());
    tables.add(
        new TableSpec(
            "order_lines",
            List.of(
                new ColumnSpec("order_id", ColumnDataType.INT),
                new ColumnSpec("product_sku", ColumnDataType.VARCHAR)),
            List.of()));
    final List<BindingSpec> bindings = new ArrayList<>(LINK_TABLE.bindings());
    bindings.add(
        new BindingSpec(
            "Order",
            "order_lines",
            OntologyBindingRole.CONTRIBUTING,
            List.of("order_id"),
            null,
            List.of(
                new ColumnBindingSpec(
                    "contains",
                    "product_sku",
                    new JoinSpec(
                        "products",
                        OntologyJoinStatus.CONFIRMED,
                        List.of("product_sku"),
                        List.of("sku"))))));
    return new Shape(
        LINK_TABLE.name(),
        tables,
        LINK_TABLE.classes(),
        LINK_TABLE.properties(),
        bindings,
        List.of());
  }

  /** One class whose relation reaches the same class: an employee reports to an employee. */
  private static Shape staff() {
    return new Shape(
        "staff",
        List.of(
            new TableSpec(
                "employees",
                List.of(
                    new ColumnSpec("id", ColumnDataType.INT),
                    new ColumnSpec("manager_id", ColumnDataType.INT),
                    new ColumnSpec("name", ColumnDataType.VARCHAR)),
                List.of())),
        List.of("Employee"),
        List.of(
            new PropertySpec("employeeName", true, "Employee", null),
            new PropertySpec("reportsTo", false, "Employee", "Employee")),
        List.of(
            new BindingSpec(
                "Employee",
                "employees",
                OntologyBindingRole.IDENTITY,
                List.of("id"),
                null,
                List.of(
                    new ColumnBindingSpec("employeeName", "name", null),
                    new ColumnBindingSpec(
                        "reportsTo",
                        "manager_id",
                        new JoinSpec(
                            "employees",
                            OntologyJoinStatus.CONFIRMED,
                            List.of("manager_id"),
                            List.of("id")))))),
        List.of());
  }

  private static List<ColumnSpec> tripleKey() {
    return List.of(
        new ColumnSpec("k1", ColumnDataType.VARCHAR),
        new ColumnSpec("k2", ColumnDataType.INT),
        new ColumnSpec("k3", ColumnDataType.DECIMAL));
  }

  /**
   * An item names its owner. The items table holds the given key columns and the owner column, and
   * the identity of the item is the key. Not part of {@code OntologyMappingShapes.all()}.
   */
  static Shape heldItems(final List<ColumnSpec> key) {
    final List<ColumnSpec> columns = new ArrayList<>(key);
    columns.add(new ColumnSpec("owner_id", ColumnDataType.INT));
    return new Shape(
        "heldItems",
        List.of(
            new TableSpec(
                "owners",
                List.of(
                    new ColumnSpec("id", ColumnDataType.INT),
                    new ColumnSpec("name", ColumnDataType.VARCHAR)),
                List.of()),
            new TableSpec("items", columns, List.of())),
        List.of("Owner", "Item"),
        List.of(new PropertySpec("heldBy", false, "Item", "Owner")),
        List.of(
            new BindingSpec(
                "Owner", "owners", OntologyBindingRole.IDENTITY, List.of("id"), null, List.of()),
            new BindingSpec(
                "Item",
                "items",
                OntologyBindingRole.IDENTITY,
                key.stream().map(ColumnSpec::name).toList(),
                null,
                List.of(
                    new ColumnBindingSpec(
                        "heldBy",
                        "owner_id",
                        new JoinSpec(
                            "owners",
                            OntologyJoinStatus.CONFIRMED,
                            List.of("owner_id"),
                            List.of("id")))))),
        List.of());
  }

  /** An invoice names its account with two columns, the two-column key of the accounts table. */
  private static Shape billing() {
    return new Shape(
        "billing",
        List.of(
            new TableSpec(
                "accounts",
                List.of(
                    new ColumnSpec("tenant_id", ColumnDataType.VARCHAR),
                    new ColumnSpec("account_id", ColumnDataType.INT)),
                List.of()),
            new TableSpec(
                "invoices",
                List.of(
                    new ColumnSpec("id", ColumnDataType.INT),
                    new ColumnSpec("tenant", ColumnDataType.VARCHAR),
                    new ColumnSpec("account", ColumnDataType.INT)),
                List.of())),
        List.of("Account", "Invoice"),
        List.of(new PropertySpec("billedTo", false, "Invoice", "Account")),
        List.of(
            new BindingSpec(
                "Account",
                "accounts",
                OntologyBindingRole.IDENTITY,
                List.of("tenant_id", "account_id"),
                null,
                List.of()),
            new BindingSpec(
                "Invoice",
                "invoices",
                OntologyBindingRole.IDENTITY,
                List.of("id"),
                null,
                List.of(
                    new ColumnBindingSpec(
                        "billedTo",
                        "account",
                        new JoinSpec(
                            "accounts",
                            OntologyJoinStatus.CONFIRMED,
                            List.of("tenant", "account"),
                            List.of("tenant_id", "account_id")))))),
        List.of());
  }
}
