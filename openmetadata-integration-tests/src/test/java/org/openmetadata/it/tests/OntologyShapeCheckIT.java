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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.CUSTOM_SQL;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.MEMBERS;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.PARTIES;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.addRows;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.assertCounts;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.check;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.contributing;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.countParameters;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.data;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identityTable;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.integer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.joined;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.mapping;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.parameter;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.read;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.relation;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.row;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.table;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.text;
import static org.openmetadata.schema.api.data.OntologyShapePart.CLASS;
import static org.openmetadata.schema.api.data.OntologyShapePart.IN;
import static org.openmetadata.schema.api.data.OntologyShapePart.MAX_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.MIN_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.RANGE;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * Runs the generated tests of {@code GET /v1/ontologyConcepts/{id}/shapeChecks} on the database
 * this suite runs on. Each test runs twice: on rows that satisfy its constraint, where it must
 * count no record, and on rows that break it, where it must count exactly the records the case
 * names and list their keys.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckIT extends BaseOntologyApprovalIT {
  private static final List<List<String>> NO_KEYS = List.of();
  private static final String MYSQL = "mysql";

  /** Web orders only, each with the products a link table gives it. */
  private static final Shape BASKETS =
      mapping(
          "baskets",
          List.of(
              table(
                  "orders",
                  List.of(integer("id"), text("channel")),
                  row(1, "web"),
                  row(2, "web"),
                  row(7, "internal")),
              table(
                  "products",
                  List.of(text("sku"), text("title")),
                  row("A-1", "Anvil"),
                  row("B-2", "Bolt")),
              table(
                  "order_items",
                  List.of(integer("order_id"), text("product_sku"), integer("quantity")),
                  row(1, "A-1", 2),
                  row(1, "A-1", 3),
                  row(2, "B-2", 1),
                  row(7, "ZZ-9", 0),
                  row(99, "ZZ-9", 0))),
          List.of("Order", "Product"),
          List.of(
              data("orderChannel", "Order"),
              data("productTitle", "Product"),
              data("itemQuantity", "Order"),
              relation("contains", "Order", "Product")),
          identityTable(
              "Order",
              "orders",
              List.of("id"),
              new FilterSpec("channel", OntologyRowFilterOperator.EQUALS, "web"),
              bound("orderChannel", "channel")),
          identityTable(
              "Product", "products", List.of("sku"), null, bound("productTitle", "title")),
          contributing(
              "Order",
              "order_items",
              List.of("order_id"),
              bound("itemQuantity", "quantity"),
              joined("contains", "product_sku", "products", "sku")));

  /** A shipment names its account with two columns, the two-column key of the account table. */
  private static final Shape SHIPMENTS =
      mapping(
          "shipments",
          List.of(
              table(
                  "accounts",
                  List.of(text("tenant"), integer("account_no"), text("tier")),
                  row("eu", 1, "gold"),
                  row("us", 1, "silver")),
              table(
                  "shipments",
                  List.of(
                      text("tenant"),
                      integer("shipment_no"),
                      text("account_tenant"),
                      integer("account_no")),
                  row("eu", 10, "eu", 1),
                  row("us", 11, "us", 1))),
          List.of("Account", "Shipment"),
          List.of(data("accountTier", "Account"), relation("shippedTo", "Shipment", "Account")),
          identityTable(
              "Account",
              "accounts",
              List.of("tenant", "account_no"),
              null,
              bound("accountTier", "tier")),
          identityTable(
              "Shipment",
              "shipments",
              List.of("tenant", "shipment_no"),
              null,
              joined(
                  "shippedTo",
                  "accounts",
                  List.of("account_tenant", "account_no"),
                  List.of("tenant", "account_no"))));

  @Test
  void aNullIsNoValueAndARowWithoutAKeyIsNoRecord(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "members");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, MEMBERS).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "MemberShape",
          "Member",
          on(fixture, "email-required", "memberEmail").withMinCount(1),
          on(fixture, "email-once", "memberEmail").withMaxCount(1),
          on(fixture, "email-listed", "memberEmail")
              .withIn(literals("ada@example.org", "grace@example.org")),
          on(fixture, "age-range", "memberAge")
              .withMinInclusive(limit("0"))
              .withMaxInclusive(limit("120")));

      final OntologyShapeChecks checks = checks(admin(), fixture.type("Member"), DRAFT);
      final OntologyShapeCheck required = check(checks, "email-required", MIN_COUNT);
      final OntologyShapeCheck once = check(checks, "email-once", MAX_COUNT);
      final OntologyShapeCheck listed = check(checks, "email-listed", IN);
      final OntologyShapeCheck range = check(checks, "age-range", RANGE);

      final String id = fixture.name("id");
      final String countOfListed =
          String.join(
              "\n",
              "SELECT COUNT(*) AS violations",
              "FROM (",
              "  SELECT DISTINCT t0." + id + " AS k0",
              "  FROM " + fixture.from("members") + " t0",
              "  WHERE t0." + id + " IS NOT NULL",
              "    AND t0."
                  + fixture.name("email")
                  + " NOT IN ('ada@example.org', 'grace@example.org')",
              ") c");
      assertEquals(CUSTOM_SQL, listed.getTestDefinition());
      assertEquals(
          "<#E::table::" + fixture.table("members").getFullyQualifiedName() + ">",
          listed.getEntityLink());
      assertEquals(countParameters(countOfListed), listed.getParameterValues());
      assertEquals(List.of(List.of("email")), listed.getColumns());
      for (final OntologyShapeCheck check : List.of(required, once, listed, range)) {
        assertCounts("0", NO_KEYS, check);
      }

      // Member 3 has no email. Member 4 has one in its second row. The row with no id is no member.
      addRows(
          fixture,
          "members",
          row(3, null, null),
          row(4, null, 50),
          row(4, "ada@example.org", 50),
          row(null, "nobody@example.org", 500),
          row(5, "intruder@example.org", 200),
          row(6, "ada@example.org", 1),
          row(6, "grace@example.org", 1),
          row(7, "ada@example.org", 2),
          row(7, "ada@example.org", 2));

      assertCounts("1", List.of(List.of("3")), required);
      assertCounts("1", List.of(List.of("6")), once);
      assertCounts("1", List.of(List.of("5")), listed);
      assertCounts("1", List.of(List.of("5")), range);
    }
  }

  @Test
  void aRelationReachesOnlyTheRecordsOfTheClassItNamesOnASharedTable(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "parties");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, PARTIES).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "OrderShape",
          "Order",
          on(fixture, "placed-by", "placedBy")
              .withMinCount(1)
              .withMaxCount(1)
              .withClassIri(fixture.type("Person").getIri()));
      declare(
          ontology,
          fixture,
          "PersonShape",
          "Person",
          on(fixture, "name-listed", "personName").withIn(literals("Ada", "Grace")));

      final OntologyShapeChecks orders = checks(admin(), fixture.type("Order"), DRAFT);
      final OntologyShapeCheck placed = check(orders, "placed-by", MIN_COUNT);
      final OntologyShapeCheck placedOnce = check(orders, "placed-by", MAX_COUNT);
      final OntologyShapeCheck byPerson = check(orders, "placed-by", CLASS);
      final OntologyShapeCheck named =
          check(checks(admin(), fixture.type("Person"), DRAFT), "name-listed", IN);

      assertEquals(
          List.of(read(fixture, "Order", "orders", 1L), read(fixture, "Person", "parties", 1L)),
          byPerson.getReadBindings());
      assertEquals(fixture.table("orders").getId(), byPerson.getTable().getId());
      assertEquals(List.of(List.of("party_id")), byPerson.getColumns());
      // Ada placed two orders, and an order still has one person. Initech is no person.
      for (final OntologyShapeCheck check : List.of(placed, placedOnce, byPerson, named)) {
        assertCounts("0", NO_KEYS, check);
      }

      // Order 103 names a party that no row holds, and order 104 an organization.
      addRows(
          fixture,
          "orders",
          row(103, 999, new BigDecimal("1.00")),
          row(104, 10, new BigDecimal("1.00")),
          row(105, null, new BigDecimal("1.00")),
          row(106, 1, new BigDecimal("1.00")),
          row(106, 2, new BigDecimal("1.00")));
      addRows(fixture, "parties", row(3, "person", "Mallory"), row(11, "org", "Globex"));

      assertCounts("1", List.of(List.of("105")), placed);
      assertCounts("1", List.of(List.of("106")), placedOnce);
      assertCounts("2", List.of(List.of("103"), List.of("104")), byPerson);
      assertCounts("1", List.of(List.of("3")), named);
    }
  }

  @Test
  void aLinkTableGivesARecordItsValuesAndAnOrphanRowGivesNone(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "baskets");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, BASKETS).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "OrderShape",
          "Order",
          on(fixture, "contains", "contains")
              .withMinCount(1)
              .withMaxCount(1)
              .withClassIri(fixture.type("Product").getIri()),
          on(fixture, "quantity", "itemQuantity").withMinInclusive(limit("1")));

      final OntologyShapeChecks checks = checks(admin(), fixture.type("Order"), DRAFT);
      final OntologyShapeCheck some = check(checks, "contains", MIN_COUNT);
      final OntologyShapeCheck one = check(checks, "contains", MAX_COUNT);
      final OntologyShapeCheck products = check(checks, "contains", CLASS);
      final OntologyShapeCheck quantity = check(checks, "quantity", RANGE);

      assertEquals(fixture.table("order_items").getId(), products.getTable().getId());
      assertEquals(
          List.of(
              read(fixture, "Order", "orders", 2L),
              read(fixture, "Order", "order_items", 2L),
              read(fixture, "Product", "products", 1L)),
          products.getReadBindings());
      // The same link twice is one value. The rows of orders 7 and 99 belong to no record.
      for (final OntologyShapeCheck check : List.of(some, one, products, quantity)) {
        assertCounts("0", NO_KEYS, check);
      }

      // Order 3 has a row that names no product, and order 6 has no row at all.
      addRows(fixture, "orders", row(3, "web"), row(4, "web"), row(5, "web"), row(6, "web"));
      addRows(
          fixture,
          "order_items",
          row(2, "A-1", 1),
          row(3, null, 1),
          row(4, "X-0", 5),
          row(5, "B-2", 0));

      assertCounts("2", List.of(List.of("3"), List.of("6")), some);
      assertCounts("1", List.of(List.of("2")), one);
      assertCounts("1", List.of(List.of("4")), products);
      assertCounts("1", List.of(List.of("5")), quantity);
    }
  }

  @Test
  void aTwoColumnKeyAndATwoColumnJoinAreComparedColumnByColumn(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "shipments");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, SHIPMENTS).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "ShipmentShape",
          "Shipment",
          on(fixture, "shipped-to", "shippedTo")
              .withMinCount(1)
              .withClassIri(fixture.type("Account").getIri()));
      declare(
          ontology,
          fixture,
          "AccountShape",
          "Account",
          on(fixture, "tier-listed", "accountTier").withIn(literals("gold", "silver")));

      final OntologyShapeChecks shipments = checks(admin(), fixture.type("Shipment"), DRAFT);
      final OntologyShapeCheck shipped = check(shipments, "shipped-to", MIN_COUNT);
      final OntologyShapeCheck toAccount = check(shipments, "shipped-to", CLASS);
      final OntologyShapeCheck tier =
          check(checks(admin(), fixture.type("Account"), DRAFT), "tier-listed", IN);

      assertEquals(
          List.of(List.of("account_tenant"), List.of("account_no")), toAccount.getColumns());
      for (final OntologyShapeCheck check : List.of(shipped, toAccount, tier)) {
        assertCounts("0", NO_KEYS, check);
      }

      // Shipment 12 names half an account, and shipment 13 an account of another tenant.
      addRows(
          fixture,
          "shipments",
          row("eu", 12, "eu", null),
          row("eu", 13, "us", 2),
          row(null, 14, "eu", 9));
      addRows(fixture, "accounts", row("eu", 2, "bronze"), row(null, 3, "bronze"));

      assertCounts("1", List.of(List.of("eu", "12")), shipped);
      assertCounts("1", List.of(List.of("eu", "13")), toAccount);
      assertCounts("1", List.of(List.of("eu", "2")), tier);
    }
  }

  @Test
  void aListedValueWithAQuoteAndAColonComparesEqualToTheStoredValue(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "listed");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, MEMBERS).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "MemberShape",
          "Member",
          on(fixture, "email-listed", "memberEmail")
              .withIn(literals("ada@example.org", "grace@example.org", "O'Brien", "mailto:a :b")));

      final OntologyShapeCheck listed =
          check(checks(admin(), fixture.type("Member"), DRAFT), "email-listed", IN);
      assertTrue(
          parameter(listed, "sqlExpression").contains("'O''Brien', 'mailto\\:a \\:b')"),
          () -> parameter(listed, "sqlExpression"));
      assertTrue(
          listed.getInspectionQuery().contains("'O''Brien', 'mailto:a :b')"),
          listed::getInspectionQuery);
      assertCounts("0", NO_KEYS, listed);

      addRows(
          fixture,
          "members",
          row(3, "O'Brien", 1),
          row(4, "mailto:a :b", 1),
          row(5, "O''Brien", 1));

      assertCounts("1", List.of(List.of("5")), listed);
    }
  }

  @Test
  void aListedValueIsEqualToAStoredOneWhenTheDatabaseSaysSo(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "collation");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, MEMBERS).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "MemberShape",
          "Member",
          on(fixture, "email-listed", "memberEmail")
              .withIn(literals("ada@example.org", "grace@example.org")));
      final boolean mysql = MYSQL.equals(fixture.family());
      final OntologyShapeCheck listed =
          check(checks(admin(), fixture.type("Member"), DRAFT), "email-listed", IN);
      assertCounts("0", NO_KEYS, listed);

      addRows(fixture, "members", row(3, "ADA@EXAMPLE.ORG", 1));

      // A Postgres text column tells the cases apart, and so does a MySQL column that compares
      // bytes. The same statement on the same rows counts nothing once the column ignores case.
      if (mysql) {
        collate(fixture, "utf8mb4_bin");
      }
      assertCounts("1", List.of(List.of("3")), listed);
      if (mysql) {
        collate(fixture, "utf8mb4_general_ci");
        assertCounts("0", NO_KEYS, listed);
      }
    }
  }

  /** Gives the email column of the members table of a MySQL database another collation. */
  private static void collate(final OntologyShapeFixture fixture, final String collation) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle.execute(
                    "ALTER TABLE "
                        + fixture.from("members")
                        + " MODIFY email VARCHAR(64) CHARACTER SET utf8mb4 COLLATE "
                        + collation));
  }
}
