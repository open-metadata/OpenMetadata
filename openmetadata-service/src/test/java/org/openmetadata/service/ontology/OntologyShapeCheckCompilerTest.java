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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.FILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.REPEATED_CONTRIBUTION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.bound;
import static org.openmetadata.service.ontology.OntologyMappingShapes.contributing;
import static org.openmetadata.service.ontology.OntologyMappingShapes.identity;
import static org.openmetadata.service.ontology.OntologyMappingShapes.integer;
import static org.openmetadata.service.ontology.OntologyMappingShapes.relation;
import static org.openmetadata.service.ontology.OntologyMappingShapes.table;
import static org.openmetadata.service.ontology.OntologyMappingShapes.text;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyCheckProbe.FewerValues;
import org.openmetadata.service.ontology.OntologyCheckProbe.MoreValues;
import org.openmetadata.service.ontology.OntologyCheckProbe.NoRecord;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideList;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideRange;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyPartOutcome.Check;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotEnforceable;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotMapped;
import org.openmetadata.service.ontology.OntologyPartOutcome.TableCheck;
import org.openmetadata.service.ontology.OntologyPartOutcome.Test.Builtin;
import org.openmetadata.service.ontology.OntologyPartOutcome.Test.Generated;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;

/**
 * Every row of the rule that compiles a shape constraint into data quality checks
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered), each with a literal mapping and
 * the literal answer.
 */
class OntologyShapeCheckCompilerTest {
  private static final String POSTGRES = "Postgres";
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
  private static final String EMAIL_LINK =
      "<#E::table::warehouse.sales.shop.customers::columns::email>";

  /** A shipment names its account with two columns, the two-column key of the account table. */
  private static final Shape TWO_COLUMN_RELATION =
      new Shape(
          "twoColumnRelation",
          List.of(
              table("shipments", List.of(integer("id"), text("tenant"), integer("customer"))),
              table(
                  "crm_customers",
                  List.of(text("tenant_id"), integer("customer_id"), text("name")))),
          List.of("Shipment", "Account"),
          List.of(relation("shippedTo", "Shipment", "Account")),
          List.of(
              identity(
                  "Shipment",
                  "shipments",
                  List.of("id"),
                  null,
                  new ColumnBindingSpec(
                      "shippedTo",
                      "tenant",
                      new JoinSpec(
                          "crm_customers",
                          OntologyJoinStatus.CONFIRMED,
                          List.of("tenant", "customer"),
                          List.of("tenant_id", "customer_id")))),
              identity("Account", "crm_customers", List.of("tenant_id", "customer_id"), null)),
          List.of());

  /** A membership is held by a person, and people share a filtered table with other parties. */
  private static final Shape FILTERED_TARGET =
      new Shape(
          "filteredTarget",
          List.of(
              table("parties", List.of(integer("id"), text("kind"), text("name"))),
              table("memberships", List.of(integer("id"), integer("party_id")))),
          List.of("Membership", "Person"),
          List.of(relation("heldBy", "Membership", "Person")),
          List.of(
              identity(
                  "Person",
                  "parties",
                  List.of("id"),
                  new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "person")),
              identity(
                  "Membership",
                  "memberships",
                  List.of("id"),
                  null,
                  OntologyMappingShapes.joined("heldBy", "party_id", "parties", "id"))),
          List.of());

  private static OntologyShapeCheckModel customers() {
    return new OntologyShapeCheckModel(UNFILTERED_IDENTITY, POSTGRES);
  }

  /** The customers table with its key declared, so that its rows are its records. */
  private static OntologyShapeCheckModel simpleCustomers() {
    return customers().primaryKey("customers", "id");
  }

  private static OntologyShapeCheckModel shape(final Shape shape) {
    return new OntologyShapeCheckModel(shape, POSTGRES);
  }

  private static OntologyShapeCheckModel customersWith(final BindingSpec... bindings) {
    return new OntologyShapeCheckModel(UNFILTERED_IDENTITY, POSTGRES, List.of(bindings));
  }

  /** The customer class with its name bound in its identity table and in a contributing table. */
  private static OntologyShapeCheckModel nameInTwoTables() {
    return new OntologyShapeCheckModel(
        REPEATED_CONTRIBUTION,
        POSTGRES,
        List.of(
            identity("Customer", "customers", List.of("id"), null, bound("customerName", "name")),
            contributing(
                "Customer",
                "customer_addresses",
                List.of("customer_id"),
                bound("customerName", "city"))));
  }

  private static OntologyShapeValue literal(final String value) {
    return new OntologyShapeValue().withLiteral(new OntologyLiteral().withValue(value));
  }

  private static List<OntologyShapeValue> literals(final String... values) {
    return List.of(values).stream().map(OntologyShapeCheckCompilerTest::literal).toList();
  }

  private static OntologyLiteral limit(final String value) {
    return new OntologyLiteral().withValue(value);
  }

  private static TestCaseParameterValue parameter(final String name, final String value) {
    return new TestCaseParameterValue().withName(name).withValue(value);
  }

  private static NotEnforceable refused(final OntologyShapeCheckReason reason) {
    return new NotEnforceable(reason);
  }

  private static <T extends OntologyCheckProbe> T probe(
      final Class<T> kind, final TableCheck check) {
    return assertInstanceOf(kind, assertInstanceOf(Generated.class, check.test()).probe());
  }

  private static Column column(
      final OntologyShapeCheckModel model, final String table, final String name) {
    return model.mapping().table(table).getColumns().stream()
        .filter(column -> column.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static List<String> tables(final List<BindingRow> rows) {
    return rows.stream().map(BindingRow::assetFqnHash).toList();
  }

  @Test
  void minCountZeroIsHeldByAnyMapping() {
    final OntologyShapeCheckModel simple = simpleCustomers();
    assertEquals(
        new HeldByMapping(), simple.answer("Customer", simple.on("customerEmail").withMinCount(0)));
    final OntologyShapeCheckModel filtered = shape(FILTERED_IDENTITY);
    assertEquals(
        new HeldByMapping(), filtered.answer("Person", filtered.on("personName").withMinCount(0)));
    final OntologyShapeCheckModel linked = shape(LINK_TABLE);
    assertEquals(
        new HeldByMapping(), linked.answer("Order", linked.on("contains").withMinCount(0)));
  }

  @Test
  void minCountOneOnASubjectKeyColumnIsHeld() {
    final BindingSpec nameIsTheKey =
        identity("Customer", "customers", List.of("id"), null, bound("customerName", "id"));
    final OntologyShapeCheckModel plain = customersWith(nameIsTheKey);
    assertEquals(
        new HeldByMapping(), plain.answer("Customer", plain.on("customerName").withMinCount(1)));
    final OntologyShapeCheckModel simple =
        customersWith(nameIsTheKey).primaryKey("customers", "id");
    assertEquals(
        new HeldByMapping(), simple.answer("Customer", simple.on("customerName").withMinCount(1)));
  }

  @Test
  void minCountOneOnOneColumnOfASimpleTableIsTheNotNullTest() {
    final OntologyShapeCheckModel model = simpleCustomers();
    final TableCheck check = model.check("Customer", model.on("customerEmail").withMinCount(1));
    assertEquals(new Builtin("columnValuesToBeNotNull", EMAIL_LINK, List.of()), check.test());
    assertEquals("customers", check.place().holder().table().getName());
    assertEquals(List.of(List.of("email")), check.columns());
    assertEquals(List.of("customers"), tables(check.read()));
  }

  @Test
  void minCountOneOffASimpleTableCountsRecordsWithNoValue() {
    final OntologyShapeCheckModel undeclared = customers();
    final FewerValues noKey =
        probe(
            FewerValues.class,
            undeclared.check("Customer", undeclared.on("customerEmail").withMinCount(1)));
    assertEquals(1, noKey.count());
    assertEquals(List.of(List.of("email")), noKey.columns());
    assertNull(noKey.reach().holder());
    assertNull(noKey.reach().identity().filter());

    final OntologyShapeCheckModel filtered = shape(FILTERED_IDENTITY).primaryKey("parties", "id");
    final FewerValues people =
        probe(
            FewerValues.class, filtered.check("Person", filtered.on("personName").withMinCount(1)));
    assertEquals(OntologyRowFilterOperator.EQUALS, people.reach().identity().filter().operator());
  }

  @Test
  void minCountOneOnAContributingTableJoinsItToTheRecords() {
    final OntologyShapeCheckModel model = shape(COMPOSITE_KEY);
    final TableCheck check = model.check("Account", model.on("accountTier").withMinCount(1));
    final FewerValues probe = probe(FewerValues.class, check);
    assertEquals("crm_customer_profile", check.place().holder().table().getName());
    assertEquals("crm_customer_profile", probe.reach().holder().table().table().getName());
    assertEquals(
        List.of(
            new JoinPair(List.of("tenant_id"), List.of("tenant")),
            new JoinPair(List.of("customer_id"), List.of("customer"))),
        probe.reach().keyPairs());
    assertEquals(List.of("crm_customers", "crm_customer_profile"), tables(check.read()));
  }

  @Test
  void minCountOneOnARelationOfSeveralColumnsIsGeneratedEvenOnASimpleTable() {
    final OntologyShapeCheckModel model = shape(TWO_COLUMN_RELATION).primaryKey("shipments", "id");
    final FewerValues probe =
        probe(FewerValues.class, model.check("Shipment", model.on("shippedTo").withMinCount(1)));
    assertEquals(1, probe.count());
    assertEquals(List.of(List.of("tenant"), List.of("customer")), probe.columns());
  }

  @Test
  void minCountAboveOneCountsDistinctValuesEvenOnASimpleTable() {
    final OntologyShapeCheckModel simple = simpleCustomers();
    assertEquals(
        2,
        probe(
                FewerValues.class,
                simple.check("Customer", simple.on("customerEmail").withMinCount(2)))
            .count());
    final OntologyShapeCheckModel repeated = shape(REPEATED_CONTRIBUTION);
    assertEquals(
        3,
        probe(
                FewerValues.class,
                repeated.check("Customer", repeated.on("addressCity").withMinCount(3)))
            .count());
  }

  @Test
  void maxCountOfAtLeastOneIsHeldOnASimpleTable() {
    final OntologyShapeCheckModel model = simpleCustomers();
    assertEquals(
        new HeldByMapping(), model.answer("Customer", model.on("customerEmail").withMaxCount(1)));
    assertEquals(
        new HeldByMapping(), model.answer("Customer", model.on("customerEmail").withMaxCount(3)));
  }

  @Test
  void maxCountOfAtLeastOneIsHeldWhereADeclaredKeyLiesInsideTheSubjectKey() {
    final OntologyShapeCheckModel contributing =
        shape(REPEATED_CONTRIBUTION).uniqueKey("customer_addresses", "customer_id");
    assertEquals(
        new HeldByMapping(),
        contributing.answer("Customer", contributing.on("addressCity").withMaxCount(1)));
    final OntologyShapeCheckModel filtered = shape(FILTERED_IDENTITY).primaryKey("parties", "id");
    assertEquals(
        new HeldByMapping(), filtered.answer("Person", filtered.on("personName").withMaxCount(1)));
  }

  @Test
  void maxCountWithoutSuchAKeyCountsDistinctValues() {
    final OntologyShapeCheckModel undeclared = shape(REPEATED_CONTRIBUTION);
    final TableCheck check =
        undeclared.check("Customer", undeclared.on("addressCity").withMaxCount(1));
    final MoreValues probe = probe(MoreValues.class, check);
    assertEquals(1, probe.count());
    assertEquals(List.of(List.of("city")), probe.columns());
    assertEquals("customer_addresses", check.place().holder().table().getName());

    final OntologyShapeCheckModel widerKey =
        shape(REPEATED_CONTRIBUTION).uniqueKey("customer_addresses", "customer_id", "city");
    assertEquals(
        1,
        probe(
                MoreValues.class,
                widerKey.check("Customer", widerKey.on("addressCity").withMaxCount(1)))
            .count());
  }

  @Test
  void maxCountZeroIsGeneratedEvenOnASimpleTable() {
    final OntologyShapeCheckModel model = simpleCustomers();
    assertEquals(
        0,
        probe(MoreValues.class, model.check("Customer", model.on("customerEmail").withMaxCount(0)))
            .count());
  }

  @Test
  void inOnATextColumnThatIsNeverNullOnASimpleTableIsTheSetTest() {
    final OntologyShapeCheckModel model = simpleCustomers().notNull("customers", "email");
    final OntologyShapeConstraint constraint =
        model.on("customerEmail").withIn(literals("ada@example.org", "it's \"x\""));
    assertEquals(
        new Builtin(
            "columnValuesToBeInSet",
            EMAIL_LINK,
            List.of(
                parameter("allowedValues", "[\"ada@example.org\",\"it's \\\"x\\\"\"]"),
                parameter("matchEnum", "true"))),
        model.check("Customer", constraint).test());
  }

  @Test
  void inOnAWholeNumberKeyColumnOfASimpleTableListsNumbers() {
    final OntologyShapeCheckModel model =
        customersWith(
                identity("Customer", "customers", List.of("id"), null, bound("customerName", "id")))
            .primaryKey("customers", "id")
            .notNull("customers", "id");
    assertEquals(
        new Builtin(
            "columnValuesToBeInSet",
            "<#E::table::warehouse.sales.shop.customers::columns::id>",
            List.of(parameter("allowedValues", "[1,2]"), parameter("matchEnum", "true"))),
        model.check("Customer", model.on("customerName").withIn(literals("1", "2"))).test());
  }

  @Test
  void inOnAColumnThatMayHoldNullIsGenerated() {
    final OntologyShapeCheckModel model = simpleCustomers();
    final OutsideList probe =
        probe(
            OutsideList.class,
            model.check("Customer", model.on("customerEmail").withIn(literals("a", "b"))));
    assertEquals(List.of("email"), probe.column());
    assertEquals(List.of("a", "b"), probe.allowed().stream().map(value -> value.source()).toList());
  }

  @Test
  void inOffASimpleTableIsGenerated() {
    final OntologyShapeCheckModel filtered =
        shape(FILTERED_IDENTITY).primaryKey("parties", "id").notNull("parties", "name");
    final OutsideList people =
        probe(
            OutsideList.class,
            filtered.check("Person", filtered.on("personName").withIn(literals("Ada"))));
    assertEquals(List.of("name"), people.column());

    final OntologyShapeCheckModel linked = shape(LINK_TABLE);
    final TableCheck quantity =
        linked.check("Order", linked.on("itemQuantity").withIn(literals("1", "2")));
    assertEquals("order_items", quantity.place().holder().table().getName());
    assertEquals(
        "order_items",
        probe(OutsideList.class, quantity).reach().holder().table().table().getName());
  }

  @Test
  void inOnADecimalColumnIsGeneratedEvenOnASimpleTable() {
    final OntologyShapeCheckModel model =
        shape(COLUMN_RELATION).primaryKey("orders", "id").notNull("orders", "total");
    final OutsideList probe =
        probe(
            OutsideList.class,
            model.check("Order", model.on("orderTotal").withIn(literals("9.99", "20"))));
    assertEquals(
        List.of("9.99", "20"), probe.allowed().stream().map(value -> value.source()).toList());
  }

  @Test
  void rangeOnANumericColumnOfASimpleTableIsTheBetweenTest() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION).primaryKey("orders", "id");
    final String link = "<#E::table::warehouse.sales.shop.orders::columns::total>";
    assertEquals(
        new Builtin(
            "columnValuesToBeBetween",
            link,
            List.of(parameter("minValue", "0"), parameter("maxValue", "1000.5"))),
        model
            .check(
                "Order",
                model
                    .on("orderTotal")
                    .withMinInclusive(limit("0"))
                    .withMaxInclusive(limit("1000.5")))
            .test());
    assertEquals(
        new Builtin("columnValuesToBeBetween", link, List.of(parameter("maxValue", "250"))),
        model.check("Order", model.on("orderTotal").withMaxInclusive(limit("250"))).test());
  }

  @Test
  void rangeWithABoundThatNoDoubleHoldsIsGenerated() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION).primaryKey("orders", "id");
    final OutsideRange probe =
        probe(
            OutsideRange.class,
            model.check("Order", model.on("orderTotal").withMaxInclusive(limit("0.1"))));
    assertEquals(Optional.empty(), probe.min());
    assertEquals("0.1", probe.max().orElseThrow().source());
  }

  @Test
  void rangeOffASimpleTableIsGenerated() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    final OutsideRange probe =
        probe(
            OutsideRange.class,
            model.check(
                "Order",
                model.on("orderTotal").withMinInclusive(limit("0")).withMaxInclusive(limit("5"))));
    assertEquals(List.of("total"), probe.column());
    assertEquals("0", probe.min().orElseThrow().source());
    assertEquals("5", probe.max().orElseThrow().source());
  }

  @Test
  void rangeOnATextColumnIsNotEnforceable() {
    final OntologyShapeCheckModel model = simpleCustomers();
    assertEquals(
        refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED),
        model.answer("Customer", model.on("customerEmail").withMinInclusive(limit("a"))));
  }

  @Test
  void patternOnATextColumnOfASimpleTableIsTheRegexTest() {
    final OntologyShapeCheckModel model = simpleCustomers();
    final String pattern = "^[a-z]+\\@example\\.org$";
    assertEquals(
        new Builtin("columnValuesToMatchRegex", EMAIL_LINK, List.of(parameter("regex", pattern))),
        model.check("Customer", model.on("customerEmail").withPattern(pattern)).test());
  }

  @Test
  void patternOffASimpleTableIsNotEnforceable() {
    final OntologyShapeCheckModel undeclared = customers();
    assertEquals(
        refused(OntologyShapeCheckReason.TABLE_NOT_SIMPLE),
        undeclared.answer("Customer", undeclared.on("customerEmail").withPattern("^a$")));
    final OntologyShapeCheckModel contributing = shape(COMPOSITE_KEY);
    assertEquals(
        refused(OntologyShapeCheckReason.TABLE_NOT_SIMPLE),
        contributing.answer("Account", contributing.on("accountTier").withPattern("^a$")));
  }

  @ParameterizedTest
  @CsvSource({"Mssql", "Oracle"})
  void patternOnAnEngineWithNoCommonRegexIsNotEnforceable(final String serviceType) {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(UNFILTERED_IDENTITY, serviceType).primaryKey("customers", "id");
    assertEquals(
        refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED),
        model.answer("Customer", model.on("customerEmail").withPattern("^a$")));
  }

  @Test
  void patternOutsideTheCommonCoreIsNotEnforceable() {
    final OntologyShapeCheckModel model = simpleCustomers();
    assertEquals(
        refused(OntologyShapeCheckReason.PATTERN_NOT_PORTABLE),
        model.answer("Customer", model.on("customerEmail").withPattern("^\\d+$")));
  }

  @Test
  void patternWithALetterIsNotPortableToTheMysqlFamily() {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(UNFILTERED_IDENTITY, "Mysql").primaryKey("customers", "id");
    assertEquals(
        refused(OntologyShapeCheckReason.PATTERN_NOT_PORTABLE),
        model.answer("Customer", model.on("customerEmail").withPattern("^[a-z]+$")));
    assertEquals(
        new Builtin(
            "columnValuesToMatchRegex", EMAIL_LINK, List.of(parameter("regex", "^[0-9]{3}$"))),
        model.check("Customer", model.on("customerEmail").withPattern("^[0-9]{3}$")).test());
  }

  @Test
  void patternOnAColumnThatIsNotTextIsNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION).primaryKey("orders", "id");
    assertEquals(
        refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED),
        model.answer("Order", model.on("orderTotal").withPattern("^[0-9]+$")));
  }

  @Test
  void classCountsValuesThatAreNoRecordOfTheNamedClass() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION).primaryKey("orders", "id");
    final TableCheck check =
        model.check("Order", model.on("placedBy").withClassIri(COLUMN_RELATION.iri("Customer")));
    final NoRecord probe = probe(NoRecord.class, check);
    assertEquals(List.of(new JoinPair(List.of("customer_id"), List.of("id"))), probe.on());
    assertEquals("customers", probe.target().table().table().getName());
    assertNull(probe.target().filter());
    assertEquals(List.of(List.of("customer_id")), check.columns());
    assertEquals(List.of("orders", "customers"), tables(check.read()));
  }

  @Test
  void classOnALinkTableBelongsToTheLinkTableAndNamesEveryBindingItRead() {
    final OntologyShapeCheckModel model = shape(LINK_TABLE);
    final TableCheck check =
        model.check("Order", model.on("contains").withClassIri(LINK_TABLE.iri("Product")));
    final NoRecord probe = probe(NoRecord.class, check);
    assertEquals("order_items", check.place().holder().table().getName());
    assertEquals(List.of(new JoinPair(List.of("product_sku"), List.of("sku"))), probe.on());
    assertEquals(List.of("orders", "order_items", "products"), tables(check.read()));
    assertEquals(
        List.of(
            model.mapping().id("Order"),
            model.mapping().id("Order"),
            model.mapping().id("Product")),
        check.read().stream().map(BindingRow::conceptId).toList());
  }

  @Test
  void classCarriesTheFilterOfTheTargetBinding() {
    final OntologyShapeCheckModel model = shape(FILTERED_TARGET);
    final NoRecord probe =
        probe(
            NoRecord.class,
            model.check(
                "Membership", model.on("heldBy").withClassIri(FILTERED_TARGET.iri("Person"))));
    assertEquals(List.of("kind"), probe.target().filter().column());
    assertEquals("person", probe.target().filter().values().getFirst().source());
  }

  @Test
  void classIsNotEnforceableWhenASubclassSharesAFilteredTargetTable() {
    final OntologyShapeCheckModel filtered =
        shape(FILTERED_TARGET).shareTableWithSubclass("Person");
    assertEquals(
        refused(OntologyShapeCheckReason.SUBCLASS_ON_JOIN_TABLE),
        filtered.answer(
            "Membership", filtered.on("heldBy").withClassIri(FILTERED_TARGET.iri("Person"))));

    final OntologyShapeCheckModel unfiltered =
        shape(COLUMN_RELATION).shareTableWithSubclass("Customer");
    assertInstanceOf(
        Check.class,
        unfiltered.answer(
            "Order", unfiltered.on("placedBy").withClassIri(COLUMN_RELATION.iri("Customer"))));
  }

  @Test
  void classOnADataPropertyIsNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    assertEquals(
        refused(OntologyShapeCheckReason.NOT_A_RELATION),
        model.answer(
            "Order", model.on("orderTotal").withClassIri(COLUMN_RELATION.iri("Customer"))));
  }

  @Test
  void classWhoseIdentityTableIsNotWhereTheJoinArrivesIsNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    assertEquals(
        refused(OntologyShapeCheckReason.TARGET_CLASS_NOT_ON_JOIN),
        model.answer("Order", model.on("placedBy").withClassIri(COLUMN_RELATION.iri("Order"))));
    assertEquals(
        refused(OntologyShapeCheckReason.TARGET_CLASS_NOT_ON_JOIN),
        model.answer("Order", model.on("placedBy").withClassIri(COLUMN_RELATION.iri("Unknown"))));
  }

  @ParameterizedTest
  @CsvSource({"INFERRED,JOIN_NOT_CONFIRMED", ",NO_JOIN"})
  void relationWithoutAConfirmedJoinIsNotEnforceable(
      final OntologyJoinStatus status, final OntologyShapeCheckReason reason) {
    final JoinSpec join =
        status == null
            ? null
            : new JoinSpec("customers", status, List.of("customer_id"), List.of("id"));
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(
            COLUMN_RELATION,
            POSTGRES,
            List.of(
                COLUMN_RELATION.binding("Customer", "customers"),
                identity(
                    "Order",
                    "orders",
                    List.of("id"),
                    null,
                    new ColumnBindingSpec("placedBy", "customer_id", join))));
    final OntologyShapeConstraint constraint =
        model
            .on("placedBy")
            .withMinCount(1)
            .withMaxCount(1)
            .withClassIri(COLUMN_RELATION.iri("Customer"));
    assertEquals(
        List.of(refused(reason), refused(reason), refused(reason)),
        model.answers("Order", constraint));
    assertEquals(new HeldByMapping(), model.answer("Order", model.on("placedBy").withMinCount(0)));
  }

  @Test
  void relationTheClassDoesNotBindIsBoundOnItsInverseOrNotMapped() {
    final OntologyShapeCheckModel inverse = shape(COLUMN_RELATION).bindOnInverse("placedBy");
    assertEquals(
        List.of(
            refused(OntologyShapeCheckReason.BOUND_ON_INVERSE),
            refused(OntologyShapeCheckReason.BOUND_ON_INVERSE)),
        inverse.answers("Customer", inverse.on("placedBy").withMinCount(1).withMaxCount(5)));
    final OntologyShapeCheckModel unbound = shape(COLUMN_RELATION);
    assertEquals(
        new NotMapped(), unbound.answer("Customer", unbound.on("placedBy").withMinCount(1)));
  }

  @Test
  void valuePartsOnARelationAreNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    final OntologyShapeConstraint constraint =
        model
            .on("placedBy")
            .withDatatypeIri(URI.create(XSD + "integer"))
            .withMinInclusive(limit("1"))
            .withIn(literals("1"))
            .withPattern("^1$");
    final NotEnforceable notData = refused(OntologyShapeCheckReason.NOT_A_DATA_PROPERTY);
    assertEquals(List.of(notData, notData, notData, notData), model.answers("Order", constraint));
  }

  @ParameterizedTest
  @CsvSource({
    "VARCHAR,,string",
    "ENUM,,string",
    "BOOLEAN,,boolean",
    "INT,,integer",
    "BIGINT,,decimal",
    "DECIMAL,0,integer",
    "NUMERIC,2,decimal",
    "NUMBER,,decimal",
    "DOUBLE,,double",
    "FLOAT,,double",
    "FLOAT,,float",
    "DATE,,date",
    "TIME,,time",
    "TIMESTAMP,,dateTime",
    "DATETIME,,dateTime"
  })
  void datatypeIsHeldWhenEveryValueOfTheColumnTypeIsOfTheDatatype(
      final ColumnDataType type, final Integer scale, final String datatype) {
    final OntologyShapeCheckModel model = customers();
    column(model, "customers", "email").withDataType(type).withScale(scale);
    assertEquals(
        new HeldByMapping(),
        model.answer(
            "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + datatype))));
  }

  @ParameterizedTest
  @CsvSource({
    "VARCHAR,,integer",
    "INT,,string",
    "DECIMAL,2,integer",
    "DECIMAL,,integer",
    "DOUBLE,,float",
    "BIT,,boolean",
    "TIMESTAMP,,date"
  })
  void datatypeThatTheColumnTypeCanBreakIsNotEnforceable(
      final ColumnDataType type, final Integer scale, final String datatype) {
    final OntologyShapeCheckModel model = customers();
    column(model, "customers", "email").withDataType(type).withScale(scale);
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH),
        model.answer(
            "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + datatype))));
  }

  @Test
  void datatypeOutsideTheSupportedOnesIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_NOT_SUPPORTED),
        model.answer(
            "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + "anyURI"))));
  }

  @Test
  void propertyBoundInSeveralTablesIsCheckedOncePerTable() {
    final OntologyShapeCheckModel model = nameInTwoTables();
    final Check check =
        assertInstanceOf(
            Check.class, model.answer("Customer", model.on("customerName").withIn(literals("a"))));
    assertEquals(
        List.of("customers", "customer_addresses"),
        check.checks().stream().map(one -> one.place().holder().table().getName()).toList());
    assertEquals(
        List.of(List.of(List.of("name")), List.of(List.of("city"))),
        check.checks().stream().map(TableCheck::columns).toList());
  }

  @Test
  void countsOverSeveralTablesAreNotEnforceable() {
    final OntologyShapeCheckModel model = nameInTwoTables();
    final NotEnforceable several = refused(OntologyShapeCheckReason.SEVERAL_TABLES);
    assertEquals(
        List.of(several, several),
        model.answers("Customer", model.on("customerName").withMinCount(1).withMaxCount(1)));
    assertEquals(
        new HeldByMapping(), model.answer("Customer", model.on("customerName").withMinCount(0)));
  }

  @Test
  void tablesThatDoNotAgreeGetOneAnswerEach() {
    final OntologyShapeCheckModel model = nameInTwoTables().primaryKey("customers", "id");
    final List<OntologyPartOutcome> answers =
        model.answers("Customer", model.on("customerName").withPattern("^[0-9]+$"));
    assertEquals(2, answers.size());
    final Check check = assertInstanceOf(Check.class, answers.getFirst());
    assertEquals(
        List.of("customers"),
        check.checks().stream().map(one -> one.place().holder().table().getName()).toList());
    assertEquals(refused(OntologyShapeCheckReason.TABLE_NOT_SIMPLE), answers.getLast());
  }

  @Test
  void literalThatDoesNotParseAsTheColumnTypeIsNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    final NotEnforceable misfit = refused(OntologyShapeCheckReason.VALUE_DOES_NOT_FIT_COLUMN);
    assertEquals(
        misfit, model.answer("Order", model.on("orderTotal").withIn(literals("1", "many"))));
    assertEquals(
        misfit, model.answer("Order", model.on("orderTotal").withMaxInclusive(limit("1e3"))));
  }

  @Test
  void literalWithALanguageTagIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    final OntologyShapeValue tagged =
        new OntologyShapeValue()
            .withLiteral(
                new OntologyLiteral()
                    .withValue("hello")
                    .withDatatypeIri(
                        URI.create("http://www.w3.org/1999/02/22-rdf-syntax-ns#langString")));
    assertEquals(
        refused(OntologyShapeCheckReason.VALUE_DOES_NOT_FIT_COLUMN),
        model.answer("Customer", model.on("customerEmail").withIn(List.of(tagged))));
  }

  @Test
  void listThatNamesARecordIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    final OntologyShapeValue named =
        new OntologyShapeValue().withIri(URI.create("https://example.org/records/1"));
    assertEquals(
        refused(OntologyShapeCheckReason.VALUES_ARE_RECORDS),
        model.answer("Customer", model.on("customerEmail").withIn(List.of(literal("a"), named))));
  }

  @Test
  void listOfMoreThanAThousandValuesIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    final List<OntologyShapeValue> thousand =
        IntStream.range(0, 1000).mapToObj(index -> literal("v" + index)).toList();
    assertEquals(
        1000,
        probe(
                OutsideList.class,
                model.check("Customer", model.on("customerEmail").withIn(thousand)))
            .allowed()
            .size());
    final List<OntologyShapeValue> oneMore =
        IntStream.range(0, 1001).mapToObj(index -> literal("v" + index)).toList();
    assertEquals(
        refused(OntologyShapeCheckReason.TOO_MANY_VALUES),
        model.answer("Customer", model.on("customerEmail").withIn(oneMore)));
  }

  @Test
  void columnThatLeftTheTableIsNotEnforceable() {
    final OntologyShapeCheckModel value = simpleCustomers();
    value.mapping().table("customers").getColumns().removeIf(c -> c.getName().equals("email"));
    final NotEnforceable missing = refused(OntologyShapeCheckReason.COLUMN_MISSING);
    assertEquals(
        List.of(missing, missing, missing),
        value.answers(
            "Customer",
            value
                .on("customerEmail")
                .withMinCount(1)
                .withDatatypeIri(URI.create(XSD + "string"))
                .withIn(literals("a"))));

    final OntologyShapeCheckModel key = customers();
    key.mapping().table("customers").getColumns().removeIf(c -> c.getName().equals("id"));
    assertEquals(missing, key.answer("Customer", key.on("customerEmail").withMinCount(1)));
  }

  @Test
  void tableInAnotherDatabaseIsNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COMPOSITE_KEY);
    model
        .mapping()
        .table("crm_customer_profile")
        .setFullyQualifiedName("warehouse.archive.shop.crm_customer_profile");
    assertEquals(
        refused(OntologyShapeCheckReason.OTHER_DATABASE),
        model.answer("Account", model.on("accountTier").withIn(literals("gold"))));
  }

  @Test
  void generatedCheckNeedsAnEngineThatStatementsAreWrittenForAndAColumnTestDoesNot() {
    final OntologyShapeCheckModel undeclared =
        new OntologyShapeCheckModel(UNFILTERED_IDENTITY, "Oracle");
    assertEquals(
        refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED),
        undeclared.answer("Customer", undeclared.on("customerEmail").withMinCount(1)));
    final OntologyShapeCheckModel simple =
        new OntologyShapeCheckModel(UNFILTERED_IDENTITY, "Oracle").primaryKey("customers", "id");
    assertEquals(
        new Builtin("columnValuesToBeNotNull", EMAIL_LINK, List.of()),
        simple.check("Customer", simple.on("customerEmail").withMinCount(1)).test());
  }

  @Test
  void clickHouseGetsNoStatementThatKeepsUnmatchedRows() {
    final OntologyShapeCheckModel contributing =
        new OntologyShapeCheckModel(COMPOSITE_KEY, "Clickhouse");
    assertEquals(
        List.of(refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED)),
        contributing.answers("Account", contributing.on("accountTier").withMinCount(1)));
    assertInstanceOf(
        MoreValues.class,
        ((Generated)
                contributing
                    .check("Account", contributing.on("accountTier").withMaxCount(1))
                    .test())
            .probe());
    assertInstanceOf(
        FewerValues.class,
        ((Generated)
                contributing
                    .check("Account", contributing.on("accountName").withMinCount(1))
                    .test())
            .probe());
    final OntologyShapeCheckModel related =
        new OntologyShapeCheckModel(COLUMN_RELATION, "Clickhouse");
    assertEquals(
        refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED),
        related.answer(
            "Order", related.on("placedBy").withClassIri(COLUMN_RELATION.iri("Customer"))));
  }

  @Test
  void propertyTheClassBindsInNoColumnIsNotMapped() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    assertEquals(
        List.of(new NotMapped(), new NotMapped()),
        model.answers("Customer", model.on("orderTotal").withMinCount(0).withIn(literals("1"))));
  }

  @Test
  void propertyTheVersionLacksIsNotMapped() {
    final OntologyShapeCheckModel model = simpleCustomers();
    model.mapping().omit("customerEmail");
    assertEquals(
        new NotMapped(), model.answer("Customer", model.on("customerEmail").withMinCount(1)));
  }

  @Test
  void classWithoutAnIdentityTableHasNoRecordsToCheck() {
    final OntologyShapeCheckModel contributingOnly =
        customersWith(
            contributing("Customer", "customers", List.of("id"), bound("customerEmail", "email")));
    final NotEnforceable none = refused(OntologyShapeCheckReason.NO_IDENTITY_TABLE);
    assertEquals(
        List.of(none, none),
        contributingOnly.answers(
            "Customer",
            contributingOnly.on("customerEmail").withMinCount(1).withIn(literals("a"))));
    assertEquals(
        new HeldByMapping(),
        contributingOnly.answer("Customer", contributingOnly.on("customerEmail").withMinCount(0)));

    final OntologyShapeCheckModel noRole =
        customersWith(
            new BindingSpec(
                "Customer",
                "customers",
                null,
                List.of(),
                null,
                List.of(bound("customerEmail", "email"))));
    assertEquals(none, noRole.answer("Customer", noRole.on("customerEmail").withMinCount(1)));
  }

  @Test
  void constraintRestsOnTheIdentityTableTheHolderAndTheTableItsJoinReaches() {
    final OntologyShapeCheckModel model = shape(LINK_TABLE);
    assertEquals(
        Set.of(
            model.mapping().id("orders"),
            model.mapping().id("order_items"),
            model.mapping().id("products")),
        model.compile("Order", model.on("contains").withMinCount(1)).rests());
    assertEquals(
        Set.of(model.mapping().id("orders")),
        model.compile("Order", model.on("productTitle").withMinCount(1)).rests());
  }
}
