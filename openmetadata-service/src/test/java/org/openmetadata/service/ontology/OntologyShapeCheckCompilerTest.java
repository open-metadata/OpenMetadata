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
import static org.openmetadata.service.ontology.OntologyMappingShapes.data;
import static org.openmetadata.service.ontology.OntologyMappingShapes.identity;
import static org.openmetadata.service.ontology.OntologyMappingShapes.integer;
import static org.openmetadata.service.ontology.OntologyMappingShapes.table;
import static org.openmetadata.service.ontology.OntologyMappingShapes.text;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.FILTERED_TARGET;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.TWO_COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.limit;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.literal;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.literals;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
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
import org.openmetadata.service.ontology.OntologyCheckProbe.Unmatched;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyPartOutcome.Check;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotEnforceable;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotMapped;
import org.openmetadata.service.ontology.OntologyPartOutcome.TableCheck;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedValue;

/**
 * Every row of the rule that compiles a shape constraint into data quality checks
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered), each with a literal mapping and
 * the literal answer.
 */
class OntologyShapeCheckCompilerTest {
  private static final String POSTGRES = "Postgres";
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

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

  private static OntologyShapeCheckModel customersOn(final String serviceType) {
    return new OntologyShapeCheckModel(UNFILTERED_IDENTITY, serviceType);
  }

  private static NotEnforceable refused(final OntologyShapeCheckReason reason) {
    return new NotEnforceable(reason);
  }

  private static <T extends OntologyCheckProbe> T probe(
      final Class<T> kind, final TableCheck check) {
    return assertInstanceOf(kind, check.probe());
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

  private static List<String> sources(final List<TypedValue> values) {
    return values.stream().map(TypedValue::source).toList();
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
  void minCountOneOnOneColumnCountsRecordsWithNoValueWhereTheRowsAreTheRecordsToo() {
    final OntologyShapeCheckModel model = simpleCustomers().notNull("customers", "email");
    final TableCheck check = model.check("Customer", model.on("customerEmail").withMinCount(1));
    final FewerValues probe = probe(FewerValues.class, check);
    assertEquals(1, probe.count());
    assertEquals(List.of(List.of("email")), probe.columns());
    assertNull(probe.reach().holder());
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
  void minCountOneOnAContributingColumnNamedLikeAKeyColumnOfTheIdentityTableIsNotHeld() {
    final Shape keyNamedTwice =
        new Shape(
            "keyNamedTwice",
            List.of(
                table("customers", List.of(integer("customer_id"), text("name"))),
                table("addresses", List.of(integer("customer_id"), text("city")))),
            List.of("Customer"),
            List.of(
                data("customerName", true, "Customer"), data("addressOwner", false, "Customer")),
            List.of(
                identity(
                    "Customer",
                    "customers",
                    List.of("customer_id"),
                    null,
                    bound("customerName", "name")),
                contributing(
                    "Customer",
                    "addresses",
                    List.of("customer_id"),
                    bound("addressOwner", "customer_id"))),
            List.of());
    final OntologyShapeCheckModel model = shape(keyNamedTwice);
    final TableCheck check = model.check("Customer", model.on("addressOwner").withMinCount(1));
    final FewerValues probe = probe(FewerValues.class, check);
    assertEquals("addresses", check.place().holder().table().getName());
    assertEquals(List.of(List.of("customer_id")), probe.columns());
    assertEquals("addresses", probe.reach().holder().table().table().getName());
    assertEquals(1, probe.count());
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
  void maxCountIsNotHeldByAPrimaryKeyThatReachesOutsideTheSubjectKey() {
    final OntologyShapeCheckModel model = customers().primaryKey("customers", "id", "name");
    final TableCheck check = model.check("Customer", model.on("customerEmail").withMaxCount(1));
    final MoreValues probe = probe(MoreValues.class, check);
    assertEquals(1, probe.count());
    assertEquals(List.of(List.of("email")), probe.columns());
    assertEquals("customers", check.place().holder().table().getName());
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
  void inOnAColumnThatIsNeverNullIsGeneratedWhereTheRowsAreTheRecordsToo() {
    final OntologyShapeCheckModel text = simpleCustomers().notNull("customers", "email");
    final TableCheck check =
        text.check(
            "Customer", text.on("customerEmail").withIn(literals("ada@example.org", "it's \"x\"")));
    final OutsideList listed = probe(OutsideList.class, check);
    assertEquals(List.of("email"), listed.column());
    assertEquals(List.of("ada@example.org", "it's \"x\""), sources(listed.allowed()));
    assertEquals(List.of("customers"), tables(check.read()));

    final OntologyShapeCheckModel key =
        customersWith(
                identity("Customer", "customers", List.of("id"), null, bound("customerName", "id")))
            .primaryKey("customers", "id")
            .notNull("customers", "id");
    final OutsideList numbers =
        probe(
            OutsideList.class,
            key.check("Customer", key.on("customerName").withIn(literals("1", "2"))));
    assertEquals(List.of("id"), numbers.column());
    assertEquals(List.of("1", "2"), sources(numbers.allowed()));
  }

  @Test
  void inOnAColumnThatMayHoldNullIsGenerated() {
    final OntologyShapeCheckModel model = simpleCustomers();
    final OutsideList probe =
        probe(
            OutsideList.class,
            model.check("Customer", model.on("customerEmail").withIn(literals("a", "b"))));
    assertEquals(List.of("email"), probe.column());
    assertEquals(List.of("a", "b"), sources(probe.allowed()));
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
    assertEquals(List.of("9.99", "20"), sources(probe.allowed()));
  }

  @Test
  void rangeOnANumericColumnIsGeneratedWhereTheRowsAreTheRecordsToo() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION).primaryKey("orders", "id");
    final OutsideRange both =
        probe(
            OutsideRange.class,
            model.check(
                "Order",
                model
                    .on("orderTotal")
                    .withMinInclusive(limit("0"))
                    .withMaxInclusive(limit("1000.5"))));
    assertEquals(List.of("total"), both.column());
    assertEquals("0", both.min().orElseThrow().source());
    assertEquals("1000.5", both.max().orElseThrow().source());

    final OutsideRange upper =
        probe(
            OutsideRange.class,
            model.check("Order", model.on("orderTotal").withMaxInclusive(limit("250"))));
    assertEquals(Optional.empty(), upper.min());
    assertEquals("250", upper.max().orElseThrow().source());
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
  void patternOnATextColumnCountsRecordsWithAValueThatDoesNotMatch() {
    final OntologyShapeCheckModel model = customers();
    final String pattern = "^[a-z]+@example\\.org$";
    final TableCheck check =
        model.check("Customer", model.on("customerEmail").withPattern(pattern));
    final Unmatched probe = probe(Unmatched.class, check);
    assertEquals(SqlEngineFamily.POSTGRES, probe.reach().family());
    assertEquals(List.of("email"), probe.column());
    assertEquals(pattern, probe.pattern().source());
    assertNull(probe.reach().holder());
    assertEquals("customers", check.place().holder().table().getName());
    assertEquals(List.of(List.of("email")), check.columns());
    assertEquals(List.of("customers"), tables(check.read()));
  }

  @Test
  void patternOnAContributingTableJoinsItToTheRecords() {
    final OntologyShapeCheckModel model = shape(COMPOSITE_KEY);
    final TableCheck check = model.check("Account", model.on("accountTier").withPattern("^a$"));
    final Unmatched probe = probe(Unmatched.class, check);
    assertEquals(List.of("tier"), probe.column());
    assertEquals("crm_customer_profile", probe.reach().holder().table().table().getName());
    assertEquals(List.of("crm_customers", "crm_customer_profile"), tables(check.read()));
  }

  @Test
  void patternWritesItsWildcardAsEveryCharacterButALineBreak() {
    final OntologyShapeCheckModel model = customers();
    final Unmatched probe =
        probe(
            Unmatched.class,
            model.check("Customer", model.on("customerEmail").withPattern("^1.2\\.3$")));
    assertEquals("^1[^\\n\\r]2\\.3$", probe.pattern().source());
  }

  @ParameterizedTest
  @EnumSource(value = SqlEngineFamily.class, names = "POSTGRES", mode = EnumSource.Mode.EXCLUDE)
  void patternOnAnyOtherEngineFamilyIsNotEnforceable(final SqlEngineFamily family) {
    final OntologyShapeCheckModel model =
        customersOn(OntologyStatementGoldens.SERVICE_TYPES.get(family));
    assertEquals(
        refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED),
        model.answer("Customer", model.on("customerEmail").withPattern("^a$")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Timescale",
        "Presto",
        "Athena",
        "MariaDB",
        "SingleStore",
        "Doris",
        "StarRocks",
        "UnityCatalog",
        "Hive",
        "Impala",
        "Iomete",
        "AzureSQL",
        "Synapse",
        "MicrosoftFabric",
        "Oracle"
      })
  void patternOnAnyOtherServiceTypeIsNotEnforceable(final String serviceType) {
    final OntologyShapeCheckModel model = customersOn(serviceType).primaryKey("customers", "id");
    assertEquals(
        refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED),
        model.answer("Customer", model.on("customerEmail").withPattern("^a$")));
  }

  @Test
  void patternOnMysqlIsNotEnforceableWhateverThePatternAndTheColumn() {
    final OntologyShapeCheckModel model = customersOn("Mysql").primaryKey("customers", "id");
    final NotEnforceable unsupported = refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED);
    assertEquals(
        unsupported, model.answer("Customer", model.on("customerEmail").withPattern("^[0-9]+$")));
    assertEquals(
        unsupported, model.answer("Customer", model.on("customerEmail").withPattern("^1.2$")));
    assertEquals(
        unsupported, model.answer("Customer", model.on("customerEmail").withPattern("\\d+")));
    column(model, "customers", "email").withDataType(ColumnDataType.INT);
    assertEquals(
        unsupported, model.answer("Customer", model.on("customerEmail").withPattern("^[0-9]+$")));
  }

  @Test
  void patternOutsideTheCommonCoreIsNotEnforceable() {
    final OntologyShapeCheckModel model = simpleCustomers();
    assertEquals(
        refused(OntologyShapeCheckReason.PATTERN_NOT_PORTABLE),
        model.answer("Customer", model.on("customerEmail").withPattern("^\\d+$")));
  }

  @Test
  void patternThatIsTooLongOnceWrittenIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    assertEquals(
        702,
        probe(
                Unmatched.class,
                model.check(
                    "Customer", model.on("customerEmail").withPattern("^" + ".".repeat(100) + "$")))
            .pattern()
            .source()
            .length());
    assertEquals(
        refused(OntologyShapeCheckReason.PATTERN_NOT_PORTABLE),
        model.answer(
            "Customer", model.on("customerEmail").withPattern("^" + ".".repeat(147) + "$")));
  }

  @Test
  void patternOnAColumnThatIsNotTextIsNotEnforceable() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION).primaryKey("orders", "id");
    assertEquals(
        refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED),
        model.answer("Order", model.on("orderTotal").withPattern("^[0-9]+$")));
  }

  @Test
  void patternOnAColumnThatPadsItsValuesIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    column(model, "customers", "email").withDataType(ColumnDataType.CHAR);
    assertEquals(
        refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED),
        model.answer("Customer", model.on("customerEmail").withPattern("^[a-z]+$")));
  }

  @ParameterizedTest
  @CsvSource({"VARCHAR", "TEXT", "STRING", "MEDIUMTEXT", "ENUM"})
  void patternIsMatchedOnEveryOtherTextType(final ColumnDataType type) {
    final OntologyShapeCheckModel model = customers();
    column(model, "customers", "email").withDataType(type);
    assertEquals(
        "^[a-z]+$",
        probe(
                Unmatched.class,
                model.check("Customer", model.on("customerEmail").withPattern("^[a-z]+$")))
            .pattern()
            .source());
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
    "Postgres,BOOLEAN,,boolean",
    "Redshift,BOOLEAN,,boolean",
    "Trino,BOOLEAN,,boolean",
    "Clickhouse,BOOLEAN,,boolean",
    "BigQuery,BOOLEAN,,boolean",
    "Snowflake,BOOLEAN,,boolean",
    "Databricks,BOOLEAN,,boolean",
    "Postgres,TINYINT,,integer",
    "Postgres,SMALLINT,,integer",
    "Postgres,INT,,integer",
    "Mysql,INT,,integer",
    "Mssql,BIGINT,,integer",
    "Databricks,BIGINT,,integer",
    "Snowflake,BYTEINT,,integer",
    "StarRocks,LARGEINT,,integer",
    "Mysql,DECIMAL,0,integer",
    "Snowflake,NUMERIC,0,integer",
    "Databricks,DECIMAL,0,integer",
    "Postgres,BIGINT,,decimal",
    "Databricks,INT,,decimal",
    "Mysql,DECIMAL,2,decimal",
    "Mssql,NUMERIC,,decimal",
    "BigQuery,NUMERIC,2,decimal",
    "Postgres,FLOAT,,double",
    "Mysql,FLOAT,,double",
    "Mssql,FLOAT,,double",
    "Databricks,FLOAT,,double",
    "BigQuery,DATE,,date",
    "Mssql,DATE,,date",
    "BigQuery,TIME,,time",
    "Mssql,TIME,,time",
    "BigQuery,TIMESTAMP,,dateTime",
    "BigQuery,DATETIME,,dateTime",
    "Mssql,DATETIME,,dateTime",
    "Synapse,DATETIME,,dateTime"
  })
  void datatypeIsHeldWhereTheEngineStoresNothingElseInTheColumnType(
      final String serviceType,
      final ColumnDataType type,
      final Integer scale,
      final String datatype) {
    final OntologyShapeCheckModel model = customersOn(serviceType);
    column(model, "customers", "email").withDataType(type).withScale(scale);
    assertEquals(
        new HeldByMapping(),
        model.answer(
            "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + datatype))));
  }

  /** A 64-bit column is named FLOAT on some engines, so no column holds only 32-bit numbers. */
  @ParameterizedTest
  @CsvSource({"Postgres,FLOAT", "Mysql,FLOAT", "Mssql,FLOAT", "Snowflake,FLOAT", "Postgres,DOUBLE"})
  void floatIsHeldOnNoColumn(final String serviceType, final ColumnDataType type) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH), datatype(serviceType, type, "float"));
  }

  /** DOUBLE also names a decimal floating-point type. */
  @ParameterizedTest
  @ValueSource(strings = {"Postgres", "Mysql", "Snowflake", "BigQuery", "Mssql"})
  void doubleIsNotHeldOnADoubleColumn(final String serviceType) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH),
        datatype(serviceType, ColumnDataType.DOUBLE, "double"));
  }

  /** The MySQL family stores a time of 25:00:00 and a negative one. */
  @ParameterizedTest
  @ValueSource(strings = {"Mysql", "MariaDB", "SingleStore", "Doris", "StarRocks"})
  void timeIsNotHeldOnTheMysqlFamily(final String serviceType) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH),
        datatype(serviceType, ColumnDataType.TIME, "time"));
  }

  /** Postgres stores NaN in a fixed-point column. */
  @ParameterizedTest
  @CsvSource({
    "Postgres,DECIMAL,2,decimal",
    "Postgres,NUMERIC,2,decimal",
    "Postgres,NUMERIC,,decimal",
    "Postgres,DECIMAL,0,integer",
    "Postgres,NUMERIC,0,integer",
    "Timescale,NUMERIC,0,integer",
    "Timescale,DECIMAL,2,decimal"
  })
  void fixedPointIsNotHeldOnThePostgresFamily(
      final String serviceType,
      final ColumnDataType type,
      final Integer scale,
      final String datatype) {
    final OntologyShapeCheckModel model = customersOn(serviceType);
    column(model, "customers", "email").withDataType(type).withScale(scale);
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH),
        model.answer(
            "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + datatype))));
  }

  /** Postgres stores infinity in a date and a timestamp, and its time can carry an offset. */
  @ParameterizedTest
  @CsvSource({
    "Postgres,DATE,date",
    "Postgres,TIMESTAMP,dateTime",
    "Postgres,TIMESTAMPZ,dateTime",
    "Postgres,DATETIME,dateTime",
    "Postgres,TIME,time",
    "Timescale,DATE,date",
    "Timescale,TIMESTAMP,dateTime"
  })
  void datesAndTimesAreNotHeldOnThePostgresFamily(
      final String serviceType, final ColumnDataType type, final String datatype) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH), datatype(serviceType, type, datatype));
  }

  /** The MySQL family stores the zero date. */
  @ParameterizedTest
  @CsvSource({
    "Mysql,DATE,date",
    "Mysql,DATETIME,dateTime",
    "Mysql,TIMESTAMP,dateTime",
    "MariaDB,DATE,date",
    "MariaDB,DATETIME,dateTime",
    "MariaDB,TIMESTAMP,dateTime"
  })
  void datesAreNotHeldOnTheMysqlFamily(
      final String serviceType, final ColumnDataType type, final String datatype) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH), datatype(serviceType, type, datatype));
  }

  /** A boolean of the MySQL family is a number from -128 to 127, and T-SQL has no boolean. */
  @ParameterizedTest
  @ValueSource(strings = {"Mysql", "MariaDB", "SingleStore", "Mssql", "AzureSQL"})
  void booleanIsNotHeldWhereTheEngineHasNoBooleanType(final String serviceType) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH),
        datatype(serviceType, ColumnDataType.BOOLEAN, "boolean"));
  }

  /** Every text type stores control characters, which are no characters of xsd:string. */
  @ParameterizedTest
  @CsvSource({
    "Postgres,VARCHAR",
    "Postgres,CHAR",
    "Postgres,TEXT",
    "Postgres,ENUM",
    "Mysql,MEDIUMTEXT",
    "Snowflake,STRING",
    "Mssql,VARCHAR"
  })
  void stringIsHeldOnNoColumn(final String serviceType, final ColumnDataType type) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH), datatype(serviceType, type, "string"));
  }

  /**
   * The lines the table leaves out for a reason of their own: a decimal that the catalog names
   * INT, a row version that it names TIMESTAMP or NUMBER, and the engines whose dates and times
   * were not read.
   */
  @ParameterizedTest
  @CsvSource({
    "Databricks,INT,integer",
    "Hive,INT,integer",
    "Mssql,TIMESTAMP,dateTime",
    "Mssql,NUMBER,decimal",
    "Postgres,NUMBER,decimal",
    "Snowflake,NUMBER,integer",
    "Snowflake,DATE,date",
    "Trino,TIMESTAMP,dateTime",
    "Databricks,DATE,date",
    "Redshift,TIME,time",
    "Clickhouse,DATETIME,dateTime",
    "Mssql,TIMESTAMPZ,dateTime"
  })
  void datatypeIsNotHeldWhereTheCatalogTypeNamesSomethingElseOrWasNotRead(
      final String serviceType, final ColumnDataType type, final String datatype) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH), datatype(serviceType, type, datatype));
  }

  @ParameterizedTest
  @CsvSource({
    "Oracle,INT,integer",
    "Oracle,DATE,date",
    "Db2,DOUBLE,double",
    "Db2,BOOLEAN,boolean",
    "Teradata,FLOAT,double"
  })
  void datatypeIsHeldOnNoServiceTypeWithoutAnEngineFamily(
      final String serviceType, final ColumnDataType type, final String datatype) {
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH), datatype(serviceType, type, datatype));
  }

  @ParameterizedTest
  @CsvSource({
    "Postgres,VARCHAR,,integer",
    "Postgres,INT,,boolean",
    "Mysql,DECIMAL,2,integer",
    "Mysql,DECIMAL,,integer",
    "Postgres,BIT,,boolean",
    "BigQuery,TIMESTAMP,,date",
    "BigQuery,DATE,,dateTime",
    "Mssql,FLOAT,,decimal"
  })
  void datatypeThatTheColumnTypeCanBreakIsNotEnforceable(
      final String serviceType,
      final ColumnDataType type,
      final Integer scale,
      final String datatype) {
    final OntologyShapeCheckModel model = customersOn(serviceType);
    column(model, "customers", "email").withDataType(type).withScale(scale);
    assertEquals(
        refused(OntologyShapeCheckReason.DATATYPE_MISMATCH),
        model.answer(
            "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + datatype))));
  }

  /** The answer for a datatype on a column of the type, with no scale, on a service type. */
  private static OntologyPartOutcome datatype(
      final String serviceType, final ColumnDataType type, final String datatype) {
    final OntologyShapeCheckModel model = customersOn(serviceType);
    column(model, "customers", "email").withDataType(type);
    return model.answer(
        "Customer", model.on("customerEmail").withDatatypeIri(URI.create(XSD + datatype)));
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
    final OntologyShapeCheckModel model = nameInTwoTables();
    column(model, "customer_addresses", "city").withDataType(ColumnDataType.CHAR);
    final List<OntologyPartOutcome> answers =
        model.answers("Customer", model.on("customerName").withPattern("^[0-9]+$"));
    assertEquals(2, answers.size());
    final Check check = assertInstanceOf(Check.class, answers.getFirst());
    assertEquals(
        List.of("customers"),
        check.checks().stream().map(one -> one.place().holder().table().getName()).toList());
    assertEquals(refused(OntologyShapeCheckReason.COLUMN_TYPE_NOT_SUPPORTED), answers.getLast());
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
  void everyCheckNeedsAnEngineThatStatementsAreWrittenFor() {
    final NotEnforceable unsupported = refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED);
    final OntologyShapeCheckModel undeclared = customersOn("Oracle");
    assertEquals(
        unsupported, undeclared.answer("Customer", undeclared.on("customerEmail").withMinCount(1)));
    final OntologyShapeCheckModel simple =
        customersOn("Oracle").primaryKey("customers", "id").notNull("customers", "email");
    assertEquals(
        List.of(unsupported, unsupported, unsupported),
        simple.answers(
            "Customer",
            simple.on("customerEmail").withMinCount(1).withIn(literals("a")).withPattern("^a$")));
    final OntologyShapeCheckModel orders =
        new OntologyShapeCheckModel(COLUMN_RELATION, "Oracle").primaryKey("orders", "id");
    assertEquals(
        unsupported, orders.answer("Order", orders.on("orderTotal").withMaxInclusive(limit("5"))));
    assertEquals(
        new HeldByMapping(), simple.answer("Customer", simple.on("customerEmail").withMaxCount(1)));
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
        contributing.check("Account", contributing.on("accountTier").withMaxCount(1)).probe());
    assertInstanceOf(
        FewerValues.class,
        contributing.check("Account", contributing.on("accountName").withMinCount(1)).probe());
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

  @Test
  void constraintAlsoRestsOnATableWithNoRoleThatBindsItsProperty() {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(
            REPEATED_CONTRIBUTION,
            POSTGRES,
            List.of(
                identity(
                    "Customer", "customers", List.of("id"), null, bound("customerName", "name")),
                new BindingSpec(
                    "Customer",
                    "customer_addresses",
                    null,
                    List.of(),
                    null,
                    List.of(bound("addressCity", "city")))));
    final OntologyShapeConstraint constraint = model.on("addressCity").withMinCount(1);
    assertEquals(new NotMapped(), model.answer("Customer", constraint));
    assertEquals(
        Set.of(model.mapping().id("customers"), model.mapping().id("customer_addresses")),
        model.compile("Customer", constraint).rests());
  }
}
