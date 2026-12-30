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

import static org.openmetadata.service.ontology.OntologyMappingShapes.bound;
import static org.openmetadata.service.ontology.OntologyMappingShapes.columns;
import static org.openmetadata.service.ontology.OntologyMappingShapes.contributing;
import static org.openmetadata.service.ontology.OntologyMappingShapes.data;
import static org.openmetadata.service.ontology.OntologyMappingShapes.identity;
import static org.openmetadata.service.ontology.OntologyMappingShapes.integer;
import static org.openmetadata.service.ontology.OntologyMappingShapes.joined;
import static org.openmetadata.service.ontology.OntologyMappingShapes.relation;
import static org.openmetadata.service.ontology.OntologyMappingShapes.row;
import static org.openmetadata.service.ontology.OntologyMappingShapes.table;
import static org.openmetadata.service.ontology.OntologyMappingShapes.text;

import java.util.List;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementMeasure;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * Seven mappings of one relation, each with the two link counts of its relation, one for each
 * direction. Their tables hold the rows that a link count must treat each in its own way: a
 * related key with a null part, a pair stored twice, a start row the row filter excludes, a key
 * that no related row holds, and a link table that repeats a pair. Each count is a literal that a
 * person worked out from the rows.
 *
 * <p>These mappings are separate from {@link OntologyMappingShapes#all()} because their rows
 * would change the rows that the other statements of those shapes return.
 */
public final class OntologyLinkShapes {
  private static final List<String> LINKS_TO_CUSTOMER = columns("count Customer");
  private static final List<String> LINKS_TO_ORDER = columns("count Order");
  private static final List<String> LINKS_TO_PRODUCT = columns("count Product");
  private static final List<String> LINKS_TO_BRANCH = columns("count Branch");
  private static final List<String> LINKS_TO_EMPLOYEE = columns("count Employee");
  private static final List<String> LINKS_TO_ORGANIZATION = columns("count Organization");
  private static final List<String> LINKS_TO_PERSON = columns("count Person");

  private OntologyLinkShapes() {}

  /**
   * 1. A relation held in a column of an unfiltered identity table. Order 3 is stored twice, order
   * 4 names no customer, order 5 names a customer that no row holds, and one row has no id.
   *
   * <p>Forward, the pairs are (1,1), (2,1), (3,2) and (5,9). Inverse, they are customer 1 with
   * orders 1 and 2, and customer 2 with order 3, since customer 9 is no start record and the row
   * with no id has no related key.
   */
  public static final Shape COLUMN =
      new Shape(
          "linkColumn",
          List.of(
              table(
                  "customers",
                  List.of(integer("id"), text("name")),
                  row(1, "Ada Lovelace"),
                  row(2, "Grace Hopper"),
                  row(3, "Alan Turing")),
              table(
                  "orders",
                  List.of(integer("id"), integer("customer_id")),
                  row(1, 1),
                  row(2, 1),
                  row(3, 2),
                  row(3, 2),
                  row(4, null),
                  row(5, 9),
                  row(null, 1))),
          List.of("Order", "Customer"),
          List.of(relation("placedBy", "Order", "Customer")),
          List.of(
              identity("Customer", "customers", List.of("id"), null),
              identity(
                  "Order",
                  "orders",
                  List.of("id"),
                  null,
                  joined("placedBy", "customer_id", "customers", "id"))),
          both("Order", "Customer", "placedBy", LINKS_TO_CUSTOMER, 4, LINKS_TO_ORDER, 3));

  /**
   * 2. Two classes over one table, each with a row filter. A person works for an organization, and
   * the relation is held in the column {@code employer_id}. Person 1 is stored twice, person 3 has
   * no employer, person 4 names an employer that no row holds, person 6 names a vendor that is no
   * organization, and the vendor row 5 is no person.
   *
   * <p>Forward, the pairs are (1,10), (2,10), (4,99) and (6,11). Inverse, only organization 10 is
   * a start record, and a link is a pair with a person, so persons 1 and 2 count and vendor 5,
   * which the person filter excludes, does not.
   */
  public static final Shape FILTERED_START =
      new Shape(
          "linkFilteredStart",
          List.of(
              table(
                  "parties",
                  List.of(integer("id"), text("kind"), text("name"), integer("employer_id")),
                  row(1, "person", "Ada Lovelace", 10),
                  row(1, "person", "Ada Lovelace", 10),
                  row(2, "person", "Grace Hopper", 10),
                  row(3, "person", "Alan Turing", null),
                  row(4, "person", "Edsger Dijkstra", 99),
                  row(5, "vendor", "Initech", 10),
                  row(6, "person", "Barbara Liskov", 11),
                  row(10, "organization", "Acme", null),
                  row(11, "vendor", "Globex", null))),
          List.of("Person", "Organization"),
          List.of(relation("worksFor", "Person", "Organization")),
          List.of(
              identity(
                  "Person",
                  "parties",
                  List.of("id"),
                  new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "person"),
                  joined("worksFor", "employer_id", "parties", "id")),
              identity(
                  "Organization",
                  "parties",
                  List.of("id"),
                  new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "organization"))),
          both("Person", "Organization", "worksFor", LINKS_TO_ORGANIZATION, 4, LINKS_TO_PERSON, 2));

  /**
   * 3. A relation held in two columns, with a key of two columns at its far end. Employee 4 has no
   * tenant, employee 5 has no branch, employee 6 names a branch that no row holds, employee 1 is
   * stored twice, and one row has no id.
   *
   * <p>Forward, the pairs are (1,eu,1), (2,eu,1), (3,us,1) and (6,eu,7). Inverse, they are branch
   * (eu,1) with employees 1 and 2, and branch (us,1) with employee 3.
   */
  public static final Shape COMPOSITE_KEY =
      new Shape(
          "linkCompositeKey",
          List.of(
              table(
                  "branches",
                  List.of(text("tenant_id"), integer("branch_id"), text("name")),
                  row("eu", 1, "Berlin"),
                  row("eu", 2, "Paris"),
                  row("us", 1, "Austin")),
              table(
                  "employees",
                  List.of(integer("id"), text("tenant"), integer("branch")),
                  row(1, "eu", 1),
                  row(1, "eu", 1),
                  row(2, "eu", 1),
                  row(3, "us", 1),
                  row(4, null, 1),
                  row(5, "eu", null),
                  row(6, "eu", 7),
                  row(null, "eu", 1))),
          List.of("Employee", "Branch"),
          List.of(relation("worksAt", "Employee", "Branch")),
          List.of(
              identity("Branch", "branches", List.of("tenant_id", "branch_id"), null),
              identity(
                  "Employee",
                  "employees",
                  List.of("id"),
                  null,
                  twoColumnJoin(
                      "worksAt",
                      "branches",
                      List.of("tenant", "branch"),
                      List.of("tenant_id", "branch_id")))),
          both("Employee", "Branch", "worksAt", LINKS_TO_BRANCH, 4, LINKS_TO_EMPLOYEE, 3));

  /**
   * 4. A relation held in a link table that repeats a pair. Order 1 holds product A-1 twice, one
   * row has no order, one has no product, and order 3 names a product that no row holds.
   *
   * <p>Forward, the pairs are (1,A-1), (1,B-2), (2,A-1) and (3,Z-9). Inverse, they are product A-1
   * with orders 1 and 2, and product B-2 with order 1.
   */
  public static final Shape LINK_TABLE =
      new Shape(
          "linkLinkTable",
          List.of(
              table(
                  "orders",
                  List.of(integer("id"), text("channel")),
                  row(1, "web"),
                  row(2, "store"),
                  row(3, "web")),
              table(
                  "products",
                  List.of(text("sku"), text("title")),
                  row("A-1", "Anvil"),
                  row("B-2", "Bolt"),
                  row("C-3", "Crate"),
                  row("D-4", "Drill")),
              table(
                  "order_items",
                  List.of(integer("order_id"), text("product_sku"), integer("quantity")),
                  row(1, "A-1", 2),
                  row(1, "A-1", 7),
                  row(1, "B-2", 1),
                  row(2, "A-1", 1),
                  row(null, "B-2", 1),
                  row(2, null, 3),
                  row(3, "Z-9", 1),
                  row(7, "A-1", 1))),
          List.of("Order", "Product"),
          List.of(relation("contains", "Order", "Product")),
          List.of(
              identity("Order", "orders", List.of("id"), null),
              identity("Product", "products", List.of("sku"), null),
              contributing(
                  "Order",
                  "order_items",
                  List.of("order_id"),
                  joined("contains", "product_sku", "products", "sku"))),
          both("Order", "Product", "contains", LINKS_TO_PRODUCT, 4, LINKS_TO_ORDER, 3));

  /**
   * 5. A link table whose class has a key of two columns, so the table pairs two columns with it.
   * Line (eu,1,A-1) is stored twice, one line has no product, one names a product that no row
   * holds, and one has no order number.
   *
   * <p>Forward, the pairs are (eu,1,A-1), (eu,1,B-2), (eu,2,A-1) and (us,1,Q-0). Inverse, they
   * are product A-1 with orders (eu,1) and (eu,2), and product B-2 with order (eu,1).
   */
  public static final Shape COMPOSITE_LINK_TABLE =
      new Shape(
          "linkCompositeLinkTable",
          List.of(
              table(
                  "orders",
                  List.of(text("tenant"), integer("order_no"), text("channel")),
                  row("eu", 1, "web"),
                  row("eu", 2, "web"),
                  row("us", 1, "store")),
              table(
                  "products",
                  List.of(text("sku"), text("title")),
                  row("A-1", "Anvil"),
                  row("B-2", "Bolt")),
              table(
                  "order_lines",
                  List.of(text("tenant"), integer("order_no"), text("sku")),
                  row("eu", 1, "A-1"),
                  row("eu", 1, "A-1"),
                  row("eu", 1, "B-2"),
                  row("eu", 2, "A-1"),
                  row("us", 1, null),
                  row("us", 1, "Q-0"),
                  row("eu", null, "B-2"))),
          List.of("Order", "Product"),
          List.of(relation("contains", "Order", "Product")),
          List.of(
              identity("Order", "orders", List.of("tenant", "order_no"), null),
              identity("Product", "products", List.of("sku"), null),
              contributing(
                  "Order",
                  "order_lines",
                  List.of("tenant", "order_no"),
                  joined("contains", "sku", "products", "sku"))),
          both("Order", "Product", "contains", LINKS_TO_PRODUCT, 4, LINKS_TO_ORDER, 3));

  /**
   * 6. A link table whose class holds a row filter. Order 2 is a store order that the filter
   * excludes, and its line links product A-1. Order 3 holds Z-9 twice and one line with no product.
   *
   * <p>Forward, the pairs are (1,A-1), (1,B-2) and (3,Z-9). Inverse, the pairs are product A-1 with
   * order 1 and product B-2 with order 1, because order 2 is no record of the filtered class.
   */
  public static final Shape FILTERED_LINK_TABLE =
      new Shape(
          "linkFilteredLinkTable",
          List.of(
              table(
                  "orders",
                  List.of(integer("id"), text("channel")),
                  row(1, "web"),
                  row(2, "store"),
                  row(3, "web"),
                  row(4, "web")),
              table(
                  "products",
                  List.of(text("sku"), text("title")),
                  row("A-1", "Anvil"),
                  row("B-2", "Bolt")),
              table(
                  "order_items",
                  List.of(integer("order_id"), text("product_sku")),
                  row(1, "A-1"),
                  row(1, "B-2"),
                  row(2, "A-1"),
                  row(3, null),
                  row(3, "Z-9"),
                  row(3, "Z-9"))),
          List.of("Order", "Product"),
          List.of(relation("contains", "Order", "Product")),
          List.of(
              identity(
                  "Order",
                  "orders",
                  List.of("id"),
                  new FilterSpec("channel", OntologyRowFilterOperator.EQUALS, "web")),
              identity("Product", "products", List.of("sku"), null),
              contributing(
                  "Order",
                  "order_items",
                  List.of("order_id"),
                  joined("contains", "product_sku", "products", "sku"))),
          both("Order", "Product", "contains", LINKS_TO_PRODUCT, 3, LINKS_TO_ORDER, 2));

  /**
   * 7. A relation held by a table that is no link table: it carries a data column and a row filter
   * of its own, over a class that holds a row filter. Detail (1,us) is a web order that the detail
   * filter excludes, order 2 is a store order, order 9 has no order row, and order 3 names no
   * customer once and customer 30, which no row holds, once.
   *
   * <p>Forward, the pairs are (1,10) and (3,30). Inverse, they are customer 10 with order 1, since
   * order 2 is a store order, order 9 is no order, and customer 30 is no start record.
   */
  public static final Shape FILTERED_CONTRIBUTING =
      new Shape(
          "linkFilteredContributing",
          List.of(
              table(
                  "orders",
                  List.of(integer("id"), text("channel")),
                  row(1, "web"),
                  row(2, "store"),
                  row(3, "web")),
              table("customers", List.of(integer("id")), row(10), row(20)),
              table(
                  "order_details",
                  List.of(
                      integer("order_id"), text("region"), text("note"), integer("customer_id")),
                  row(1, "eu", "a", 10),
                  row(1, "us", "b", 20),
                  row(2, "eu", "c", 10),
                  row(3, "eu", "d", null),
                  row(9, "eu", "e", 20),
                  row(3, "eu", "f", 30))),
          List.of("Order", "Customer"),
          List.of(relation("placedBy", "Order", "Customer"), data("note", false, "Order")),
          List.of(
              identity(
                  "Order",
                  "orders",
                  List.of("id"),
                  new FilterSpec("channel", OntologyRowFilterOperator.EQUALS, "web")),
              identity("Customer", "customers", List.of("id"), null),
              new BindingSpec(
                  "Order",
                  "order_details",
                  OntologyBindingRole.CONTRIBUTING,
                  List.of("order_id"),
                  new FilterSpec("region", OntologyRowFilterOperator.EQUALS, "eu"),
                  List.of(
                      bound("note", "note"),
                      joined("placedBy", "customer_id", "customers", "id")))),
          both("Order", "Customer", "placedBy", LINKS_TO_CUSTOMER, 2, LINKS_TO_ORDER, 1));

  public static List<Shape> all() {
    return List.of(
        COLUMN,
        FILTERED_START,
        COMPOSITE_KEY,
        LINK_TABLE,
        COMPOSITE_LINK_TABLE,
        FILTERED_LINK_TABLE,
        FILTERED_CONTRIBUTING);
  }

  /** The link count of a relation from the class that binds it, and from the class it reaches. */
  private static List<Ask> both(
      final String subject,
      final String object,
      final String relation,
      final List<String> forwardColumns,
      final int forward,
      final List<String> inverseColumns,
      final int inverse) {
    return List.of(
        links(
            "links-forward",
            subject,
            relation,
            OntologyStatementDirection.FORWARD,
            forwardColumns,
            forward),
        links(
            "links-inverse",
            object,
            relation,
            OntologyStatementDirection.INVERSE,
            inverseColumns,
            inverse));
  }

  private static Ask links(
      final String name,
      final String type,
      final String relation,
      final OntologyStatementDirection direction,
      final List<String> columns,
      final int count) {
    return new Ask(
        name,
        OntologyStatementKind.AGGREGATE,
        type,
        null,
        null,
        relation,
        direction,
        columns,
        List.of(List.of(String.valueOf(count))),
        OntologyStatementMeasure.LINK_COUNT);
  }

  private static ColumnBindingSpec twoColumnJoin(
      final String property,
      final String target,
      final List<String> child,
      final List<String> parent) {
    return new ColumnBindingSpec(
        property,
        child.getFirst(),
        new JoinSpec(target, OntologyJoinStatus.CONFIRMED, child, parent));
  }
}
