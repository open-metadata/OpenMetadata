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

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.OntologyStatementColumn;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementMeasure;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilterOperator;

/**
 * Seven small mappings, one for each shape that the table bindings of a class take. Each names its
 * tables with their rows, its classes, its properties, its bindings, and the statements to ask of
 * it with the rows each one returns when the tables hold exactly those rows.
 *
 * <p>The shapes are data only. A unit test turns one into the model the generator reads, and an
 * integration test creates it through the API over real tables.
 */
public final class OntologyMappingShapes {
  /** The schema that every golden statement names, which holds the tables of every shape. */
  public static final String GOLDEN_SCHEMA = "shop";

  /** The directory under the test resources that holds the golden statements. */
  public static final String GOLDEN_STATEMENTS = "ontology/statements";

  private OntologyMappingShapes() {}

  /**
   * A column plan as text, one line for each result column: its index, its kind, the class it
   * describes, then its key part or its property. Each term is named by the fragment of its IRI.
   */
  public static List<String> columnPlan(final List<OntologyStatementColumn> columns) {
    return columns.stream()
        .map(
            column ->
                String.join(
                    " ",
                    Stream.of(
                            column.getIndex().toString(),
                            column.getKind().value(),
                            column.getClassIri().getFragment(),
                            column.getKeyPart() == null ? null : "part " + column.getKeyPart(),
                            column.getPropertyIri() == null
                                ? null
                                : column.getPropertyIri().getFragment())
                        .filter(Objects::nonNull)
                        .toList()))
        .toList();
  }

  public record ColumnSpec(String name, ColumnDataType type) {}

  /** A table with the rows it holds, each row in column order. A null is a SQL null. */
  public record TableSpec(String name, List<ColumnSpec> columns, List<List<Object>> rows) {}

  /**
   * @param domain the class that the property describes
   * @param range for a relation, the class it reaches, and null for a data property
   */
  public record PropertySpec(String name, boolean displayName, String domain, String range) {
    public OntologyPropertyKind kind() {
      return range == null ? OntologyPropertyKind.DATA : OntologyPropertyKind.OBJECT;
    }
  }

  /**
   * @param child the join columns of the table that holds the relation, in pair order
   * @param parent the columns of the target table that they equal
   */
  public record JoinSpec(
      String target, OntologyJoinStatus status, List<String> child, List<String> parent) {}

  /** @param join the join of a relation column, and null for a data column */
  public record ColumnBindingSpec(String property, String column, JoinSpec join) {}

  public record FilterSpec(String column, OntologyRowFilterOperator operator, Object value) {}

  /** @param filter the row filter, or null */
  public record BindingSpec(
      String type,
      String table,
      OntologyBindingRole role,
      List<String> key,
      FilterSpec filter,
      List<ColumnBindingSpec> columns) {}

  /**
   * One statement to ask of a shape.
   *
   * @param name what the statement is called in a file name
   * @param type the class the request is made on
   * @param matchText for find, the text to match, or null
   * @param key for open and expand, the key of the record
   * @param after for expand, the key of the last related record already held, or null
   * @param relation for expand and a relation aggregate, the relation to follow
   * @param columns what each result column holds, one line for each as {@link #columnPlan} writes
   *     it
   * @param rows the rows the statement can return, each value as text. It returns all of them, or
   *     as many as its row limit when there are more. The rows of a relation aggregate and of an
   *     expand come in a fixed order, the expand rows in the key order of the related class
   * @param measure for an aggregate over a relation, what it counts, or null for the default
   */
  public record Ask(
      String name,
      OntologyStatementKind kind,
      String type,
      String matchText,
      List<Object> key,
      String relation,
      OntologyStatementDirection direction,
      List<String> columns,
      List<List<String>> rows,
      OntologyStatementMeasure measure,
      List<Object> after) {
    /** An ask that names no measure and no key to start after. */
    public Ask(
        final String name,
        final OntologyStatementKind kind,
        final String type,
        final String matchText,
        final List<Object> key,
        final String relation,
        final OntologyStatementDirection direction,
        final List<String> columns,
        final List<List<String>> rows) {
      this(name, kind, type, matchText, key, relation, direction, columns, rows, null, null);
    }

    /** An ask that names no key to start after. */
    public Ask(
        final String name,
        final OntologyStatementKind kind,
        final String type,
        final String matchText,
        final List<Object> key,
        final String relation,
        final OntologyStatementDirection direction,
        final List<String> columns,
        final List<List<String>> rows,
        final OntologyStatementMeasure measure) {
      this(name, kind, type, matchText, key, relation, direction, columns, rows, measure, null);
    }

    /** The same ask with another measure. */
    public Ask withMeasure(final OntologyStatementMeasure counted) {
      return new Ask(
          name, kind, type, matchText, key, relation, direction, columns, rows, counted, after);
    }

    /** The same ask about another record. */
    public Ask withKey(final List<Object> record) {
      return new Ask(
          name, kind, type, matchText, record, relation, direction, columns, rows, measure, after);
    }

    /** The same ask that starts after another key. */
    public Ask withAfter(final List<Object> last) {
      return new Ask(
          name, kind, type, matchText, key, relation, direction, columns, rows, measure, last);
    }
  }

  public record Shape(
      String name,
      List<TableSpec> tables,
      List<String> classes,
      List<PropertySpec> properties,
      List<BindingSpec> bindings,
      List<Ask> asks) {
    public URI iri(final String term) {
      return URI.create("https://example.org/" + name + "#" + term);
    }

    public TableSpec table(final String tableName) {
      return tables.stream()
          .filter(table -> table.name().equals(tableName))
          .findFirst()
          .orElseThrow();
    }

    public PropertySpec property(final String propertyName) {
      return properties.stream()
          .filter(property -> property.name().equals(propertyName))
          .findFirst()
          .orElseThrow();
    }

    /** The binding of {@code tableName} to the class {@code type}. */
    public BindingSpec binding(final String type, final String tableName) {
      return bindings.stream()
          .filter(binding -> binding.type().equals(type) && binding.table().equals(tableName))
          .findFirst()
          .orElseThrow();
    }

    public Ask ask(final String askName) {
      return asks.stream().filter(ask -> ask.name().equals(askName)).findFirst().orElseThrow();
    }

    /**
     * The test resource that holds one statement of this shape as one engine family writes it.
     *
     * @param family the engine family in lowercase, such as {@code postgres}
     */
    public String golden(final String family, final Ask ask) {
      return String.format("%s/%s/%s-%s.sql", GOLDEN_STATEMENTS, family, name, ask.name());
    }
  }

  private static final List<String> CUSTOMER_WITH_EMAIL =
      columns(
          "key Customer part 0",
          "displayName Customer customerName",
          "property Customer customerEmail");

  /**
   * 1. An identity table with a one-column key and no row filter. It binds the display name after
   * another column, and a statement still lists the display name first.
   */
  public static final Shape UNFILTERED_IDENTITY =
      new Shape(
          "unfilteredIdentity",
          List.of(
              table(
                  "customers",
                  List.of(integer("id"), text("name"), text("email")),
                  row(1, "Ada Lovelace", "ada@example.org"),
                  row(2, "Grace Hopper", "grace@example.org"),
                  row(3, "alan turing", null),
                  row(null, "No Key", "nokey@example.org"))),
          List.of("Customer"),
          List.of(data("customerName", true, "Customer"), data("customerEmail", false, "Customer")),
          List.of(
              identity(
                  "Customer",
                  "customers",
                  List.of("id"),
                  null,
                  bound("customerEmail", "email"),
                  bound("customerName", "name"))),
          List.of(
              find(
                  "find",
                  "Customer",
                  null,
                  CUSTOMER_WITH_EMAIL,
                  texts("1", "Ada Lovelace", "ada@example.org"),
                  texts("2", "Grace Hopper", "grace@example.org"),
                  texts("3", "alan turing", null)),
              find(
                  "find-match",
                  "Customer",
                  "hopper",
                  CUSTOMER_WITH_EMAIL,
                  texts("2", "Grace Hopper", "grace@example.org")),
              open(
                  "open",
                  "Customer",
                  List.of(2),
                  CUSTOMER_WITH_EMAIL,
                  texts("2", "Grace Hopper", "grace@example.org")),
              count("count", "Customer", 3)));

  private static final List<String> PERSON =
      columns("key Person part 0", "displayName Person personName");

  /** 2. Two classes that bind one table as their identity table, each with its own row filter. */
  public static final Shape FILTERED_IDENTITY =
      new Shape(
          "filteredIdentity",
          List.of(
              table(
                  "parties",
                  List.of(integer("id"), text("kind"), text("name")),
                  row(1, "person", "Ada Lovelace"),
                  row(2, "organization", "Acme"),
                  row(3, "person", "Grace Hopper"),
                  row(4, "organization", "Globex"),
                  row(5, "vendor", "Initech"))),
          List.of("Person", "Organization"),
          List.of(
              data("personName", true, "Person"), data("organizationName", true, "Organization")),
          List.of(
              identity(
                  "Person",
                  "parties",
                  List.of("id"),
                  new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "person"),
                  bound("personName", "name")),
              identity(
                  "Organization",
                  "parties",
                  List.of("id"),
                  new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "organization"),
                  bound("organizationName", "name"))),
          List.of(
              find(
                  "person-find",
                  "Person",
                  null,
                  PERSON,
                  texts("1", "Ada Lovelace"),
                  texts("3", "Grace Hopper")),
              find("person-find-match", "Person", "ada", PERSON, texts("1", "Ada Lovelace")),
              open("person-open", "Person", List.of(3), PERSON, texts("3", "Grace Hopper")),
              count("person-count", "Person", 2),
              find(
                  "organization-find",
                  "Organization",
                  null,
                  columns("key Organization part 0", "displayName Organization organizationName"),
                  texts("2", "Acme"),
                  texts("4", "Globex")),
              count("organization-count", "Organization", 2)));

  private static final List<String> ACCOUNT =
      columns("key Account part 0", "key Account part 1", "displayName Account accountName");

  /** 3. A two-column key, with a contributing table whose key pairs with it by position. */
  public static final Shape COMPOSITE_KEY =
      new Shape(
          "compositeKey",
          List.of(
              table(
                  "crm_customers",
                  List.of(text("tenant_id"), integer("customer_id"), text("name")),
                  row("eu", 42, "Northwind"),
                  row("us", 42, "Contoso"),
                  row("eu", 7, "Fabrikam"),
                  row("eu", null, "Half Key")),
              table(
                  "crm_customer_profile",
                  List.of(text("tenant"), integer("customer"), text("tier")),
                  row("eu", 42, "gold"),
                  row("us", 42, "silver"))),
          List.of("Account"),
          List.of(data("accountName", true, "Account"), data("accountTier", false, "Account")),
          List.of(
              identity(
                  "Account",
                  "crm_customers",
                  List.of("tenant_id", "customer_id"),
                  null,
                  bound("accountName", "name")),
              contributing(
                  "Account",
                  "crm_customer_profile",
                  List.of("tenant", "customer"),
                  bound("accountTier", "tier"))),
          List.of(
              find(
                  "find",
                  "Account",
                  null,
                  ACCOUNT,
                  texts("eu", "42", "Northwind"),
                  texts("us", "42", "Contoso"),
                  texts("eu", "7", "Fabrikam")),
              find("find-match", "Account", "north", ACCOUNT, texts("eu", "42", "Northwind")),
              open(
                  "open",
                  "Account",
                  List.of("eu", 42),
                  columns(
                      "key Account part 0",
                      "key Account part 1",
                      "displayName Account accountName",
                      "property Account accountTier"),
                  texts("eu", "42", "Northwind", "gold")),
              count("count", "Account", 3)));

  private static final List<String> CUSTOMER =
      columns("key Customer part 0", "displayName Customer customerName");

  /** 4. A contributing table that holds several rows for one key. */
  public static final Shape REPEATED_CONTRIBUTION =
      new Shape(
          "repeatedContribution",
          List.of(
              table(
                  "customers",
                  List.of(integer("id"), text("name")),
                  row(1, "Ada Lovelace"),
                  row(2, "Grace Hopper")),
              table(
                  "customer_addresses",
                  List.of(integer("customer_id"), text("city"), text("country")),
                  row(1, "London", "UK"),
                  row(1, "Paris", "FR"),
                  row(1, "Turin", "IT"),
                  row(2, "New York", "US"))),
          List.of("Customer"),
          List.of(
              data("customerName", true, "Customer"),
              data("addressCity", false, "Customer"),
              data("addressCountry", false, "Customer")),
          List.of(
              identity("Customer", "customers", List.of("id"), null, bound("customerName", "name")),
              contributing(
                  "Customer",
                  "customer_addresses",
                  List.of("customer_id"),
                  bound("addressCity", "city"),
                  bound("addressCountry", "country"))),
          List.of(
              find(
                  "find",
                  "Customer",
                  null,
                  CUSTOMER,
                  texts("1", "Ada Lovelace"),
                  texts("2", "Grace Hopper")),
              find("find-match", "Customer", "grace", CUSTOMER, texts("2", "Grace Hopper")),
              open(
                  "open",
                  "Customer",
                  List.of(1),
                  columns(
                      "key Customer part 0",
                      "displayName Customer customerName",
                      "property Customer addressCity",
                      "property Customer addressCountry"),
                  texts("1", "Ada Lovelace", "London", "UK"),
                  texts("1", "Ada Lovelace", "Paris", "FR"),
                  texts("1", "Ada Lovelace", "Turin", "IT")),
              count("count", "Customer", 2)));

  /** The orders of the first customer of {@link #COLUMN_RELATION}: more than one page holds. */
  public static final int ORDERS_OF_FIRST_CUSTOMER = 30;

  private static final List<String> ORDER_WITH_TOTAL =
      columns("key Order part 0", "property Order orderTotal");
  private static final List<String> CUSTOMER_THEN_ORDER =
      columns("key Customer part 0", "key Order part 0");

  /** 5. A relation held in one column of the table of the class that binds it. */
  public static final Shape COLUMN_RELATION =
      new Shape(
          "columnRelation",
          List.of(
              table(
                  "customers",
                  List.of(integer("id"), text("name")),
                  row(1, "Ada Lovelace"),
                  row(2, "Grace Hopper"),
                  row(3, "Alan Turing")),
              new TableSpec(
                  "orders",
                  List.of(integer("id"), integer("customer_id"), decimal("total")),
                  orders())),
          List.of("Order", "Customer"),
          List.of(
              data("customerName", true, "Customer"),
              data("orderTotal", false, "Order"),
              relation("placedBy", "Order", "Customer")),
          List.of(
              identity("Customer", "customers", List.of("id"), null, bound("customerName", "name")),
              identity(
                  "Order",
                  "orders",
                  List.of("id"),
                  null,
                  bound("orderTotal", "total"),
                  joined("placedBy", "customer_id", "customers", "id"))),
          List.of(
              new Ask(
                  "find",
                  OntologyStatementKind.FIND,
                  "Order",
                  null,
                  null,
                  null,
                  null,
                  ORDER_WITH_TOTAL,
                  orderRows()),
              open("open", "Order", List.of(31), ORDER_WITH_TOTAL, texts("31", "25.50")),
              count("count", "Order", 33),
              expand(
                  "expand-forward",
                  "Order",
                  List.of(31),
                  "placedBy",
                  OntologyStatementDirection.FORWARD,
                  columns(
                      "key Order part 0",
                      "key Customer part 0",
                      "displayName Customer customerName"),
                  texts("31", "2", "Grace Hopper")),
              expand(
                      "expand-forward-after",
                      "Order",
                      List.of(31),
                      "placedBy",
                      OntologyStatementDirection.FORWARD,
                      columns(
                          "key Order part 0",
                          "key Customer part 0",
                          "displayName Customer customerName"),
                      texts("31", "2", "Grace Hopper"))
                  .withAfter(List.of(1)),
              expand(
                  "expand-inverse",
                  "Customer",
                  List.of(2),
                  "placedBy",
                  OntologyStatementDirection.INVERSE,
                  CUSTOMER_THEN_ORDER,
                  texts("2", "31"),
                  texts("2", "32")),
              new Ask(
                  "expand-inverse-page",
                  OntologyStatementKind.EXPAND,
                  "Customer",
                  null,
                  List.of(1),
                  "placedBy",
                  OntologyStatementDirection.INVERSE,
                  CUSTOMER_THEN_ORDER,
                  IntStream.rangeClosed(1, ORDERS_OF_FIRST_CUSTOMER)
                      .mapToObj(order -> texts("1", String.valueOf(order)))
                      .toList()),
              new Ask(
                  "expand-inverse-after",
                  OntologyStatementKind.EXPAND,
                  "Customer",
                  null,
                  List.of(1),
                  "placedBy",
                  OntologyStatementDirection.INVERSE,
                  CUSTOMER_THEN_ORDER,
                  IntStream.rangeClosed(26, ORDERS_OF_FIRST_CUSTOMER)
                      .mapToObj(order -> texts("1", String.valueOf(order)))
                      .toList(),
                  null,
                  List.of(25)),
              top(
                  "aggregate-forward",
                  "Order",
                  "placedBy",
                  OntologyStatementDirection.FORWARD,
                  columns("key Order part 0", "count Customer"),
                  IntStream.rangeClosed(1, 8)
                      .mapToObj(order -> texts(String.valueOf(order), "1"))
                      .toList()),
              top(
                  "aggregate-inverse",
                  "Customer",
                  "placedBy",
                  OntologyStatementDirection.INVERSE,
                  columns(
                      "key Customer part 0", "displayName Customer customerName", "count Order"),
                  List.of(texts("1", "Ada Lovelace", "30"), texts("2", "Grace Hopper", "2")))));

  /** 6. A relation held in a link table between two classes. */
  public static final Shape LINK_TABLE =
      new Shape(
          "linkTable",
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
                  row(1, "B-2", 1),
                  row(1, "C-3", 5),
                  row(2, "A-1", 1),
                  row(null, "B-2", 1),
                  row(2, null, 3))),
          List.of("Order", "Product"),
          List.of(
              data("orderChannel", false, "Order"),
              data("productTitle", true, "Product"),
              data("itemQuantity", false, "Order"),
              relation("contains", "Order", "Product")),
          List.of(
              identity("Order", "orders", List.of("id"), null, bound("orderChannel", "channel")),
              identity("Product", "products", List.of("sku"), null, bound("productTitle", "title")),
              contributing(
                  "Order",
                  "order_items",
                  List.of("order_id"),
                  bound("itemQuantity", "quantity"),
                  joined("contains", "product_sku", "products", "sku"))),
          List.of(
              find(
                  "find",
                  "Order",
                  null,
                  columns("key Order part 0", "property Order orderChannel"),
                  texts("1", "web"),
                  texts("2", "store"),
                  texts("3", "web")),
              open(
                  "open",
                  "Order",
                  List.of(1),
                  columns(
                      "key Order part 0",
                      "property Order orderChannel",
                      "property Order itemQuantity"),
                  texts("1", "web", "2"),
                  texts("1", "web", "1"),
                  texts("1", "web", "5")),
              count("count", "Product", 4),
              expand(
                  "expand-forward",
                  "Order",
                  List.of(1),
                  "contains",
                  OntologyStatementDirection.FORWARD,
                  columns(
                      "key Order part 0", "key Product part 0", "displayName Product productTitle"),
                  texts("1", "A-1", "Anvil"),
                  texts("1", "B-2", "Bolt"),
                  texts("1", "C-3", "Crate")),
              expand(
                      "expand-forward-after",
                      "Order",
                      List.of(1),
                      "contains",
                      OntologyStatementDirection.FORWARD,
                      columns(
                          "key Order part 0",
                          "key Product part 0",
                          "displayName Product productTitle"),
                      texts("1", "B-2", "Bolt"),
                      texts("1", "C-3", "Crate"))
                  .withAfter(List.of("A-1")),
              expand(
                  "expand-inverse",
                  "Product",
                  List.of("A-1"),
                  "contains",
                  OntologyStatementDirection.INVERSE,
                  columns("key Product part 0", "key Order part 0"),
                  texts("A-1", "1"),
                  texts("A-1", "2")),
              expand(
                      "expand-inverse-after",
                      "Product",
                      List.of("A-1"),
                      "contains",
                      OntologyStatementDirection.INVERSE,
                      columns("key Product part 0", "key Order part 0"),
                      texts("A-1", "2"))
                  .withAfter(List.of(1)),
              top(
                  "aggregate-forward",
                  "Order",
                  "contains",
                  OntologyStatementDirection.FORWARD,
                  columns("key Order part 0", "count Product"),
                  List.of(texts("1", "3"), texts("2", "1"))),
              top(
                  "aggregate-inverse",
                  "Product",
                  "contains",
                  OntologyStatementDirection.INVERSE,
                  columns("key Product part 0", "displayName Product productTitle", "count Order"),
                  List.of(
                      texts("A-1", "Anvil", "2"),
                      texts("B-2", "Bolt", "1"),
                      texts("C-3", "Crate", "1")))));

  /** The entries of account 1: sixty, so that three pages of 25 hold them. */
  public static final int ENTRIES_OF_FIRST_ACCOUNT = 60;

  private static final List<String> ACCOUNT_THEN_ENTRY =
      columns("key Account part 0", "key Entry part 0", "key Entry part 1");

  /**
   * 7. A relation whose related class has a two-column key, text then number. Account 1 holds 40
   * entries of ledger {@code a} and 20 of ledger {@code b}, so the first part of the key repeats
   * across the end of each page of 25. Account 2 holds entries of a ledger written in mixed case.
   * Two rows have a null part in their key and are no records.
   */
  public static final Shape PAGED_COMPOSITE_RELATED_KEY =
      new Shape(
          "pagedCompositeRelatedKey",
          List.of(
              table(
                  "accounts",
                  List.of(integer("id"), text("name")),
                  row(1, "Main Ledger"),
                  row(2, "Mixed Ledger")),
              new TableSpec(
                  "entries",
                  List.of(text("ledger"), integer("seq"), integer("account_id")),
                  entries())),
          List.of("Entry", "Account"),
          List.of(data("accountName", true, "Account"), relation("postedTo", "Entry", "Account")),
          List.of(
              identity("Account", "accounts", List.of("id"), null, bound("accountName", "name")),
              identity(
                  "Entry",
                  "entries",
                  List.of("ledger", "seq"),
                  null,
                  joined("postedTo", "account_id", "accounts", "id"))),
          List.of(
              expandRows(
                  "expand-inverse",
                  "Account",
                  List.of(1),
                  "postedTo",
                  OntologyStatementDirection.INVERSE,
                  ACCOUNT_THEN_ENTRY,
                  firstAccountEntries()),
              expandRows(
                      "expand-inverse-after",
                      "Account",
                      List.of(1),
                      "postedTo",
                      OntologyStatementDirection.INVERSE,
                      ACCOUNT_THEN_ENTRY,
                      firstAccountEntries().subList(25, 60))
                  .withAfter(List.of("a", 25)),
              expand(
                  "expand-forward",
                  "Entry",
                  List.of("b", 7),
                  "postedTo",
                  OntologyStatementDirection.FORWARD,
                  columns(
                      "key Entry part 0",
                      "key Entry part 1",
                      "key Account part 0",
                      "displayName Account accountName"),
                  texts("b", "7", "1", "Main Ledger")),
              expand(
                      "expand-forward-after",
                      "Entry",
                      List.of("b", 7),
                      "postedTo",
                      OntologyStatementDirection.FORWARD,
                      columns(
                          "key Entry part 0",
                          "key Entry part 1",
                          "key Account part 0",
                          "displayName Account accountName"),
                      texts("b", "7", "1", "Main Ledger"))
                  .withAfter(List.of(0))));

  /**
   * The items of two owners, over a related key of three columns. Not in {@link #all()}, so it has
   * no goldens. Owner 1 holds eight records and three rows with a null part of the key, and owner 2
   * holds three records whose keys satisfy the later disjuncts of an {@code after} that owner 1
   * starts from.
   */
  public static final Shape TRIPLE_KEY_ITEMS =
      heldItems(
          "tripleKeyItems",
          List.of(text("k1"), integer("k2"), decimal("k3")),
          tripleKeyRows(),
          List.of(
              expandRows(
                  "expand-inverse",
                  "Owner",
                  List.of(1),
                  "heldBy",
                  OntologyStatementDirection.INVERSE,
                  columns(
                      "key Owner part 0", "key Item part 0", "key Item part 1", "key Item part 2"),
                  List.of(
                      texts("1", "l", "5", "6.00"),
                      texts("1", "l", "9", "9.00"),
                      texts("1", "m", "4", "9.00"),
                      texts("1", "m", "5", "4.00"),
                      texts("1", "m", "5", "5.00"),
                      texts("1", "m", "5", "6.00"),
                      texts("1", "m", "6", "0.00"),
                      texts("1", "n", "0", "0.00")))));

  /**
   * The items of one owner whose key is a JSON column, a type that takes no value. Not in {@link
   * #all()}. The one record the table holds is no record on an engine that cannot compare JSON.
   */
  public static final Shape JSON_KEY_ITEMS =
      heldItems(
          "jsonKeyItems",
          List.of(new ColumnSpec("id", ColumnDataType.JSON)),
          List.of(row("{\"a\": 1}", 1), row("{\"a\": 2}", 1)),
          List.of(
              expandRows(
                  "expand-inverse",
                  "Owner",
                  List.of(1),
                  "heldBy",
                  OntologyStatementDirection.INVERSE,
                  columns("key Owner part 0", "key Item part 0"),
                  List.of())));

  /**
   * An item names its owner. The items table holds the key columns, in order, and then the owner
   * column, and the identity of an item is its key.
   *
   * @param rows the rows of the items table, each in column order
   */
  public static Shape heldItems(
      final String name,
      final List<ColumnSpec> key,
      final List<List<Object>> rows,
      final List<Ask> asks) {
    final List<ColumnSpec> columns = new ArrayList<>(key);
    columns.add(integer("owner_id"));
    return new Shape(
        name,
        List.of(
            new TableSpec(
                "owners",
                List.of(integer("id"), text("name")),
                List.of(row(1, "One"), row(2, "Two"))),
            new TableSpec("items", columns, rows)),
        List.of("Owner", "Item"),
        List.of(relation("heldBy", "Item", "Owner")),
        List.of(
            identity("Owner", "owners", List.of("id"), null),
            identity(
                "Item",
                "items",
                key.stream().map(ColumnSpec::name).toList(),
                null,
                joined("heldBy", "owner_id", "owners", "id"))),
        asks);
  }

  /** The rows of the items table of {@link #TRIPLE_KEY_ITEMS}, in an order that is not key order. */
  private static List<List<Object>> tripleKeyRows() {
    return List.of(
        row("m", 5, new BigDecimal("5"), 1),
        row("m", 5, new BigDecimal("7"), 2),
        row("n", 0, new BigDecimal("0"), 1),
        row("l", 5, new BigDecimal("6"), 1),
        row("m", null, new BigDecimal("1"), 1),
        row("m", 5, new BigDecimal("6"), 1),
        row("o", 0, new BigDecimal("0"), 2),
        row("m", 4, new BigDecimal("9"), 1),
        row(null, 1, new BigDecimal("1"), 1),
        row("m", 6, new BigDecimal("0"), 1),
        row("m", 5, new BigDecimal("4"), 1),
        row("l", 9, new BigDecimal("9"), 1),
        row("m", 7, new BigDecimal("0"), 2),
        row("m", 1, null, 1));
  }

  public static List<Shape> all() {
    return List.of(
        UNFILTERED_IDENTITY,
        FILTERED_IDENTITY,
        COMPOSITE_KEY,
        REPEATED_CONTRIBUTION,
        COLUMN_RELATION,
        LINK_TABLE,
        PAGED_COMPOSITE_RELATED_KEY);
  }

  /** The 60 entries of account 1 in key order, each with the key of its account. */
  private static List<List<String>> firstAccountEntries() {
    final List<List<String>> rows = new ArrayList<>();
    IntStream.rangeClosed(1, 40).forEach(seq -> rows.add(texts("1", "a", String.valueOf(seq))));
    IntStream.rangeClosed(1, 20).forEach(seq -> rows.add(texts("1", "b", String.valueOf(seq))));
    return List.copyOf(rows);
  }

  /**
   * The rows of the entries table, in an order that is not the key order: the 60 entries of
   * account 1, six entries of account 2, and two rows with a null part in their key.
   */
  private static List<List<Object>> entries() {
    final List<List<Object>> ordered = new ArrayList<>();
    IntStream.rangeClosed(1, 40).forEach(seq -> ordered.add(row("a", seq, 1)));
    IntStream.rangeClosed(1, 20).forEach(seq -> ordered.add(row("b", seq, 1)));
    final List<List<Object>> rows = new ArrayList<>();
    for (int index = 0; index < ordered.size(); index++) {
      rows.add(ordered.get(index * 7 % ordered.size()));
    }
    rows.add(row("x", 1, 2));
    rows.add(row("Y", 2, 2));
    rows.add(row("z", 1, 2));
    rows.add(row("Y", 1, 2));
    rows.add(row("x", 2, 2));
    rows.add(row("z", 2, 2));
    rows.add(row("c", null, 1));
    rows.add(row(null, 3, 1));
    return List.copyOf(rows);
  }

  /** The 33 orders that are records, each with its total: more than one page of find. */
  private static List<List<String>> orderRows() {
    return orders().stream()
        .filter(order -> order.getFirst() != null)
        .map(order -> texts(order.getFirst().toString(), order.getLast().toString()))
        .toList();
  }

  /**
   * Thirty orders of customer 1, two of customer 2, one that names no customer, and one row with
   * no id, which is no record.
   */
  private static List<List<Object>> orders() {
    final List<List<Object>> rows = new ArrayList<>();
    for (int order = 1; order <= ORDERS_OF_FIRST_CUSTOMER; order++) {
      rows.add(row(order, 1, new BigDecimal("10.00")));
    }
    rows.add(row(31, 2, new BigDecimal("25.50")));
    rows.add(row(32, 2, new BigDecimal("12.25")));
    rows.add(row(33, null, new BigDecimal("99.00")));
    rows.add(row(null, 1, new BigDecimal("5.00")));
    return List.copyOf(rows);
  }

  static ColumnSpec integer(final String name) {
    return new ColumnSpec(name, ColumnDataType.INT);
  }

  static ColumnSpec text(final String name) {
    return new ColumnSpec(name, ColumnDataType.VARCHAR);
  }

  static ColumnSpec decimal(final String name) {
    return new ColumnSpec(name, ColumnDataType.DECIMAL);
  }

  @SafeVarargs
  static TableSpec table(
      final String name, final List<ColumnSpec> columns, final List<Object>... rows) {
    return new TableSpec(name, columns, List.of(rows));
  }

  /** A row that may hold nulls, which {@code List.of} refuses. */
  static List<Object> row(final Object... values) {
    return Arrays.asList(values);
  }

  static List<String> texts(final String... values) {
    return Arrays.asList(values);
  }

  static PropertySpec data(final String name, final boolean displayName, final String domain) {
    return new PropertySpec(name, displayName, domain, null);
  }

  static PropertySpec relation(final String name, final String domain, final String range) {
    return new PropertySpec(name, false, domain, range);
  }

  static ColumnBindingSpec bound(final String property, final String column) {
    return new ColumnBindingSpec(property, column, null);
  }

  static ColumnBindingSpec joined(
      final String property, final String column, final String target, final String parent) {
    return new ColumnBindingSpec(
        property,
        column,
        new JoinSpec(target, OntologyJoinStatus.CONFIRMED, List.of(column), List.of(parent)));
  }

  static BindingSpec identity(
      final String type,
      final String table,
      final List<String> key,
      final FilterSpec filter,
      final ColumnBindingSpec... columns) {
    return new BindingSpec(
        type, table, OntologyBindingRole.IDENTITY, key, filter, List.of(columns));
  }

  static BindingSpec contributing(
      final String type,
      final String table,
      final List<String> key,
      final ColumnBindingSpec... columns) {
    return new BindingSpec(
        type, table, OntologyBindingRole.CONTRIBUTING, key, null, List.of(columns));
  }

  /** The lines of a column plan, each with its index in front. */
  static List<String> columns(final String... held) {
    return IntStream.range(0, held.length).mapToObj(index -> index + " " + held[index]).toList();
  }

  @SafeVarargs
  private static Ask find(
      final String name,
      final String type,
      final String matchText,
      final List<String> columns,
      final List<String>... rows) {
    return new Ask(
        name,
        OntologyStatementKind.FIND,
        type,
        matchText,
        null,
        null,
        null,
        columns,
        List.of(rows));
  }

  @SafeVarargs
  private static Ask open(
      final String name,
      final String type,
      final List<Object> key,
      final List<String> columns,
      final List<String>... rows) {
    return new Ask(
        name, OntologyStatementKind.OPEN, type, null, key, null, null, columns, List.of(rows));
  }

  /** The count of a class: one row with one column, the number of its records. */
  private static Ask count(final String name, final String type, final int records) {
    return new Ask(
        name,
        OntologyStatementKind.AGGREGATE,
        type,
        null,
        null,
        null,
        null,
        columns("count " + type),
        List.of(List.of(String.valueOf(records))));
  }

  @SafeVarargs
  private static Ask expand(
      final String name,
      final String type,
      final List<Object> key,
      final String relation,
      final OntologyStatementDirection direction,
      final List<String> columns,
      final List<String>... rows) {
    return new Ask(
        name,
        OntologyStatementKind.EXPAND,
        type,
        null,
        key,
        relation,
        direction,
        columns,
        List.of(rows));
  }

  private static Ask expandRows(
      final String name,
      final String type,
      final List<Object> key,
      final String relation,
      final OntologyStatementDirection direction,
      final List<String> columns,
      final List<List<String>> rows) {
    return new Ask(
        name, OntologyStatementKind.EXPAND, type, null, key, relation, direction, columns, rows);
  }

  private static Ask top(
      final String name,
      final String type,
      final String relation,
      final OntologyStatementDirection direction,
      final List<String> columns,
      final List<List<String>> rows) {
    return new Ask(
        name,
        OntologyStatementKind.AGGREGATE,
        type,
        null,
        null,
        relation,
        direction,
        columns,
        rows);
  }
}
